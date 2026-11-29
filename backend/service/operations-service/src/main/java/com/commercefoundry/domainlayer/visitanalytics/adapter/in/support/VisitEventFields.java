package com.commercefoundry.domainlayer.visitanalytics.adapter.in.support;

import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * 페이지 조회 · 체류 이벤트 칸 검증 (#226) — 어긋나면 모두 400 {@code VISIT_ANALYTICS_100} 이다. 오류 응답 · 로그에 입력 원문을 남기지 않는다.
 * referrer · UTM 에 개인정보(이메일 · 전화번호 형태)가 실려 오면 거절한다.
 */
public final class VisitEventFields {

    private static final Pattern HOST_LABEL = Pattern.compile("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?");
    private static final Pattern UTM = Pattern.compile("[a-z0-9._-]{1,50}");
    /** {@code -} · {@code .} · {@code _} 를 뺀 뒤 숫자 9자리 이상 — 전화번호 형태. */
    private static final Pattern PHONE_LIKE = Pattern.compile("[0-9]{9,}");
    private static final int MAX_HOST_LENGTH = 253;

    private VisitEventFields() {
    }

    /** 객체의 칸 이름이 모두 {@code allowed} 안에 있고 {@code required} 를 모두 가졌는가 — 아니면 400. */
    public static void requireFields(JsonNode event, Set<String> required, Set<String> allowed) {
        if (!allowed.containsAll(event.propertyNames())) {
            throw VisitAnalyticsHttpErrors.invalidEvent();
        }
        for (String field : required) {
            if (!event.has(field)) {
                throw VisitAnalyticsHttpErrors.invalidEvent();
            }
        }
    }

    /** 고정 목록의 페이지 종류 — 목록 밖은 {@code OTHER} 로 바꾸지 않고 400. */
    public static VisitPage page(JsonNode event) {
        JsonNode value = event.path("page");
        if (!value.isString()) {
            throw VisitAnalyticsHttpErrors.invalidEvent();
        }
        return VisitPage.fromCode(value.stringValue()).orElseThrow(VisitAnalyticsHttpErrors::invalidEvent);
    }

    public static boolean bool(JsonNode event, String field) {
        JsonNode value = event.path(field);
        if (!value.isBoolean()) {
            throw VisitAnalyticsHttpErrors.invalidEvent();
        }
        return value.booleanValue();
    }

    /** 선택 칸 — 없으면 null. 소문자 호스트 이름(라벨 규칙, 최대 253자)만 받는다. */
    public static String referrerHost(JsonNode event) {
        if (!event.has("referrerHost")) {
            return null;
        }
        String host = string(event, "referrerHost");
        if (host.length() > MAX_HOST_LENGTH || containsPersonalData(host)) {
            throw VisitAnalyticsHttpErrors.invalidEvent();
        }
        String[] labels = host.split("\\.", -1);
        for (String label : labels) {
            if (!HOST_LABEL.matcher(label).matches()) {
                throw VisitAnalyticsHttpErrors.invalidEvent();
            }
        }
        // 마지막 라벨(최상위 도메인)이 숫자뿐이면 IP 주소 표기다 — 사이트 이름이 아니라 받지 않는다 (RFC 3696 §2)
        if (labels[labels.length - 1].chars().allMatch(Character::isDigit)) {
            throw VisitAnalyticsHttpErrors.invalidEvent();
        }
        return host;
    }

    /** 선택 칸 — 없으면 null. 소문자로 바꾼 뒤 {@code [a-z0-9._-]} 1~50자만 받는다. */
    public static String utm(JsonNode event, String field) {
        if (!event.has(field)) {
            return null;
        }
        String value = string(event, field).toLowerCase(Locale.ROOT);
        if (containsPersonalData(value) || !UTM.matcher(value).matches()) {
            throw VisitAnalyticsHttpErrors.invalidEvent();
        }
        return value;
    }

    /** 1 이상의 정수 초 — 상한은 집계가 자른다. */
    public static long seconds(JsonNode event) {
        JsonNode value = event.path("seconds");
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw VisitAnalyticsHttpErrors.invalidEvent();
        }
        return value.longValue();
    }

    /** 이메일(@) 또는 전화번호(구분 기호를 뺀 숫자 9자리 이상) 형태인가. */
    static boolean containsPersonalData(String value) {
        return value.indexOf('@') >= 0 || PHONE_LIKE.matcher(value.replaceAll("[-._]", "")).find();
    }

    private static String string(JsonNode event, String field) {
        JsonNode value = event.path(field);
        if (!value.isString()) {
            throw VisitAnalyticsHttpErrors.invalidEvent();
        }
        return value.stringValue();
    }
}
