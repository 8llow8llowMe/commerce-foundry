package com.commercefoundry.domainlayer.conversation.adapter.in.internal.controller;

import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.HANDOFF_OBSERVATION_MIN_WAIT;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.HANDOFF_OBSERVATION_SIZE;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.response.ConversationHandoffObservationInternalResponse;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationHandoffObservationInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 장기 미수락 상담 관측 (#471) — operations 의 상담 재알림이 주기 조회한다. 읽기 전용, 판정 · 알림은 operations 몫이다. */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/support/handoff-observations")
public class ConversationHandoffObservationInternalController {
    private final ConversationHandoffObservationInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping
    public ResponseEntity<Response<ConversationHandoffObservationInternalResponse>> observe(
        @RequestParam @Min(value = 1, message = HANDOFF_OBSERVATION_MIN_WAIT) @Max(value = 1440, message = HANDOFF_OBSERVATION_MIN_WAIT) int minWaitMinutes,
        @RequestParam(defaultValue = "50") @Min(value = 1, message = HANDOFF_OBSERVATION_SIZE) @Max(value = 100, message = HANDOFF_OBSERVATION_SIZE) int size
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.observe(minWaitMinutes, size)));
    }
}
