package com.commercefoundry.domainlayer.knowledge.adapter.in.web.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.knowledge.adapter.in.web.dto.request.KnowledgeFaqRequests;
import com.commercefoundry.domainlayer.knowledge.adapter.in.web.dto.response.KnowledgeFaqResponses;
import com.commercefoundry.domainlayer.knowledge.application.port.in.KnowledgeFaqUseCase;
import com.commercefoundry.persistence.dto.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 고객 FAQ 목록 (#222 FAQ 관리 · #469 고객 FAQ 조회). 비로그인도 읽는 공개 API 다 — {@code permitAll()} 을 명시한다({@code security-guide.md} default-allow 보완 규칙).
 * 현재 게시 포인터가 가리키는 승인 · 게시 · 유효기간 안의 FAQ 유형만 나간다. 정책 · 응답 템플릿 · 초안 · 승인 대기 · 보관본은 나가지 않는다.
 */
@Tag(name = "[고객] 자주 묻는 질문", description = "게시된 FAQ 목록 조회")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/support/faqs")
public class KnowledgeFaqWebController {

    private final KnowledgeFaqUseCase useCase;

    @Operation(summary = "게시 FAQ 목록 조회",
        description = "지정 언어의 게시 FAQ 를 문서 아이디 오름차순으로 반환한다. 다른 언어로 대체하지 않으며 없으면 빈 페이지다. 질문 · 답변은 plain text 다. "
            + "keyword 를 주면 모든 낱말이 질문 또는 답변에 들어 있는 FAQ 만, 질문에 들어 있는 낱말이 많은 순(같으면 문서 아이디 오름차순)으로 반환한다.")
    @PreAuthorize("permitAll()")
    @GetMapping
    public ResponseEntity<Response<PageResponse<KnowledgeFaqResponses.Faq>>> list(
        @ParameterObject @Valid @ModelAttribute KnowledgeFaqRequests.ListQuery request
    ) {
        return ResponseEntity.ok(Response.success(useCase.list(request.toQuery())));
    }
}
