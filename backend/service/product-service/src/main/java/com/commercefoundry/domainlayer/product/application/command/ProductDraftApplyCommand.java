package com.commercefoundry.domainlayer.product.application.command;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * AI 상품 초안 적용 (#359 C2) — 운영자가 검토한 최종 등록 값으로 새 상품을 만든다.
 *
 * @param generationNo 운영자가 검토한 초안 생성 회차
 * @param reviewed 검토한 등록 값(상품 등록과 같은 모양) — 이미지는 비어 있고, 초안에 고정한 이미지를 서버가 붙인다. 만든 어드민은 토큰의 memberId 다
 * @param imageAltTexts 초안 이미지마다 대체 텍스트 하나(없으면 null), 초안 이미지 순서
 * @param confirmedFacts 운영자가 확인했다고 체크한 속성 코드(소재 · 세탁 · 치수 · 원산지 · 인증)
 */
public record ProductDraftApplyCommand(long draftId, long actorMemberId, int generationNo, ProductCreateCommand reviewed, List<String> imageAltTexts,
                                       Set<String> confirmedFacts) {

    public ProductDraftApplyCommand {
        Objects.requireNonNull(reviewed, "reviewed");
        imageAltTexts = imageAltTexts == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(imageAltTexts));
        confirmedFacts = confirmedFacts == null ? Set.of() : Set.copyOf(confirmedFacts);
    }
}
