package com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller;

import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.CONVERSATION_ID;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.FEEDBACK_PAGE_SIZE;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.request.CsMessageFeedbackAdminRequests;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackAiAnswerPage;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackCreated;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackImprovementPage;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackReasonSummary;
import com.commercefoundry.domainlayer.conversation.application.port.in.CsMessageFeedbackAdminUseCase;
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
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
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

/**
 * 운영자 AI 답변 피드백 어드민 API(#472). {@code support.ai-feedback.enabled=true} 일 때만 경로가 생긴다(기본 꺼짐) —
 * 운영 DB 에 {@code support_cs_message_feedback} DDL(#1027, {@code ddl/support-cs-message-feedback.sql})을 먼저 적용한 뒤 켠다.
 * 꺼져 있으면 네 경로 모두 매핑이 없어 404 다.
 */
@Tag(name = "[어드민] 상담 AI 답변 피드백", description = "대화의 AI 답변 목록 · AI 답변 피드백 등록 · 개선 목록 · 사유별 집계")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/support")
@ConditionalOnProperty(prefix = "support.ai-feedback", name = "enabled", havingValue = "true")
public class CsMessageFeedbackAdminController {

    private final CsMessageFeedbackAdminUseCase useCase;

    @Operation(summary = "AI 답변 피드백 등록",
        description = "대화의 AI 답변에 잘못된 답변 · 근거 없음 · 정책 위반을 표시한다. 작성자는 토큰의 운영자다. 메모는 개인정보를 가려 저장한다. "
            + "새로 만들면 201, 같은 운영자가 같은 사유 · 메모로 이미 남겼으면 기존 피드백 200, 다른 사유 · 메모면 409 SUPPORT_031이다. "
            + "그 대화의 AI 답변이 아니면 404 SUPPORT_030이다.")
    @PreAuthorize(AdminAuthority.CS_MANAGE)
    @AdminAudited(action = "CS_MESSAGE_FEEDBACK_CREATE")
    @PostMapping("/conversations/{conversationId}/messages/{messageId}/feedback")
    public ResponseEntity<Response<CsMessageFeedbackCreated>> create(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "대화 아이디") @PathVariable @Positive(message = CONVERSATION_ID) long conversationId,
        @Parameter(description = "피드백할 AI 메시지 아이디") @PathVariable long messageId,
        @RequestBody @Valid CsMessageFeedbackAdminRequests.Create request
    ) {
        var created = useCase.create(conversationId, messageId, admin.memberId(), request.toReason(), request.memo());
        return ResponseEntity.status(created.created() ? HttpStatus.CREATED : HttpStatus.OK).cacheControl(CacheControl.noStore())
            .body(Response.success(created));
    }

    @Operation(summary = "대화의 AI 답변 목록",
        description = "대화의 AI 답변을 cursor 다음 순번부터 오름차순으로 보여준다(어드민 메시지 목록은 AI 답변을 담지 않는다). 본문은 저장 때 개인정보를 가린 값이다. "
            + "messageId 로 피드백을 등록하고 sourceCustomerMessageId 로 고객 메시지 옆에 놓는다. myFeedback 은 요청한 운영자 본인의 피드백이고 없으면 null 이다. "
            + "커서 · 크기 규칙과 오류 코드는 어드민 메시지 목록과 같다(cursor 0~마지막 순번 SUPPORT_114, size 1~100 SUPPORT_115, 대화 없음 404 SUPPORT_010).")
    @PreAuthorize(AdminAuthority.CS_READ)
    @GetMapping("/conversations/{conversationId}/ai-answers")
    public ResponseEntity<Response<CsMessageFeedbackAiAnswerPage>> aiAnswers(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "대화 아이디") @PathVariable @Positive(message = CONVERSATION_ID) long conversationId,
        @Parameter(description = "메시지 순번 커서 — 이 순번 다음부터, 기본 0") @RequestParam(defaultValue = "0") long cursor,
        @Parameter(description = "크기 1~100, 기본 20") @RequestParam(defaultValue = "20") int size
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Response.success(useCase.readAiAnswers(conversationId, admin.memberId(), cursor, size)));
    }

    @Operation(summary = "AI 답변 개선 목록",
        description = "서울 날짜 [from, to)(1~92일)에 표시된 피드백을 작성 시각 최신순으로 보여준다. 피드백한 AI 답변의 저장 본문을 함께 담고, "
            + "작성 운영자는 담지 않는다. 다음 페이지는 같은 from · to 와 응답의 nextCursor 를 cursor 로 보낸다.")
    @PreAuthorize(AdminAuthority.CS_READ)
    @GetMapping("/message-feedbacks")
    public ResponseEntity<Response<CsMessageFeedbackImprovementPage>> improvements(
        @Parameter(description = "시작 날짜(포함, 서울)", example = "2026-11-01")
        @RequestParam @DateTimeFormat(pattern = "uuuu-MM-dd") LocalDate from,
        @Parameter(description = "끝 날짜(제외, 서울)", example = "2026-12-01")
        @RequestParam @DateTimeFormat(pattern = "uuuu-MM-dd") LocalDate to,
        @Parameter(description = "페이지 크기 1~100, 기본 20")
        @RequestParam(defaultValue = "20") @Min(value = 1, message = FEEDBACK_PAGE_SIZE) @Max(value = 100, message = FEEDBACK_PAGE_SIZE) int size,
        @Parameter(description = "다음 페이지 커서 — 직전 응답의 nextCursor, 첫 페이지면 보내지 않는다")
        @RequestParam(required = false) String cursor
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.readImprovements(from, to, size, cursor)));
    }

    @Operation(summary = "AI 답변 피드백 사유별 집계",
        description = "서울 날짜 [from, to)(1~92일)에 표시된 피드백을 사유별로 센다. 대표값은 서로 다른 메시지 수(flaggedMessageCount)다. "
            + "\"잘못된 안내\" 지표는 WRONG_ANSWER 행이고 NO_EVIDENCE 는 따로 본다.")
    @PreAuthorize(AdminAuthority.CS_READ)
    @GetMapping("/feedback/summary")
    public ResponseEntity<Response<CsMessageFeedbackReasonSummary>> summary(
        @Parameter(description = "시작 날짜(포함, 서울)", example = "2026-11-01")
        @RequestParam @DateTimeFormat(pattern = "uuuu-MM-dd") LocalDate from,
        @Parameter(description = "끝 날짜(제외, 서울)", example = "2026-12-01")
        @RequestParam @DateTimeFormat(pattern = "uuuu-MM-dd") LocalDate to
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.readReasonSummary(from, to)));
    }
}
