package com.commercefoundry.domainlayer.visitanalytics.application.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import java.util.Arrays;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 방문 분석의 페이지 종류 (#226) — URL 경로 · 쿼리 원문 대신 스토어프론트가 고정 목록에서 골라 보낸다(주문 번호 · 검색어 같은 개인정보가 경로에 섞인다).
 * 목록 밖 값은 {@code OTHER} 로 바꾸지 않고 거절한다. 어드민 요약에 {@code {code, name, description}} 으로 내린다.
 */
@Getter
@RequiredArgsConstructor
public enum VisitPage implements CodeNameDescribable {

    HOME("메인", "쇼핑몰 첫 화면입니다."),
    CATEGORY("카테고리", "카테고리별 상품 화면입니다."),
    PRODUCT_LIST("상품 목록", "전체 · 기획전 상품 목록 화면입니다."),
    PRODUCT_DETAIL("상품 상세", "상품 상세 화면입니다."),
    SEARCH("검색", "검색 결과 화면입니다."),
    CART("장바구니", "장바구니 화면입니다."),
    CHECKOUT("주문서", "주문 · 결제 화면입니다."),
    ORDER("주문 내역", "주문 내역 · 주문 상세 화면입니다."),
    MYPAGE("마이페이지", "회원 정보 · 마이페이지 화면입니다."),
    CONTENT("안내 · 콘텐츠", "공지 · 약관 · 브랜드 소개 같은 안내 화면입니다."),
    OTHER("기타", "위 목록에 없는 화면입니다.");

    private final String displayName;
    private final String description;

    /** 정확히 같은 코드만 받는다(대소문자 · 공백을 고치지 않는다). */
    public static Optional<VisitPage> fromCode(String code) {
        return Arrays.stream(values()).filter(page -> page.name().equals(code)).findFirst();
    }
}
