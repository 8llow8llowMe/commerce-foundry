package com.commercefoundry.domainlayer.order.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.item.ClaimAdminItem;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.request.ClaimDecisionRequest;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.request.ClaimNoRefundConfirmationRequest;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.request.ClaimOrderSettlementRequest;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.request.ClaimRefundConfirmationRequest;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.request.ClaimRetryRequest;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.request.ClaimReturnApprovalRequest;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.response.ClaimAdminResponse;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.response.ClaimOrderSettlementPreviewResponse;
import com.commercefoundry.domainlayer.order.application.exception.OrderValidationMessage;
import com.commercefoundry.domainlayer.order.application.model.ClaimAdminFilter;
import com.commercefoundry.domainlayer.order.application.port.in.ClaimAdminUseCase;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 클레임", description = "반품 · 결제 후 취소 클레임 목록 · 상세 조회, 반품 승인 · 거절, 다시 시도 · 수동 환불 확정 · 복원 생략 종결 · 결제 후 취소 거절 · "
    + "'환불 없음' 수동 확정 · 주문 정리")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/claims")
public class ClaimAdminController {
    private final ClaimAdminUseCase useCase;

    @Operation(summary = "클레임 목록 조회", description = "클레임 아이디 내림차순. 유형은 반품(RETURN) · 결제 후 취소(CANCELLATION), 상태는 REQUESTED · APPROVED · "
        + "REFUNDED · COMPLETED · REJECTED · REFUND_FAILED · RESTORATION_FAILED 다(APPROVED 는 반품만). "
        + "예상 환불액 null은 미산정이다. "
        + "page는 0 이상, size는 1~100이며 page×size가 2,147,483,647을 넘으면 조회 전에 400(ORDER_167)이다.")
    @PreAuthorize(AdminAuthority.ORDER_READ)
    @GetMapping
    public ResponseEntity<Response<PageResponse<ClaimAdminItem>>> getClaims(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "주문 아이디. 없으면 전체") @RequestParam(required = false)
        @Positive(message = OrderValidationMessage.ORDER_ID_POSITIVE) Long orderId,
        @Parameter(description = "클레임 유형. 없으면 전체") @RequestParam(required = false) ClaimAdminFilter.Type type,
        @Parameter(description = "클레임 상태. 없으면 전체") @RequestParam(required = false) ClaimAdminFilter.Status status,
        @Parameter(description = "페이지 (0부터)") @RequestParam(defaultValue = "0") @PositiveOrZero(message = OrderValidationMessage.PAGE_MIN) int page,
        @Parameter(description = "페이지 크기 (1~100)") @RequestParam(defaultValue = "20")
        @Min(value = 1, message = OrderValidationMessage.SIZE_RANGE) @Max(value = 100, message = OrderValidationMessage.SIZE_RANGE) int size
    ) {
        return ResponseEntity.ok(Response.success(useCase.getClaims(new ClaimAdminFilter(orderId, type, status, page, size), admin.memberId())));
    }

    @Operation(summary = "클레임 상세 조회", description = "접수 헤더와 항목별 수량/사유. 접수(REQUESTED) 반품은 반품 결정 미리보기(returnDecision — 승인 · 거절 가능 여부 · "
        + "불가 사유 · 기본 귀책 · 귀책별 정책 금액)를, 승인된 반품은 승인 기록(returnApproval — 귀책 · 재고 되돌림 · 차감액 · 승인 시각)을 함께 준다. "
        + "없는 접수는 404(ORDER_032), 양수가 아닌 아이디는 400(ORDER_166).")
    @PreAuthorize(AdminAuthority.ORDER_READ)
    @GetMapping("/{claimId}")
    public ResponseEntity<Response<ClaimAdminResponse>> getClaim(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "클레임 아이디") @PathVariable @Positive(message = OrderValidationMessage.CLAIM_ID_POSITIVE) long claimId
    ) {
        return ResponseEntity.ok(Response.success(useCase.getClaim(claimId, admin.memberId())));
    }

    @Operation(summary = "결제 후 취소 다시 시도", description = "결제 취소 · 재고 복원이 멈춘 취소 접수를 같은 금액 · 같은 접수로 다시 보낸 뒤 현재 상세를 준다. "
        + "본문 expectedVersion 은 상세의 recovery.version 이다. 200 이어도 결제사가 다시 거절했을 수 있으니 status · recovery.situation 을 다시 읽는다. "
        + "버전 불일치 · 동시 변경 409(ORDER_037), 다시 시도할 수 없는 접수 409(ORDER_038), 자동 처리 중 409(ORDER_039), 자동 처리 꺼짐 503(ORDER_040), "
        + "결제 취소 결과 미반영 503(ORDER_036), 없는 접수 404(ORDER_032), expectedVersion 누락 · 음수 400(ORDER_169).")
    @PreAuthorize(AdminAuthority.ORDER_MANAGE)
    @AdminAudited(action = "CLAIM_RETRY")
    @PostMapping("/{claimId}/retries")
    public ResponseEntity<Response<ClaimAdminResponse>> retry(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "클레임 아이디") @PathVariable @Positive(message = OrderValidationMessage.CLAIM_ID_POSITIVE) long claimId,
        @RequestBody @Valid ClaimRetryRequest request
    ) {
        return ResponseEntity.ok(Response.success(useCase.retry(claimId, request.expectedVersion(), admin.memberId())));
    }

    @Operation(summary = "결제 후 취소 · 반품 환불 완료로 확정", description = "결제사 관리자 화면 · 계좌 송금 등으로 실제 환불한 '환불 실패' 접수를 환불 완료로 기록하고 "
        + "재고 복원을 잇는다. 결제사에 환불을 다시 요청하지 않는다 — 실제로 환불한 뒤에만 누른다. 대표 관리자만(SETTLEMENT_MANAGE). "
        + "본문 {expectedVersion, reason, channel, refundedOn?, transferReference?} — channel 은 실제로 환불한 방법 PG(결제사 관리자 화면) · OFF_PG(계좌 송금 등 "
        + "결제사 밖)다. refundedOn(환불일) · transferReference(이체 확인번호)는 결제사 잔액으로 확인할 수 없는 결제(가상계좌 · 해외 통화 등)를 결제사 밖으로 환불했을 때의 근거로 "
        + "둘 다 생략하거나 둘 다 보낸다 — 기능이 꺼져 있거나 channel 이 PG 이거나 확인할 수 있는 결제면 쓰이지 않는다. "
        + "transferReference 는 영문 · 숫자를 하나 이상 넣은 영문 · 숫자 · 하이픈 1~50자이고 계좌번호 · 고객 정보를 입력하지 않는다. "
        + "근거로 확정하기 전에 결제사 관리자 화면에서 이 취소가 처리되지 않았는지 먼저 확인한다. "
        + "확정 전에 결제 기록에 이 환불을 먼저 남기고(결제사 잔액으로 확인), 남겼거나 결제사 환불이 이미 있었을 때만 확정한다. "
        + "응답 refundConfirmation{outcome, channel, pgReconciled}(이 응답에만 있고 상세 조회는 null)의 channel 이 결제 기록의 정본이라 요청과 다를 수 있고, "
        + "outcome ALREADY_REFUNDED 는 결제사 환불이 이미 처리돼 있었다는 뜻이다(따로 송금했다면 이중 환불 확인). "
        + "결제사 거절은 늘, 결과 미확인과 '다른 환불 처리 대기'는 다시 시도 기한(취소는 접수, 반품은 승인 + 14일)이 지나 다시 시도가 닫힌 뒤에만 확정한다. "
        + "취소는 주문이 취소 요청일 때 같은 처리에서 주문을 정리한다(모든 수량이 취소되면 취소 완료, 일부만이면 결제 완료로 돌아간다). "
        + "반품은 주문이 반품 요청일 때만 받고 같은 처리에서 주문을 정리한다. "
        + "버전 불일치 · 동시 변경 409(ORDER_037), 환불 실패가 아님 · 기한 안의 결과 미확인 · 대기(다시 시도) · 주문 상태가 맞지 않음 409(ORDER_041), "
        + "결제 기록에서 환불을 확인하지 못함 409(ORDER_062 — 메시지가 할 일을 안내한다. 가상계좌 · 해외 통화 결제는 근거 없이는 여기서 막히고, "
        + "이미 다른 근거로 기록된 접수면 따로 송금했는지 이중 환불부터 확인한다), "
        + "결제 기록 확인 불가 503(ORDER_063 — 결제 쪽에는 기록됐을 수 있어 같은 동작을 다시 한다), 자동 처리 꺼짐 503(ORDER_040), 없는 접수 404(ORDER_032), "
        + "사유 없음 · 공백만 400(ORDER_170) · 200자 초과(ORDER_148) · 제어 · 서식 문자(ORDER_151), channel 없음 · PG/OFF_PG 밖 400(ORDER_175), "
        + "refundedOn 없음(이체 확인번호만 옴) · 형식 오류 400(ORDER_180), transferReference 없음(환불일만 옴) · 형식 오류 400(ORDER_181), "
        + "expectedVersion 400(ORDER_169), 양수가 아닌 아이디 400(ORDER_166).")
    @PreAuthorize(AdminAuthority.SETTLEMENT_MANAGE)
    @AdminAudited(action = "CLAIM_REFUND_CONFIRM")
    @PostMapping("/{claimId}/refund-confirmation")
    public ResponseEntity<Response<ClaimAdminResponse>> confirmRefund(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "클레임 아이디") @PathVariable @Positive(message = OrderValidationMessage.CLAIM_ID_POSITIVE) long claimId,
        @RequestBody @Valid ClaimRefundConfirmationRequest request
    ) {
        return ResponseEntity.ok(Response.success(useCase.confirmRefund(request.toCommand(claimId), admin.memberId())));
    }

    @Operation(summary = "결제 후 취소 · 반품 재고 복원 없이 종결", description = "재고 복원이 거절된 취소 · 반품 접수를 복원 없이 완료로 닫는다. 재고는 재고 조정 화면에서 먼저 맞춘다. "
        + "반품과 일부 수량만 취소한 접수는 주문 상태를 보지 않는다. "
        + "복원 결과 미확인 접수는 실제로 복원됐을 수 있어 종결할 수 없다(다시 시도). 주문 상태가 맞지 않아 닫힌 접수도 종결 대상이 아니다. "
        + "대표 관리자만(SETTLEMENT_MANAGE). 본문 {expectedVersion, reason}. "
        + "버전 불일치 409(ORDER_037), 종결할 수 없는 접수 · 주문 전 수량 취소인데 주문이 취소 완료가 아님 409(ORDER_041), 없는 접수 404(ORDER_032), "
        + "본문 검증 400(ORDER_169 · 170 · 148 · 151), 양수가 아닌 아이디 400(ORDER_166).")
    @PreAuthorize(AdminAuthority.SETTLEMENT_MANAGE)
    @AdminAudited(action = "CLAIM_COMPLETE")
    @PostMapping("/{claimId}/completion")
    public ResponseEntity<Response<ClaimAdminResponse>> complete(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "클레임 아이디") @PathVariable @Positive(message = OrderValidationMessage.CLAIM_ID_POSITIVE) long claimId,
        @RequestBody @Valid ClaimDecisionRequest request
    ) {
        return ResponseEntity.ok(Response.success(useCase.complete(claimId, request.expectedVersion(), request.reason(), admin.memberId())));
    }

    @Operation(summary = "반품 승인", description = "검수를 마친 반품 접수를 승인하고 환불 · 재고 복원을 이어 현재 상세를 준다. 환불액은 서버가 상세의 반품 결정 미리보기와 같은 "
        + "판정 · 산식으로 다시 계산한다. 본문 {expectedVersion, fault(선택, 없으면 기본 귀책), restock, deductionAmount, expectedRefundAmount} — "
        + "expectedRefundAmount 는 화면에서 본 '고른 귀책의 정책 금액 − 차감액'이다. 200 이어도 결제사가 환불을 거절했을 수 있으니 status · recovery.situation 을 다시 읽는다. "
        + "버전 불일치 · 동시 변경(같은 주문 잠금 경합 포함) 409(ORDER_037), 결정할 수 없는 반품(접수가 아님 · 주문이 반품 요청이 아님) 409(ORDER_042), "
        + "같은 주문의 다른 반품 환불 진행 중 409(ORDER_043), 환불액 0 이하 409(ORDER_044), 환불액 계산 불가(주문 · 결제 기록 이상) 409(ORDER_045), "
        + "환불액 · 통화가 화면과 다름 409(ORDER_046), 자동 처리 꺼짐 503(ORDER_040), 결제 취소 결과 미반영 503(ORDER_036), 없는 접수 404(ORDER_032), "
        + "본문 검증 400(expectedVersion ORDER_169 · restock ORDER_171 · deductionAmount ORDER_172 · expectedRefundAmount ORDER_173 · 모르는 귀책 · 통화 ORDER_100), "
        + "양수가 아닌 아이디 400(ORDER_166).")
    @PreAuthorize(AdminAuthority.ORDER_MANAGE)
    @AdminAudited(action = "CLAIM_RETURN_APPROVE")
    @PostMapping("/{claimId}/return-approval")
    public ResponseEntity<Response<ClaimAdminResponse>> approveReturn(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "클레임 아이디") @PathVariable @Positive(message = OrderValidationMessage.CLAIM_ID_POSITIVE) long claimId,
        @RequestBody @Valid ClaimReturnApprovalRequest request
    ) {
        return ResponseEntity.ok(Response.success(useCase.approveReturn(request.toCommand(claimId), admin.memberId())));
    }

    @Operation(summary = "반품 거절", description = "반품 접수를 거절(끝)하고 현재 상세를 준다. 환불 · 재고 복원이 없다. 같은 주문에 열린 반품이 없으면 주문이 배송 완료(정산한 반품이 "
        + "모든 수량이면 반품 완료)로 돌아가고 주문 이력에 사유가 남는다. 다른 반품 환불이 진행 중이어도 거절할 수 있다. 본문 {expectedVersion, reason}. "
        + "버전 불일치 · 동시 변경(같은 주문 잠금 경합 포함) 409(ORDER_037), 결정할 수 없는 반품(접수가 아님 · 주문이 반품 요청이 아님) 409(ORDER_042), "
        + "없는 접수 404(ORDER_032), 본문 검증 400(ORDER_169 · 170 · 148 · 151), 양수가 아닌 아이디 400(ORDER_166).")
    @PreAuthorize(AdminAuthority.ORDER_MANAGE)
    @AdminAudited(action = "CLAIM_RETURN_REJECT")
    @PostMapping("/{claimId}/return-rejection")
    public ResponseEntity<Response<ClaimAdminResponse>> rejectReturn(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "클레임 아이디") @PathVariable @Positive(message = OrderValidationMessage.CLAIM_ID_POSITIVE) long claimId,
        @RequestBody @Valid ClaimDecisionRequest request
    ) {
        return ResponseEntity.ok(Response.success(useCase.rejectReturn(claimId, request.expectedVersion(), request.reason(), admin.memberId())));
    }

    @Operation(summary = "결제 후 취소 거절", description = "결제사가 환불을 거절해 멈춘 결제 후 취소를 거절(끝)하고 주문을 취소 요청 전 상태(결제 완료 · 제작 중 · 상품 준비중)로 "
        + "되돌린 뒤 현재 상세를 준다. 누르면 결제사에 이 취소의 환불이 없었는지 한 번 확인하고, 없었음이 확인된 경우에만 거절한다. 환불 · 재고 복원은 하지 않는다. "
        + "주문 이력에 사유가 남고 고객에게는 상태 '거절' 만 보인다(사유 · 알림 없음). 대표 관리자만(SETTLEMENT_MANAGE). 본문 {expectedVersion, reason}. "
        + "상세의 recovery.cancellationRejectable 이 true 인 접수만 대상이다. "
        + "버전 불일치 · 동시 변경(같은 주문 잠금 경합 포함) 409(ORDER_037), 거절할 수 없는 접수(결제사 거절이 아님 · 결과 미확인 · 자동 처리 중 · 주문이 취소 요청이 아님 · "
        + "같은 주문의 다른 취소 진행 중 · 결제 기록 불일치 · 되돌릴 상태를 확인할 수 없음) 409(ORDER_041), 결제사에서 이미 환불됨 409(ORDER_052 — 환불 완료로 확정), "
        + "결제사에서 환불 없음을 확인하지 못함 409(ORDER_053), 결제사 조회로 확인할 수 없는 결제 409(ORDER_078 — '환불 없음' 수동 확정이 켜져 있을 때만, "
        + "꺼져 있으면 ORDER_053), 결제사 확인 불가 503(ORDER_054), 없는 접수 404(ORDER_032), "
        + "본문 검증 400(ORDER_169 · 170 · 148 · 151), 양수가 아닌 아이디 400(ORDER_166).")
    @PreAuthorize(AdminAuthority.SETTLEMENT_MANAGE)
    @AdminAudited(action = "CLAIM_CANCELLATION_REJECT")
    @PostMapping("/{claimId}/cancellation-rejection")
    public ResponseEntity<Response<ClaimAdminResponse>> rejectCancellation(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "클레임 아이디") @PathVariable @Positive(message = OrderValidationMessage.CLAIM_ID_POSITIVE) long claimId,
        @RequestBody @Valid ClaimDecisionRequest request
    ) {
        return ResponseEntity.ok(Response.success(useCase.rejectCancellation(claimId, request.expectedVersion(), request.reason(), admin.memberId())));
    }

    @Operation(summary = "결제 후 취소 '환불 없음' 수동 확정", description = "결제사 조회로 환불 여부를 확인할 수 없는 결제(가상계좌 · 해외 통화 등)의 환불 실패 취소를, "
        + "대표가 결제사 관리자 화면에서 이 취소의 환불이 없었음을 확인한 근거로 거절(끝)하고 주문을 취소 요청 전 상태로 되돌린 뒤 현재 상세를 준다. 결제사를 부르지 않는다. "
        + "결제 쪽에 '환불 없음'을 먼저 봉인하고(되돌릴 수 없다 — 이 취소의 환불 경로가 닫힌다) 봉인이 확정된 경우에만 거절한다. 환불 · 재고 복원은 하지 않는다. "
        + "일반 취소 거절이 409(ORDER_078)로 안내한 접수에 쓴다. 대표 관리자만(SETTLEMENT_MANAGE). "
        + "본문 {expectedVersion, reason, evidenceSource:\"PG_CONSOLE\", irreversibleAcknowledged:true} — reason 은 결제 기록의 확인 근거이자 결정 사유다. "
        + "결과를 받지 못했거나(503 ORDER_080) 저장이 겹쳐(409 ORDER_037) 다시 보낼 때는 같은 대표가 메모를 한 글자도 바꾸지 않고 보낸다(버전은 상세를 다시 읽은 값). "
        + "버전 불일치 · 동시 변경(같은 주문 잠금 경합 포함) 409(ORDER_037), 거절할 수 없는 접수 409(ORDER_041), 결제사에서 이미 환불됨 409(ORDER_052), "
        + "'환불 없음'으로 확정하지 못함 409(ORDER_079 — 메시지가 할 일을 안내한다), 결제 쪽 결과 확인 불가 503(ORDER_080), 기능 꺼짐 503(ORDER_081), 없는 접수 404(ORDER_032), "
        + "본문 검증 400(expectedVersion ORDER_169 · 메모 ORDER_170 · 148 · 151 · evidenceSource ORDER_178 · irreversibleAcknowledged ORDER_179), "
        + "양수가 아닌 아이디 400(ORDER_166).")
    @PreAuthorize(AdminAuthority.SETTLEMENT_MANAGE)
    @AdminAudited(action = "CLAIM_NO_REFUND_CONFIRM")
    @PostMapping("/{claimId}/no-refund-confirmation")
    public ResponseEntity<Response<ClaimAdminResponse>> confirmNoRefundManually(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "클레임 아이디") @PathVariable @Positive(message = OrderValidationMessage.CLAIM_ID_POSITIVE) long claimId,
        @RequestBody @Valid ClaimNoRefundConfirmationRequest request
    ) {
        return ResponseEntity.ok(Response.success(useCase.confirmNoRefundManually(request.toCommand(claimId), admin.memberId())));
    }

    @Operation(summary = "결제 후 취소 · 반품 주문 정리 미리보기", description = "환불은 기록됐는데 주문 상태가 맞지 않아 멈춘 결제 후 취소 · 반품"
        + "(처리 상황 ORDER_STATUS_MISMATCH)을 어떻게 정리할지 보여 준다. 잠그지 않고 아무것도 바꾸지 않으며 결제사를 부르지 않는다. 대상이 아니어도 막힌 이유(blocker)와 함께 200 이다. "
        + "실행 요청에는 version · orderStatus.code · action.code 를 그대로 보낸다. 돈 대조(refundCheck)를 보이므로 대표 관리자만(SETTLEMENT_READ). "
        + "막힌 이유 우선순위는 기능 꺼짐(FEATURE_OFF) → 데이터 이유(NOT_TARGET · ORDER_NOT_SETTLEABLE · OTHER_CANCELLATION_OPEN · REFUND_TOTAL_MISMATCH) → "
        + "자동 처리 꺼짐(AUTO_PROCESSING_OFF, 재고를 되돌리는 정리만)이다. 없는 접수 404(ORDER_032), 양수가 아닌 아이디 400(ORDER_166).")
    @PreAuthorize(AdminAuthority.SETTLEMENT_READ)
    @AdminAudited(action = "CLAIM_ORDER_SETTLEMENT_VIEW")
    @GetMapping("/{claimId}/order-settlement")
    public ResponseEntity<Response<ClaimOrderSettlementPreviewResponse>> previewOrderSettlement(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "클레임 아이디") @PathVariable @Positive(message = OrderValidationMessage.CLAIM_ID_POSITIVE) long claimId
    ) {
        // 화면 버전 · 주문 상태를 실행 요청에 그대로 돌려보내는 값이라 중간 캐시에 남기지 않는다
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.previewOrderSettlement(claimId, admin.memberId())));
    }

    @Operation(summary = "결제 후 취소 · 반품 주문 정리", description = "미리보기에서 본 정리 방법으로 주문 · 클레임을 정리하고 현재 상세를 준다. 결제사에 환불을 요청하지 "
        + "않는다 — 환불은 이미 기록돼 있다. 결제 관리 화면에서 환불을 확인한 뒤에만 누른다. 재고를 손으로 조정 · 보정한 건에는 쓰지 않는다(이 취소 · 반품의 수량을 재고로 "
        + "한 번 더 되돌린다). "
        + "대표 관리자만(SETTLEMENT_MANAGE). 본문 {expectedVersion, expectedOrderStatus, expectedAction, reason} — 앞의 셋은 미리보기의 version · orderStatus.code · "
        + "action.code 그대로다. 취소의 CANCEL_ORDER(취소 완료) · RESUME_ORDER(결제 완료로 복귀) · KEEP_ORDER(그대로)는 같은 처리에서 재고 복원을 이어 status 가 "
        + "COMPLETED · RESTORATION_FAILED · REFUNDED(복원 미확인, 자동 처리 중) 중 하나이고, CLOSE_WITHOUT_RESTOCK(출고된 주문)은 재고 복원 없이 COMPLETED 다. "
        + "반품의 COMPLETE_RETURN(반품 완료) · RESUME_DELIVERED(배송 완료로 복귀) · KEEP_ORDER 는 승인 때 고른 재고 복원 여부를 따른다 — 되돌리면 취소와 같이 재고 복원을 "
        + "잇고, 아니면 COMPLETED 다. "
        + "버전 불일치 · 동시 변경(같은 주문 잠금 경합 포함) 409(ORDER_037), 정리 대상이 아님 409(ORDER_041), 정리 방법을 정할 수 없음 · 다른 취소 진행 중 · "
        + "배송 완료 주문의 다른 반품 진행 중 409(ORDER_074), 환불 합계 불일치 409(ORDER_075), 정리 방법 · 주문 상태가 미리보기와 다름 409(ORDER_076 — 미리보기를 다시 본다), 재시도 스케줄러(자동 처리) 꺼짐 503(ORDER_040), "
        + "주문 정리 꺼짐 · 운영 DDL 미적용 503(ORDER_077), 없는 접수 404(ORDER_032), 본문 검증 400(expectedVersion ORDER_169 · expectedOrderStatus ORDER_176 · "
        + "expectedAction ORDER_177 · 사유 ORDER_170 · 148 · 151), 양수가 아닌 아이디 400(ORDER_166).")
    @PreAuthorize(AdminAuthority.SETTLEMENT_MANAGE)
    @AdminAudited(action = "CLAIM_ORDER_SETTLE")
    @PostMapping("/{claimId}/order-settlement")
    public ResponseEntity<Response<ClaimAdminResponse>> settleOrder(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "클레임 아이디") @PathVariable @Positive(message = OrderValidationMessage.CLAIM_ID_POSITIVE) long claimId,
        @RequestBody @Valid ClaimOrderSettlementRequest request
    ) {
        return ResponseEntity.ok(Response.success(useCase.settleOrder(request.toCommand(claimId), admin.memberId())));
    }
}
