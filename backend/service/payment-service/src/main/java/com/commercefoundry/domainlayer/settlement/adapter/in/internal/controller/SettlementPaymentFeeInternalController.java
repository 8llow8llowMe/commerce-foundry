package com.commercefoundry.domainlayer.settlement.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.settlement.adapter.in.internal.dto.response.SettlementPaymentFeeInternalResponse;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementValidationMessage;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementPaymentFeeInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 결제별 PG 수수료 조회 (#362, {@code payment-guide.md} §10 "결제별 수수료 조회") — operations 공헌이익 리포트만 부른다. 결제 아이디 벌크 규칙은
 * {@code api-design-guide.md} §1-3 그대로다(1~100개 · 중복은 첫 등장 순서로 한 번 · 없는 아이디는 응답에서 뺀다). 정산 기능이 꺼져 있으면 정산 표를 읽지 않고
 * {@code settlementEnabled=false} · 빈 목록이다.
 *
 * <p>서비스 토큰이 없거나 틀린 요청은 internal 보안 체인이 이 컨트롤러에 닿기 전에 401({@code SECURITY_007})로 막는다({@code security-guide.md} §9).
 * 인증을 통과한 요청에서는 메서드 검증이 {@code @PreAuthorize} 보다 먼저 돈다. 클래스에 {@code @Validated} 를 달지 않는다.
 */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/settlements")
public class SettlementPaymentFeeInternalController {

    /** 한 번에 받는 결제 아이디 상한 — 중복을 포함한 원문 개수로 센다 ({@code api-design-guide.md} §1-3). */
    private static final int MAX_IDS = 100;

    private final SettlementPaymentFeeInternalUseCase useCase;

    @GetMapping("/payment-fees")
    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    public ResponseEntity<Response<SettlementPaymentFeeInternalResponse>> getPaymentFees(
        @RequestParam
        @NotEmpty(message = SettlementValidationMessage.PAYMENT_FEE_IDS_REQUIRED)
        @Size(max = MAX_IDS, message = SettlementValidationMessage.PAYMENT_FEE_IDS_SIZE_MAX)
        List<@NotNull(message = SettlementValidationMessage.PAYMENT_FEE_ID_POSITIVE) @Positive(message = SettlementValidationMessage.PAYMENT_FEE_ID_POSITIVE) Long> ids
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.getPaymentFees(ids)));
    }
}
