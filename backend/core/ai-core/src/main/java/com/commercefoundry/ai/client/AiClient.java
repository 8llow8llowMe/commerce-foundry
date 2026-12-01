package com.commercefoundry.ai.client;

import java.time.Duration;
import java.util.Objects;

/**
 * Claude API 호출의 공통 입구. 구현은 언제나 개인정보를 가린 뒤 보낸다 — 가리지 않고 보내는 경로는 없다.
 *
 * <p>서비스는 이 타입을 {@code adapter/out/client} 의 어댑터에서만 쓰고, {@link AiException#reason()} 을 자기 컨텍스트의 오류로 번역한다
 * ({@code ObjectStorageClient} 와 같은 자리, {@code bootstrap-conventions.md} AI). 프롬프트 문구는 {@code PromptTemplates} 의 리소스, 결과 해석은 서비스 몫이다.
 */
public interface AiClient {

    /**
     * 요청 하나를 보내고 텍스트 결과를 받는다.
     *
     * @throws AiException 꺼져 있거나 · 입력이 너무 길거나 · 동시 상한 대기를 넘었거나 · API 가 실패 · 거절했거나 · 마스킹에 실패했을 때.
     *                     {@link AiException.Reason#retryable()} 로 다시 시도할지 가린다
     */
    AiResult complete(AiRequest request);

    /**
     * 요청 하나를 보내고 {@code type} 모양의 구조화 결과를 받는다 — API 의 JSON 출력(스키마는 {@code type} 에서 만든다)으로 받아 파싱한 뒤
     * {@code validator} 로 업무 규칙을 본다. 응답은 신뢰할 수 없는 출력이다 — 스키마가 맞아도 값의 뜻(범위 · 합계 · 허용 값)은 validator 가 본다.
     *
     * @param type      결과 타입. 필드가 단순한 record 를 권한다 — 다형 타입({@code @JsonTypeInfo})은 쓰지 않는다(모델 출력이 만들 클래스를 고르게 된다).
     *                  API 가 받지 않는 스키마(재귀 등)면 SDK 의 예외(호스트 결함)다
     * @param validator 값을 보고 문제 설명 목록을 돌려준다. 비어 있지 않거나 {@code null} 이거나 validator 가 예외를 던지면 {@code INVALID_RESPONSE} 다.
     *                  설명 · 예외 메시지는 로그에 남기지 않는다(개수 · 타입만)
     * @throws AiException {@link #complete(AiRequest)} 와 같고, 잘렸거나 · 파싱하지 못했거나 · 값이 {@code null} 이거나 · 검증에 실패하면
     *                     {@code INVALID_RESPONSE}(재시도 안 함)
     */
    <T> AiStructuredResult<T> complete(AiRequest request, Class<T> type, AiOutputValidator<T> validator);

    /**
     * 명시적으로 지원하는 공급자로 구조화 요청을 최대 한 번 전송한다.
     * 요청·동시 상한 대기·출력 토큰에 추가 상한을 적용한다. 미지원 구현은 발신 전에 실패한다.
     */
    default <T> AiStructuredResult<T> completeSingleDispatch(
            AiRequest request, Class<T> type, AiOutputValidator<T> validator, SingleDispatchOptions options) {
        throw new AiException(AiException.Reason.DISABLED, request.feature());
    }

    record SingleDispatchOptions(Duration requestTimeout, Duration acquireTimeout, int maxOutputTokens) {
        public SingleDispatchOptions {
            Objects.requireNonNull(requestTimeout, "requestTimeout");
            Objects.requireNonNull(acquireTimeout, "acquireTimeout");
            if (requestTimeout.isZero() || requestTimeout.isNegative() || acquireTimeout.isZero() || acquireTimeout.isNegative()
                    || maxOutputTokens < 16) {
                throw new IllegalArgumentException("Invalid single-dispatch limits");
            }
        }
    }

    /** 업무 검증 없이 스키마 · 파싱만 본다. */
    default <T> AiStructuredResult<T> complete(AiRequest request, Class<T> type) {
        return complete(request, type, AiOutputValidator.none());
    }

    /**
     * 다중 턴 대화를 한 번 부른다(도구 호출 포함). 호출 한 번 = 응답 한 번 = 원장 한 행이다 — 도구 루프는 호출자가 돈다({@link AiConversationResult} 예시).
     * 이력 전체(텍스트 · 도구 결과 · 다시 보내는 도구 인자)를 가리고 {@code ai.max-input-chars} 로 묶는다. 순서 · 계량은 {@link #complete(AiRequest)} 와 같다.
     *
     * @throws AiException {@link #complete(AiRequest)} 와 같고, 거절이면 {@code REFUSED}, 텍스트도 도구 호출도 없거나 · 도구 호출이 잘렸거나 ·
     *                     없는 도구를 불렀거나 · 인자가 스키마 최소 검증에 맞지 않으면 {@code INVALID_RESPONSE}(재시도 안 함)
     */
    AiConversationResult converse(AiConversationRequest request);

    /**
     * {@link #converse} 를 스트리밍으로 부른다 — 텍스트 조각을 {@code listener} 로 차례로 넘기고, 끝나면 최종 결과(도구 호출 포함)를 돌려준다.
     * 호출한 스레드가 끝까지 막힌다(동기). 취소({@link AiStreamListener#onTextDelta} 가 {@code false} · {@link AiStreamHandle#cancel()})하면 스트림을 닫고
     * {@code cancelled} 결과를 돌려준다. 끊김 · 읽기 타임아웃은 스트림을 닫고 {@code UNAVAILABLE}, 스트림 중 오류 이벤트는 오류 종류대로 번역한다.
     * {@code listener} 가 던진 예외는 스트림을 닫고 계량을 마친 뒤 그대로 나간다.
     *
     * @throws AiException {@link #converse} 와 같다
     */
    AiConversationResult converseStreaming(AiConversationRequest request, AiStreamListener listener);
}
