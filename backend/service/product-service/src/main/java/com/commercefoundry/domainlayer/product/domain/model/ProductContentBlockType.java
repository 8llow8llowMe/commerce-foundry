package com.commercefoundry.domainlayer.product.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import java.util.Locale;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 상품 상세 콘텐츠 블록 유형 (#810). 같은 유형을 한 상품에 여러 번 둘 수 있다. 착용 영상 · 스타일링 · 사이즈는 갤러리 · 룩 · 사이즈표가 맡아 여기 두지 않는다.
 *
 * <p>어드민 응답은 인자 없는 {@link #toMetadata()}(한국어), 고객 응답은 {@link #toMetadata(Locale)} 로 표시 언어를 고른다.
 */
@Getter
@RequiredArgsConstructor
public enum ProductContentBlockType implements CodeNameDescribable {

    CRAFT("제작 공정", "옷이 만들어지는 과정을 소개합니다.", "Craftsmanship", "How this piece is made."),
    MATERIAL("소재", "원단과 소재를 소개합니다.", "Material", "About the fabric and materials."),
    FIT("착용 정보", "모델의 키와 착용 사이즈를 소개합니다.", "Fit", "The model's height and the size worn.");

    private final String displayName;
    private final String description;
    private final String displayNameEn;
    private final String descriptionEn;

    /** 착용 정보(모델 키 · 착용 사이즈 · 메모)를 갖는 유형인가. FIT 은 반드시 갖고, 그 밖의 유형은 갖지 않는다. */
    public boolean carriesFit() {
        return this == FIT;
    }

    @Override
    public CodeNameDescriptionMetadata toMetadata(Locale locale) {
        return CodeNameDescriptionMetadata.of(name(), ProductText.select(locale, displayName, displayNameEn),
            ProductText.select(locale, description, descriptionEn));
    }
}
