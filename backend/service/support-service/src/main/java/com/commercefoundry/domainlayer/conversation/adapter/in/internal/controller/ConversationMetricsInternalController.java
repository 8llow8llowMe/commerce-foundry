package com.commercefoundry.domainlayer.conversation.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.request.ConversationMetricsRebuildRequest;
import com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.response.ConversationMetricsInternalResponse;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationDailyMetricsUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationMetricsInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/support/metrics")
public class ConversationMetricsInternalController {
    private final ConversationMetricsInternalUseCase useCase;
    private final ConversationDailyMetricsUseCase dailyMetrics;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping
    public ResponseEntity<Response<ConversationMetricsInternalResponse>> read(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant asOf
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.read(from, to, asOf)));
    }

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @PostMapping("/daily-rebuilds")
    public ResponseEntity<Response<Void>> rebuild(@RequestBody ConversationMetricsRebuildRequest request) {
        dailyMetrics.rebuild(request.metricDate(), request.asOf());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Response<Void>> unreadable(HttpMessageNotReadableException exception) {
        return ValidationErrorSupport.toResponse(exception, ConversationMetricsRebuildRequest.INVALID_REQUEST_CODE);
    }
}
