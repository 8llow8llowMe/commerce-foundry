package com.commercefoundry.domainlayer.picking.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.request.PickingBatchCreateRequest;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.request.PickingBulkCheckRequest;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.request.PickingSingleCheckRequest;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.response.PickingBatchAdminResponse;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.response.PickingBulkCheckAdminResponse;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.response.PickingHoldingsAdminResponse;
import com.commercefoundry.domainlayer.picking.application.exception.PickingValidationMessage;
import com.commercefoundry.domainlayer.picking.application.port.in.PickingBatchAdminUseCase;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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

@Tag(name = "[어드민] 출고 묶음", description = "출고 묶음 생성·상세 조회·닫기, 주문별 담긴 묶음 조회와 포장 검수")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping(PickingBatchAdminController.PATH)
public class PickingBatchAdminController {
    static final String PATH = "/api/v1/admin/deliveries/picking-batches";

    private static final MediaType CSV = new MediaType("text", "csv", StandardCharsets.UTF_8);

    private final PickingBatchAdminUseCase useCase;

    @Operation(
        summary = "출고 묶음 생성",
        description = "서로 다른 주문 1~20건을 판정한다. 상품 준비 중인 국내 일반 주문을 담고, 제외 주문과 사유를 함께 돌려준다. "
            + "주문 하나는 열린 출고 묶음 하나에만 담긴다 — 다른 묶음에 이미 담긴 주문은 '다른 출고 묶음에 있음'(IN_ANOTHER_BATCH)으로 제외한다. "
            + "대상 주문이 없으면 409(DELIVERY_033), 담을 수 있는 주문이 모두 다른 묶음에 있으면 409(DELIVERY_041), "
            + "같은 주문으로 동시에 만드는 요청과 거듭 부딪히면 409(DELIVERY_042), 주문 정보를 읽지 못하면 503(DELIVERY_036)이다."
    )
    @PreAuthorize(AdminAuthority.FULFILLMENT_MANAGE)
    @AdminAudited(action = "PICKING_BATCH_CREATE")
    @PostMapping
    public ResponseEntity<Response<PickingBatchAdminResponse>> create(
        @AuthenticationPrincipal MemberPrincipal member,
        @Valid @RequestBody PickingBatchCreateRequest request
    ) {
        PickingBatchAdminResponse response = useCase.create(request.toOrderIds(), member.memberId());
        return ResponseEntity.created(URI.create(PATH + "/" + response.batchId())).body(Response.success(response));
    }

    /**
     * 리터럴 경로 {@code /holdings} 는 {@code /{batchId}} 보다 구체적이라 먼저 매칭된다(컨트롤러 시험이 고정한다). 개수 · 형식 검증은 Spring MVC 메서드 검증이
     * 하고({@code @Validated} 없음 — {@code coding-conventions.md} §8-2), 같은 주문의 중복은 400 이 아니라 Processor 가 첫 등장 순서로 합친다.
     */
    @Operation(
        summary = "주문별 담긴 출고 묶음 조회",
        description = "주문 1~20건마다 그 주문을 담은 열린 출고 묶음을 조회한다. 요청한 주문을 모두 요청 순서대로 답하고, 같은 주문은 처음 나온 자리에 한 번만 답한다. "
            + "담긴 열린 묶음이 없으면 batchId 가 null 이다 — 닫힌 묶음은 주문을 담지 않으며, 주문이 있는지는 판정하지 않는다. "
            + "생성이 409(DELIVERY_041)로 막혔을 때 그 주문이 어느 묶음에 있는지 찾는 데 쓴다. "
            + "orderIds 누락은 400(DELIVERY_199), 0건 · 21건 이상은 400(DELIVERY_164), 1 이상의 숫자가 아닌 값은 400(DELIVERY_151)이다."
    )
    @PreAuthorize(AdminAuthority.FULFILLMENT_READ)
    @GetMapping("/holdings")
    public ResponseEntity<Response<PickingHoldingsAdminResponse>> holdings(
        @Parameter(description = "주문 식별자 1~20개 — 쉼표로 잇거나(orderIds=1,2) 파라미터를 되풀이한다(orderIds=1&orderIds=2)", required = true,
            example = "4611686018427387905,4611686018427387906")
        @RequestParam
        @Size(min = 1, max = 20, message = PickingValidationMessage.HOLDING_ORDERS)
        List<@NotNull(message = PickingValidationMessage.ORDER_ID)
            @Pattern(regexp = "[1-9][0-9]{0,18}", message = PickingValidationMessage.ORDER_ID)
            @DecimalMax(value = "9223372036854775807", message = PickingValidationMessage.ORDER_ID) String> orderIds
    ) {
        return ResponseEntity.ok(Response.success(useCase.holdings(orderIds.stream().map(Long::parseLong).toList())));
    }

    @Operation(summary = "출고 묶음 상세", description = "상품 옵션별 피킹 수량, 대상·제외 주문, 검수 이력을 조회한다. 없는 묶음은 404(DELIVERY_034)다.")
    @PreAuthorize(AdminAuthority.FULFILLMENT_READ)
    @GetMapping("/{batchId}")
    public ResponseEntity<Response<PickingBatchAdminResponse>> detail(@Parameter(description = "출고 묶음 식별자", example = "4611686018427387904") @PathVariable long batchId) {
        return ResponseEntity.ok(Response.success(useCase.detail(batchId)));
    }

