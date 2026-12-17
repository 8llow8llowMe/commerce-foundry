package com.commercefoundry.domainlayer.conversation.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import java.util.Locale;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 상담원 대기 안내 (#471) — 상담원 연결을 기다리는 대화가 상담 영업시간 안에 있는지. 저장하지 않고 조회 시점에 계산한다.
 * 고객 응답은 대화 언어(KO · EN)로 표시명 · 설명을 고른다.
 */
@Getter
@RequiredArgsConstructor
public enum HandoffNoticeCode implements CodeNameDescribable {

    RECEIVED_WITHIN_HOURS("상담 운영 시간 접수", "상담원 연결 요청이 접수되었습니다. 순서대로 상담원이 연결됩니다.",
        "Received during support hours", "Your request has been received. An agent will join you in turn."),
    RECEIVED_OUTSIDE_HOURS("상담 운영 시간 외 접수", "지금은 상담 운영 시간이 아닙니다. 요청은 접수되었고 운영 시간에 순서대로 답변드립니다.",
        "Received outside support hours", "We are outside support hours. Your request has been received and an agent will reply in turn once we reopen.");

    private final String displayName;
    private final String description;
    private final String displayNameEn;
    private final String descriptionEn;

    @Override
    public CodeNameDescriptionMetadata toMetadata(Locale locale) {
        boolean english = locale != null && Locale.ENGLISH.getLanguage().equals(locale.getLanguage());
        return CodeNameDescriptionMetadata.of(name(), english ? displayNameEn : displayName, english ? descriptionEn : description);
    }
}
