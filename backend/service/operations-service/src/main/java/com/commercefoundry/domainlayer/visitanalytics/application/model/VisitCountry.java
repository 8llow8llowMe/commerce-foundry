package com.commercefoundry.domainlayer.visitanalytics.application.model;

import java.util.Locale;
import java.util.Set;

/**
 * 국가 집계의 한 범주 (#226) — ISO 3166-1 alpha-2 대문자 코드, {@code code} 가 null 이면 미확인이다.
 * {@link #of} 는 허용 목록 밖 값(null · 소문자 · 목록에 없는 코드)을 모두 미확인으로 바꾼다.
 */
public record VisitCountry(String code) {

    private static final Set<String> ISO_CODES = Set.of(Locale.getISOCountries());
    private static final VisitCountry UNKNOWN = new VisitCountry(null);

    public static VisitCountry unknown() {
        return UNKNOWN;
    }

    public static VisitCountry of(String candidate) {
        return isSupported(candidate) ? new VisitCountry(candidate) : UNKNOWN;
    }

    /** 허용 국가 코드(대문자 2자, {@link Locale#getISOCountries()})인가. null 은 false. */
    public static boolean isSupported(String code) {
        return code != null && ISO_CODES.contains(code);
    }
}
