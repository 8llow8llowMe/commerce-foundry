package com.commercefoundry.domainlayer.conversation.adapter.in.internal.controller;

import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.HANDOFF_OBSERVATION_MIN_WAIT;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.HANDOFF_OBSERVATION_SIZE;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.request.ConversationHandoffObservationCursorRequest;
import com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.response.ConversationHandoffObservationInternalResponse;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationHandoffObservationInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 장기 미수락 상담 관측 (#471) — operations 의 상담 재알림이 주기 조회한다. 읽기 전용, 판정 · 알림은 operations 몫이다.
 *
 * <p>keyset 페이지다. 첫 페이지는 커서 없이, 다음 페이지는 직전 응답 마지막 item 의 {@code handoffRequestedAt} · {@code conversationId} 를
 * {@code afterHandoffRequestedAt} · {@code afterConversationId} 로 넘긴다({@code hasMore=false} 면 끝). 파라미터 검증(400)은 메서드 검증이라 권한 판정보다 먼저다.
 */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/support/handoff-observations")
public class ConversationHandoffObservationInternalController {
    private final ConversationHandoffObservationInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping
    public ResponseEntity<Response<ConversationHandoffObservationInternalResponse>> observe(
        @Parameter(description = "대기 시작점부터 기다린 최소 분(포함), 1~1440")
        @RequestParam @Min(value = 1, message = HANDOFF_OBSERVATION_MIN_WAIT) @Max(value = 1440, message = HANDOFF_OBSERVATION_MIN_WAIT) int minWaitMinutes,
        @Parameter(description = "한 페이지 크기, 1~100")
        @RequestParam(defaultValue = "50") @Min(value = 1, message = HANDOFF_OBSERVATION_SIZE) @Max(value = 100, message = HANDOFF_OBSERVATION_SIZE) int size,
        @ParameterObject @Valid @ModelAttribute ConversationHandoffObservationCursorRequest cursor
    ) {
        var body = useCase.observe(minWaitMinutes, size, cursor.toCursor());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(body));
    }
}
