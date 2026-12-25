package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 저장할 답변을 {@link AnswerSentenceGate} 로 검사하며 문장 단위로 먼저 보낸다(#222). 트랜잭션을 열지 않는다 — 문장마다 대화를 잠그고 다시 확인하는 일은
 * {@link SentenceSender} 를 주는 Facade 가 짧은 트랜잭션으로 한다. 어떤 실패도 밖으로 던지지 않는다: 최종 답변은 저장 경로가 따로 정한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FaqAnswerStreamProcessor {

    /** 답변 하나에서 먼저 보내는 문장 수. 넘는 나머지는 완성 답변으로만 간다. */
    public static final int MAX_SENTENCES = 30;

    private final AnswerTextSource source;
    private final MessageContentPolicy contentPolicy;

    public Result stream(String publishedBody, SentenceSender sender) {
        Run run = new Run(sender);
        try {
            String evidence = contentPolicy.canonicalize(publishedBody);
            run.gate = new AnswerSentenceGate(evidence, contentPolicy);
            source.stream(evidence, chunk -> run.send(run.gate.accept(chunk)));
            run.send(run.gate.finish());
        } catch (RuntimeException failure) {
            run.stopReason = failure instanceof ConversationException known ? known.getErrorCode().name() : failure.getClass().getSimpleName();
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
     * @param stopped 검사 · 재확인 · 예외로 중간에 멈췄다 — 이미 보낸 것이 있으면 거둬야 한다. 문장 수 상한에 닿은 것은 멈춘 것이 아니다
     */
    public record Result(int sent, boolean stopped) {
    }

    private static final class Run {
        private final SentenceSender sender;
        private AnswerSentenceGate gate;
        private int sent;
        private boolean full;
        private String stopReason;

        private Run(SentenceSender sender) {
            this.sender = sender;
        }

        /** @return 더 받을지 */
        private boolean send(List<String> sentences) {
            if (stopReason != null || full) {
                return false;
            }
            // 같은 조각에서 뒤 문장이 막혔으면 앞 문장도 보내지 않는다 — 보내자마자 거두게 된다
            if (gate.rejection() != null) {
                stopReason = gate.rejection().name();
                return false;
            }
            for (String sentence : sentences) {
                if (sent == MAX_SENTENCES) {
                    full = true;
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
