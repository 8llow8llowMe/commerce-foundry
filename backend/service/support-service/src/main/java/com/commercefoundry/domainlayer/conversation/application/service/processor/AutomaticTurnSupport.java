package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import java.time.Duration;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** 게시 FAQ 턴과 공개 상품 턴이 함께 쓰는 잠금 재시도 · 사용 한도 판정 · 고정 안내(#222). 상태가 없고 스프링과 무관하다. */
public final class AutomaticTurnSupport {
    // ConversationShipmentTurnFacade 와 같은 값
    private static final int LOCK_ATTEMPTS = 3;
    private static final Duration LOCK_RETRY_DELAY = Duration.ofMillis(25);

    private AutomaticTurnSupport() {
    }

    /**
     * 대화 · 비회원 세션의 짧은 NOWAIT 경합만 다시 시도한다. 그 밖의 예외와 마지막 시도의 경합은 그대로 던진다.
     *
     * @param work 시도마다 새 트랜잭션을 여는 짧은 로컬 작업. 원격 호출을 넣지 않는다
     * @param guestLockUnavailable 비회원 세션 잠금 경합인가 — 다른 컨텍스트의 판정이라 부르는 Facade 가 넘긴다
     */
    public static <T> T retryBusyConversation(Supplier<T> work, Predicate<RuntimeException> guestLockUnavailable) {
        for (int attempt = 1; ; attempt++) {
            try {
                return work.get();
            } catch (RuntimeException failure) {
                if (!conversationLockUnavailable(failure) && !guestLockUnavailable.test(failure) || attempt >= LOCK_ATTEMPTS) {
                    throw failure;
                }
                try {
                    Thread.sleep(LOCK_RETRY_DELAY);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw failure;
                }
            }
        }
    }

    private static boolean conversationLockUnavailable(RuntimeException failure) {
        return failure instanceof ConversationException conversation && conversation.getErrorCode() == ConversationErrorCode.LOCK_UNAVAILABLE;
    }

    /**
     * 운영자가 정한 AI 사용 한도 초과는 이관하지 않는다 — 한도가 풀릴 때까지 모든 자동 답변 턴이 상담원 대기로 몰리는 것을 막는다(고정 안내로 답한다).
     * ai-core 는 {@link AiException} 을 감싸지 않고 그대로 던지지만, 감싸여 와도 놓치지 않게 원인 사슬을 함께 본다.
     */
    public static boolean budgetExceeded(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause() == current ? null : current.getCause()) {
            if (current instanceof AiException ai) {
                return ai.reason() == AiException.Reason.BUDGET_EXCEEDED;
            }
        }
        return false;
    }

    /** 자동 답변도 이관도 하지 않을 때의 고정 안내. */
    public static String notice(ConversationLocale locale) {
        return switch (locale) {
            case KO -> "자동 답변을 확인하지 못했습니다. 상담 안내를 확인해 주세요.";
            case EN -> "We could not verify an automatic answer. Please check the support guidance.";
        };
    }
}
