package com.commercefoundry.domainlayer.conversation.adapter.in.web.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.request.ConversationMessageRequest;
import com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.request.ConversationOpenRequest;
import com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.request.ConversationResolveRequest;
import com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.response.ConversationWebResponses;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationWebUseCase;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "고객 상담", description = "회원 또는 기존 비회원의 본인 대화")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/support/conversations")
public class ConversationWebController {
    private final ConversationWebUseCase useCase;
    private final com.commercefoundry.domainlayer.conversation.application.port.in.ConversationStreamUseCase streamUseCase;

    @Operation(summary = "상담 열기", description = "열린(해결 · 종료 전) 대화가 있으면 그 대화를, 없으면 새 대화를 200 으로 준다. 회원 · 비회원 세션마다 "
        + "열린 대화는 하나다. 멱등 키가 없고 다시 보내도 같은 대화다. 동시에 보낸 요청이 겹치면 한쪽은 409 SUPPORT_016 이며 다시 보내면 열린 대화를 받는다. "
        + "locale 은 새로 만들 때만 쓴다(없으면 400 SUPPORT_111).")
    @PreAuthorize("isAnonymous() or hasRole('CUSTOMER')")
    @PostMapping
    public ResponseEntity<Response<ConversationWebResponses.Detail>> open(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "기존 비회원 자격 증명") @RequestHeader(value = "X-Support-Guest-Token", required = false) String guestToken,
        @RequestBody ConversationOpenRequest request
    ) {
        return ResponseEntity.ok(Response.success(useCase.open(member == null ? null : member.memberId(), guestToken, request.toCommand())));
    }

    @Operation(summary = "본인 상담 대화 조회", description = "회원 JWT가 우선하며 비회원은 기존 토큰을 사용한다. 없는 대화와 타인 대화는 동일한 404다.")
    @PreAuthorize("isAnonymous() or hasRole('CUSTOMER')")
    @GetMapping("/{conversationId}")
    public ResponseEntity<Response<ConversationWebResponses.Detail>> get(
        @Parameter(description = "대화 아이디") @PathVariable long conversationId,
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "기존 비회원 자격 증명") @RequestHeader(value = "X-Support-Guest-Token", required = false) String guestToken
    ) {
        return ResponseEntity.ok(Response.success(useCase.get(conversationId, member == null ? null : member.memberId(), guestToken)));
    }

    @Operation(summary = "본인 상담 메시지 조회", description = "cursor 다음 순번을 오름차순으로 반환한다. 다음 조회에는 nextCursor를 전달한다.")
    @PreAuthorize("isAnonymous() or hasRole('CUSTOMER')")
    @GetMapping("/{conversationId}/messages")
    public ResponseEntity<Response<ConversationWebResponses.MessagePage>> messages(
        @Parameter(description = "대화 아이디") @PathVariable long conversationId,
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "기존 비회원 자격 증명") @RequestHeader(value = "X-Support-Guest-Token", required = false) String guestToken,
        @Parameter(description = "메시지 커서, 기본 0") @RequestParam(defaultValue = "0") long cursor,
        @Parameter(description = "크기 1~100, 기본 20") @RequestParam(defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(Response.success(useCase.messages(conversationId, member == null ? null : member.memberId(), guestToken, cursor, size)));
    }

    @Operation(summary = "고객 메시지 저장 또는 재생",
        description = "소문자 canonical UUID 멱등 키를 사용한다. 신규와 재생은 모두 200이다. "
            + "게시 FAQ 응답을 요청하면 가능한 경우에만 FAQ 답변 또는 안내를 같이 반환한다. "
            + "회원 배송 자동 안내가 켜져 있으면 '배송 조회 주문번호 4611686018427387904' 또는 'Track order 4611686018427387904' 형식으로 배송 상태를 "
            + "요청할 수 있다. 안내는 대화 이력에 저장되며, 의존 서비스 장애 시 상담원 대기로 전환할 수 있다.")
    @PreAuthorize("isAnonymous() or hasRole('CUSTOMER')")
    @PostMapping("/{conversationId}/messages")
    public ResponseEntity<Response<ConversationWebResponses.AppendedMessage>> append(
        @Parameter(description = "대화 아이디") @PathVariable long conversationId,
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "기존 비회원 자격 증명") @RequestHeader(value = "X-Support-Guest-Token", required = false) String guestToken,
        @Parameter(description = "소문자 canonical UUID 멱등 키") @RequestHeader(value = "Idempotency-Key", required = false) String key,
        @RequestBody ConversationMessageRequest request
    ) {
        return ResponseEntity.ok(Response.success(useCase.appendWithFaq(conversationId, member == null ? null : member.memberId(), guestToken, key,
            request.content(), Boolean.TRUE.equals(request.includeFaqAnswer()))));
    }

    @Operation(summary = "상담원 연결 요청", description = "AI 상담을 상담원 대기로 넘긴다. 본문 · 멱등 키가 없고, 이미 대기 · 상담 중이면 바꾸지 않고 200이다. "
        + "종료된 대화는 409 SUPPORT_020, 비회원 연결이 꺼져 있으면 409 SUPPORT_022다.")
    @PreAuthorize("isAnonymous() or hasRole('CUSTOMER')")
    @PostMapping("/{conversationId}/handoff")
    public ResponseEntity<Response<ConversationWebResponses.Detail>> requestHandoff(
        @Parameter(description = "대화 아이디") @PathVariable long conversationId,
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "기존 비회원 자격 증명") @RequestHeader(value = "X-Support-Guest-Token", required = false) String guestToken
    ) {
        return ResponseEntity.ok(Response.success(useCase.requestHandoff(conversationId, member == null ? null : member.memberId(), guestToken)));
    }

    @Operation(summary = "상담원 연결 요청 취소", description = "상담원 대기 중인 대화를 AI 상담으로 되돌린다. 이미 AI 상담이면 바꾸지 않고 200이다. "
        + "상담원이 수락했거나 종료된 대화는 409 SUPPORT_020이다.")
    @PreAuthorize("isAnonymous() or hasRole('CUSTOMER')")
    @PostMapping("/{conversationId}/handoff/cancel")
    public ResponseEntity<Response<ConversationWebResponses.Detail>> cancelHandoff(
        @Parameter(description = "대화 아이디") @PathVariable long conversationId,
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "기존 비회원 자격 증명") @RequestHeader(value = "X-Support-Guest-Token", required = false) String guestToken
    ) {
        return ResponseEntity.ok(Response.success(useCase.cancelHandoff(conversationId, member == null ? null : member.memberId(), guestToken)));
    }

    @Operation(summary = "해결 확인", description = "AI 답변으로 해결됐다고 고객이 확인하면 대화를 해결로 마친다. answerMessageId 는 대화의 마지막 메시지인 공개 AI 답변이어야 하며, "
        + "지난 답변이거나 그 뒤에 새 질문이 있으면 409 SUPPORT_025다. 같은 답변으로 다시 보내면 바꾸지 않고 200이다. "
        + "상담원 대기 · 상담 중이거나 상담원이 마친 대화는 409 SUPPORT_020, 답변 아이디 누락 · 형식 오류는 400 SUPPORT_133이다.")
    @PreAuthorize("isAnonymous() or hasRole('CUSTOMER')")
    @PostMapping("/{conversationId}/resolve")
    public ResponseEntity<Response<ConversationWebResponses.Detail>> confirmResolved(
        @Parameter(description = "대화 아이디") @PathVariable long conversationId,
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "기존 비회원 자격 증명") @RequestHeader(value = "X-Support-Guest-Token", required = false) String guestToken,
        @Valid @RequestBody ConversationResolveRequest request
    ) {
        return ResponseEntity.ok(Response.success(useCase.confirmResolved(conversationId, member == null ? null : member.memberId(), guestToken,
            request.toAnswerMessageId())));
    }

    @Operation(summary = "실시간 연결 티켓 발급", description = "본인 대화의 1회용 연결 티켓(기본 60초)을 준다. path?ticket=<티켓> 으로 WebSocket 을 열고 "
        + "subscribe{afterSeq} 프레임을 보내면 그 다음 메시지부터 순서대로 받는다. 티켓은 한 번만 쓸 수 있다. 없는 대화와 타인 대화는 동일한 404다.")
    @PreAuthorize("isAnonymous() or hasRole('CUSTOMER')")
    @PostMapping("/{conversationId}/stream-tickets")
    public ResponseEntity<Response<ConversationWebResponses.StreamTicket>> issueStreamTicket(
        @Parameter(description = "대화 아이디") @PathVariable long conversationId,
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "기존 비회원 자격 증명") @RequestHeader(value = "X-Support-Guest-Token", required = false) String guestToken
    ) {
        return ResponseEntity.ok(Response.success(streamUseCase.issueTicket(conversationId, member == null ? null : member.memberId(), guestToken)));
    }
}