    @Operation(
        summary = "피킹 리스트 내려받기",
        description = "출고 묶음 한 개의 상품 옵션별 합계와 주문별 수량을 CSV 파일로 내려받는다. 없는 묶음은 404(DELIVERY_034)다."
    )
    @ApiResponse(
        responseCode = "200",
        description = "피킹 리스트 CSV 파일(UTF-8 BOM)",
        content = @Content(mediaType = "text/csv", schema = @Schema(type = "string", format = "binary"))
    )
    @ApiResponse(responseCode = "404", description = "존재하지 않는 출고 묶음(DELIVERY_034)", content = @Content(mediaType = "application/json"))
    @PreAuthorize(AdminAuthority.FULFILLMENT_READ)
    @AdminAudited(action = "PICKING_LIST_DOWNLOAD")
    @GetMapping("/{batchId}/picking-list")
    public ResponseEntity<byte[]> downloadPickingList(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "출고 묶음 식별자", example = "4611686018427387904") @PathVariable long batchId
    ) {
        byte[] csv = useCase.downloadPickingList(batchId, member.memberId());
        ContentDisposition attachment = ContentDisposition.attachment().filename("picking-list-" + batchId + ".csv").build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(CSV)
            .header(HttpHeaders.CONTENT_DISPOSITION, attachment.toString()).body(csv);
    }

    @Operation(
        summary = "포장 일괄 검수",
        description = "출고 묶음 한 개에서 대상 주문 수 이하로 포장 검수를 보낸다. 주문별 결과를 요청 순서대로 반환한다. "
            + "동시 검수 충돌은 해당 주문 결과의 DELIVERY_037로 표시하며, 같은 수량으로 다시 보낼 수 있다. "
            + "이 묶음이 점유하지 않는 주문(새 출고 묶음에서 작업)은 해당 주문 결과의 DELIVERY_044로 표시하고 기록하지 않는다. "
            + "닫힌 묶음이면 요청 전체가 409(DELIVERY_043)이며, 그 전에 커밋된 주문의 기록은 남는다."
    )
    @PreAuthorize(AdminAuthority.FULFILLMENT_MANAGE)
    @AdminAudited(action = "PICKING_BULK_CHECK")
    @PostMapping("/{batchId}/checks")
    public ResponseEntity<Response<PickingBulkCheckAdminResponse>> checkBulk(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "출고 묶음 식별자", example = "4611686018427387904") @PathVariable long batchId,
        @Valid @RequestBody PickingBulkCheckRequest request
    ) {
        return ResponseEntity.ok(Response.success(useCase.checkBulk(batchId, request.toCommands(), member.memberId())));
    }

    @Operation(
        summary = "주문별 포장 검수",
        description = "상품 옵션별 직접 입력 수량과 바코드별 스캔 수량을 제출한다. 같은 옵션의 수량은 합산한다. "
            + "수량 부족·초과·다른 옵션·미등록 바코드는 200 응답의 검수 이력에 실패 사유를 남긴다. "
            + "같은 수량으로 재시도하면 이력을 추가하지 않는다. 동시 저장 충돌은 409(DELIVERY_037), 바코드 조회 장애는 503(DELIVERY_039)이다. "
            + "닫힌 묶음은 409(DELIVERY_043), 이 묶음이 점유하지 않는 주문은 409(DELIVERY_044)이며 이력을 남기지 않는다."
    )
    @PreAuthorize(AdminAuthority.FULFILLMENT_MANAGE)
    @AdminAudited(action = "PICKING_ORDER_CHECK")
    @PostMapping("/{batchId}/orders/{orderId}/checks")
    public ResponseEntity<Response<PickingBatchAdminResponse>> check(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "출고 묶음 식별자", example = "4611686018427387904") @PathVariable long batchId,
        @Parameter(description = "주문 식별자") @PathVariable @Positive(message = PickingValidationMessage.ORDER_ID) long orderId,
        @Valid @RequestBody PickingSingleCheckRequest request
    ) {
        return ResponseEntity.ok(Response.success(useCase.check(batchId, request.toCommand(orderId), member.memberId())));
    }

    @Operation(
        summary = "출고 묶음 닫기",
        description = "열린 출고 묶음을 닫고 이 묶음이 담은 주문을 풀어 새 출고 묶음에 다시 담을 수 있게 한다. 되돌릴 수 없고, 닫힌 묶음은 상세 조회와 "
            + "피킹 리스트 내려받기만 된다(검수 409 DELIVERY_043). 검수 이력은 그대로 남고 새 묶음으로 넘어가지 않는다. 이미 닫힌 묶음은 처음 닫은 시각 그대로 200 이다. "
            + "없는 묶음은 404(DELIVERY_034), 같은 묶음의 검수 · 닫기와 동시에 겹치면 409(DELIVERY_037)이며 닫지 않았다."
    )
    @PreAuthorize(AdminAuthority.FULFILLMENT_MANAGE)
    @AdminAudited(action = "PICKING_BATCH_CLOSE")
    @PostMapping("/{batchId}/closure")
    public ResponseEntity<Response<PickingBatchAdminResponse>> close(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "출고 묶음 식별자", example = "4611686018427387904") @PathVariable long batchId
    ) {
        return ResponseEntity.ok(Response.success(useCase.close(batchId, member.memberId())));
    }
}
