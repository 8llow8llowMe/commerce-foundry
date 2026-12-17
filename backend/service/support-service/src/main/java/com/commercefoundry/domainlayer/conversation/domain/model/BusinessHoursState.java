package com.commercefoundry.domainlayer.conversation.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 관측 시점의 상담 영업시간 판정 (#471, 장기 미수락 관측). 저장하지 않고 조회 시점에 계산한다.
 * {@link #NOT_CONFIGURED} 는 영업시간 설정이 꺼진 상태다 — 항상 운영으로 본다.
 */
@Getter
@RequiredArgsConstructor
public enum BusinessHoursState implements CodeNameDescribable {

    OPEN("상담 영업시간 안", "지금 상담 영업시간입니다. 대기 시간은 지금 이어지는 영업시간의 시작부터 셉니다."),
    CLOSED("상담 영업시간 밖", "지금 상담 영업시간이 아닙니다. 대기를 관측하지 않습니다."),
    NOT_CONFIGURED("영업시간 미설정", "상담 영업시간 설정이 꺼져 있습니다. 대기 시간은 이관 요청 시각부터 셉니다.");

    private final String displayName;
    private final String description;
}
