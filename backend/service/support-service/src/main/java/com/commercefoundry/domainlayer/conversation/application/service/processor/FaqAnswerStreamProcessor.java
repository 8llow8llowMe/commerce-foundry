package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import java.time.Duration;
import java.util.List;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 저장할 답변을 {@link AnswerSentenceGate} 로 검사하며 문장 단위로 먼저 보낸다(#222). 트랜잭션을 열지 않는다 — 문장마다 대화를 잠그고 다시 확인하는 일은
 * {@link SentenceSender} 를 주는 Facade 가 짧은 트랜잭션으로 한다. 어떤 실패도 밖으로 던지지 않는다: 최종 답변은 저장 경로가 따로 정한다.
 */
@Slf4j
@Component
public class FaqAnswerStreamProcessor {

    /** 답변 하나에서 먼저 보내는 문장 수. 넘는 나머지는 완성 답변으로만 간다. */
    public static final int MAX_SENTENCES = 30;
    /**
     * 먼저 보내기 전체에 쓰는 시간. 문장을 시작하기 전마다 보고, 넘으면 문장 수 상한처럼 거두지 않고 멈춰 저장으로 간다. 이미 시작한 문장 하나는
     * 끝까지 기다리므로 Redis 발행이 명령 타임아웃까지 막혀도 늦어지는 시간은 이 값 + 문장 하나(잠금 · 발행 한 번)로 묶인다.
     */
    public static final Duration TIME_BUDGET = Duration.ofSeconds(1);

    private final AnswerTextSource source;
    private final MessageContentPolicy contentPolicy;
    private final LongSupplier nanoTime;

    @Autowired
    public FaqAnswerStreamProcessor(AnswerTextSource source, MessageContentPolicy contentPolicy) {
        this(source, contentPolicy, System::nanoTime);
    }

    /** @param nanoTime 단조 시계 — 시험에서 시간을 직접 흘린다 */
    public FaqAnswerStreamProcessor(AnswerTextSource source, MessageContentPolicy contentPolicy, LongSupplier nanoTime) {
        this.source = source;
        this.contentPolicy = contentPolicy;
        this.nanoTime = nanoTime;
    }

    public Result stream(String publishedBody, SentenceSender sender) {
        Run run = new Run(sender, nanoTime);
        try {
            String evidence = contentPolicy.canonicalize(publishedBody);
            run.gate = new AnswerSentenceGate(evidence, contentPolicy);
            source.stream(evidence, chunk -> run.send(run.gate.accept(chunk)));
            run.send(run.gate.finish());
        } catch (RuntimeException failure) {
            run.stopReason = failure instanceof ConversationException known ? known.getErrorCode().name() : failure.getClass().getSimpleName();
        }
        if (run.limitReason != null && run.stopReason == null) {
            log.info("Support FAQ answer stream limited. reason={}, sent={}", run.limitReason, run.sent);
        }
        if (run.stopReason != null) {
            // 본문 · 문장은 남기지 않는다
            log.info("Support FAQ answer stream stopped. reason={}, sent={}", run.stopReason, run.sent);
        }
        return new Result(run.sent, run.stopReason != null);
    }

    /** 문장 하나를 보낸다. 대화나 게시본이 더는 이 답변을 받지 않으면 {@code false} 다. */
    @FunctionalInterface
    public interface SentenceSender {
        boolean send(int index, String sentence);
    }

    /**
     * @param sent    보낸 문장 수
     * @param stopped 검사 · 재확인 · 예외로 중간에 멈췄다 — 이미 보낸 것이 있으면 거둬야 한다. 문장 수 · 시간 상한에 닿은 것은 거두지 않는다
     */
    public record Result(int sent, boolean stopped) {
    }

    private static final class Run {
        private final SentenceSender sender;
        private final LongSupplier nanoTime;
        private final long startedAt;
        private AnswerSentenceGate gate;
        private int sent;
        private String limitReason;
        private String stopReason;

        private Run(SentenceSender sender, LongSupplier nanoTime) {
            this.sender = sender;
            this.nanoTime = nanoTime;
            this.startedAt = nanoTime.getAsLong();
        }

        /** @return 더 받을지 */
        private boolean send(List<String> sentences) {
            if (stopReason != null || limitReason != null) {
                return false;
            }
            // 같은 조각에서 뒤 문장이 막혔으면 앞 문장도 보내지 않는다 — 보내자마자 거두게 된다
            if (gate.rejection() != null) {
                stopReason = gate.rejection().name();
                return false;
            }
            for (String sentence : sentences) {
                if (sent == MAX_SENTENCES) {
                    limitReason = "SENTENCE_LIMIT";
                    return false;
                }
                if (nanoTime.getAsLong() - startedAt >= TIME_BUDGET.toNanos()) {
                    limitReason = "TIME_BUDGET";
                    return false;
                }
                if (!sender.send(sent, sentence)) {
                    stopReason = "TURN_CHANGED";
                    return false;
                }
                sent++;
            }
            return true;
        }
    }
}
