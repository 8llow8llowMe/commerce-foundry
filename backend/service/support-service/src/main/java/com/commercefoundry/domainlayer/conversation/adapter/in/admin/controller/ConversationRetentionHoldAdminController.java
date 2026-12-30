package com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller;

import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.CONVERSATION_ID;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.RETENTION_HOLD_ID;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.request.ConversationRetentionHoldAdminRequests;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationRetentionHoldAdminResponses.Holds;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationRetentionHoldAdminUseCase;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 상담 보존 보류", description = "분쟁 중인 상담을 본문 보존 정리에서 빼는 보류 · 해제")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/support/conversations/{conversationId}/retention-holds")
public class ConversationRetentionHoldAdminController {

    private final ConversationRetentionHoldAdminUseCase useCase;

    @Operation(summary = "보존 보류 조회", description = "지금 걸려 있는 보류와 지난 보류를 최근 것부터 보여준다. "
        + "contentErased 가 true 면 보존 기간이 지나 이미 지운 메시지가 있다. 대화가 없으면 404 SUPPORT_010 이다.")
    @PreAuthorize(AdminAuthority.CS_READ)
    @GetMapping
    public ResponseEntity<Response<Holds>> get(
        @Parameter(description = "대화 아이디") @PathVariable @Positive(message = CONVERSATION_ID) long conversationId
    ) {
        return ResponseEntity.ok(Response.success(useCase.get(conversationId)));
    }

    @Operation(summary = "보존 보류 걸기", description = "대화를 본문 보존 정리에서 뺀다. 열린 대화에도 미리 걸 수 있다. "
        + "새로 걸면 201, 같은 사유로 이미 걸려 있으면 그대로 200, 다른 사유로 걸려 있으면 409 SUPPORT_032 다. "
        + "이미 지운 본문은 되살아나지 않으니 응답의 contentErased 를 확인한다. 정리 · 다른 처리와 겹쳐 대화를 잠그지 못하면 409 SUPPORT_012 다.")
    @PreAuthorize(AdminAuthority.CS_MANAGE)
    @AdminAudited(action = "CONVERSATION_RETENTION_HOLD_PLACE")
    @PostMapping
    public ResponseEntity<Response<Holds>> place(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "대화 아이디") @PathVariable @Positive(message = CONVERSATION_ID) long conversationId,
        @RequestBody @Valid ConversationRetentionHoldAdminRequests.Place request
    ) {
        var result = useCase.place(conversationId, request.toReason(), admin.memberId());
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(Response.success(result.holds()));
    }

    @Operation(summary = "보존 보류 풀기", description = "보류를 풀면 보존 기간이 지난 대화는 다음 정리부터 다시 대상이다. 같은 사유로 이미 풀었으면 그대로 200, "
        + "다른 사유로 풀었으면 409 SUPPORT_032, 그 대화의 보류가 아니면 404 SUPPORT_033 이다. 대화를 잠그지 못하면 409 SUPPORT_012 다.")
    @PreAuthorize(AdminAuthority.CS_MANAGE)
    @AdminAudited(action = "CONVERSATION_RETENTION_HOLD_RELEASE")
    @PostMapping("/{holdId}/release")
    public ResponseEntity<Response<Holds>> release(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "대화 아이디") @PathVariable @Positive(message = CONVERSATION_ID) long conversationId,
        @Parameter(description = "풀 보류 아이디") @PathVariable @Positive(message = RETENTION_HOLD_ID) long holdId,
        @RequestBody @Valid ConversationRetentionHoldAdminRequests.Release request
    ) {
        return ResponseEntity.ok(Response.success(useCase.release(conversationId, holdId, request.toReason(), admin.memberId())));
    }
}
