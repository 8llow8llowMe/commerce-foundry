package com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller;

import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.CONVERSATION_ID;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.request.ConversationAdminRequests;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationAdminResponses;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationAdminUseCase;
import com.commercefoundry.persistence.dto.PageResponse;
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
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 상담 대화 관리", description = "상담원 대기 큐 · 상담 수락 · 해결 · 종료")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/support/conversations")
public class ConversationAdminController {

    private final ConversationAdminUseCase useCase;

    @Operation(summary = "상담 대화 목록", description = "상태별 대화를 상담원 연결 요청이 오래된 순으로 보여준다. 상태를 고르지 않으면 상담원 대기 중인 대화다. "
        + "assignee=ME 면 내가 맡은 대화만 보여준다. 상담원 대기 상태에서 대기 시간 범위와 기준 시각을 지정할 수 있다. "
        + "문의 분류(category)와 긴급도(urgency)로 좁힐 수 있고, 조건은 모두 함께 적용한다.")
    @PreAuthorize(AdminAuthority.CS_READ)
    @GetMapping
    public ResponseEntity<Response<PageResponse<ConversationAdminResponses.Summary>>> list(
        @AuthenticationPrincipal MemberPrincipal admin,
        @ParameterObject @Valid @ModelAttribute ConversationAdminRequests.ListQuery request
    ) {
        return ResponseEntity.ok(Response.success(useCase.list(request.toQuery(), admin.memberId())));
    }

    @Operation(summary = "상담 대화 상세", description = "대화 요약과 처리 이력(연결 요청 · 배정 · 상태 변경)을 보여준다. 메시지 본문은 담지 않는다.")
    @PreAuthorize(AdminAuthority.CS_READ)
    @GetMapping("/{conversationId}")
    public ResponseEntity<Response<ConversationAdminResponses.Detail>> get(
        @Parameter(description = "대화 아이디") @PathVariable @Positive(message = CONVERSATION_ID) long conversationId
    ) {
        return ResponseEntity.ok(Response.success(useCase.get(conversationId)));
    }

    @Operation(summary = "상담 수락 · 지정 배정 · 재배정", description = "본문 없이 대기 중인 대화를 내가 맡는다. "
        + "assigneeMemberId를 보내면 대기 중이거나 상담 중인 대화를 해당 운영자에게 배정한다. "
        + "이미 지정 대상이 담당 중이면 그대로 성공한다. 대상이 배정 불가면 400 SUPPORT_024, 경합 또는 배정 불가 상태면 409 SUPPORT_021이다.")
    @PreAuthorize(AdminAuthority.CS_MANAGE)
    @AdminAudited(action = "CONVERSATION_ASSIGN")
    @PostMapping("/{conversationId}/assign")
    public ResponseEntity<Response<ConversationAdminResponses.Detail>> assign(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "대화 아이디") @PathVariable @Positive(message = CONVERSATION_ID) long conversationId,
        @RequestBody(required = false) @Valid ConversationAdminRequests.Assignment request
    ) {
        var detail = request == null
            ? useCase.assign(conversationId, admin.memberId())
            : useCase.assignTo(conversationId, request.toAssigneeMemberId(), admin.memberId());
        return ResponseEntity.ok(Response.success(detail));
    }

    @Operation(summary = "상담 해결 · 종료", description = "상담 중인 대화를 해결(RESOLVED)로, 대기 · 상담 중인 대화를 종료(CLOSED)로 바꾼다. "
        + "이미 같은 상태면 그대로 성공이고, 바꿀 수 없는 상태면 409 SUPPORT_020이다.")
    @PreAuthorize(AdminAuthority.CS_MANAGE)
    @AdminAudited(action = "CONVERSATION_STATUS_CHANGE")
    @PatchMapping("/{conversationId}/status")
    public ResponseEntity<Response<ConversationAdminResponses.Detail>> changeStatus(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "대화 아이디") @PathVariable @Positive(message = CONVERSATION_ID) long conversationId,
        @RequestBody @Valid ConversationAdminRequests.StatusChange request
    ) {
        return ResponseEntity.ok(Response.success(useCase.changeStatus(conversationId, request.toCommand(), admin.memberId())));
    }

    @Operation(summary = "상담 메시지 목록", description = "cursor 다음 순번부터 오름차순으로 보여준다. 다음 조회에는 nextCursor 를 보낸다. 개인정보는 저장 때 가려져 있다.")
    @PreAuthorize(AdminAuthority.CS_READ)
    @GetMapping("/{conversationId}/messages")
    public ResponseEntity<Response<ConversationAdminResponses.MessagePage>> messages(
        @Parameter(description = "대화 아이디") @PathVariable @Positive(message = CONVERSATION_ID) long conversationId,
        @Parameter(description = "메시지 커서, 기본 0") @RequestParam(defaultValue = "0") long cursor,
        @Parameter(description = "크기 1~100, 기본 20") @RequestParam(defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(Response.success(useCase.messages(conversationId, cursor, size)));
    }

    @Operation(summary = "상담원 답장 보내기", description = "내가 맡아 상담 중인 대화에만 보낼 수 있다(그 밖 409 SUPPORT_023). 소문자 canonical UUID 멱등 키를 쓰며, "
        + "같은 키로 다시 보내면 처음 보낸 메시지를 그대로 돌려준다. 고객 메시지와 같은 규칙으로 개인정보를 가린다.")
    @PreAuthorize(AdminAuthority.CS_MANAGE)
    @AdminAudited(action = "CONVERSATION_MESSAGE_SEND")
    @PostMapping("/{conversationId}/messages")
    public ResponseEntity<Response<ConversationAdminResponses.Message>> sendMessage(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "대화 아이디") @PathVariable @Positive(message = CONVERSATION_ID) long conversationId,
        @Parameter(description = "소문자 canonical UUID 멱등 키") @RequestHeader(value = "Idempotency-Key", required = false) String key,
        @RequestBody ConversationAdminRequests.Message request
    ) {
        return ResponseEntity.ok(Response.success(useCase.sendMessage(conversationId, key, request.content(), admin.memberId())));
    }
}
