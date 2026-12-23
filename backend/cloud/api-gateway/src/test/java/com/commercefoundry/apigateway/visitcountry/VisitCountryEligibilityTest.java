package com.commercefoundry.apigateway.visitcountry;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import tools.jackson.databind.json.JsonMapper;

/** 국가를 판정해도 되는 이벤트인지 — operations-service {@code VisitEventController.readEvent} 와 같은 본문 규칙이어야 한다 (#226). */
class VisitCountryEligibilityTest {

    private static final String LANDING = "{\"type\":\"PAGE_VIEW\",\"eventId\":\"5aa7e291-a1bb-47f4-9d9a-2fbb162268c9\",\"page\":\"HOME\",\"landing\":true,\"consent\":true}";

    private final VisitCountryEligibility eligibility = new VisitCountryEligibility(JsonMapper.builder().build());

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/json;charset=UTF-8", "APPLICATION/JSON; charset=utf-8", "text/plain", "text/plain;charset=UTF-8"})
    @DisplayName("동의한 유입은 JSON · beacon 텍스트(UTF-8) 모두 적격이다")
    void consentedLandingIsEligible(String contentType) {
        assertThat(eligible(contentType, null, LANDING)).isTrue();
        assertThat(eligible(contentType, "identity", LANDING)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        // 미동의 · 비유입 · 다른 종류
        "{\"type\":\"PAGE_VIEW\",\"landing\":true,\"consent\":false}", "{\"type\":\"PAGE_VIEW\",\"landing\":false,\"consent\":true}",
        "{\"type\":\"PAGE_VIEW\",\"consent\":true}", "{\"type\":\"PAGE_VIEW\",\"landing\":true}",
        "{\"type\":\"PRODUCT_VIEW\",\"landing\":true,\"consent\":true}", "{\"type\":\"DWELL\",\"landing\":true,\"consent\":true}",
        "{\"landing\":true,\"consent\":true}", "{\"type\":\"page_view\",\"landing\":true,\"consent\":true}",
        // 불리언 · 문자열이 아닌 값
        "{\"type\":\"PAGE_VIEW\",\"landing\":\"true\",\"consent\":true}", "{\"type\":\"PAGE_VIEW\",\"landing\":true,\"consent\":1}",
        "{\"type\":[\"PAGE_VIEW\"],\"landing\":true,\"consent\":true}", "{\"type\":null,\"landing\":true,\"consent\":true}",
        // 같은 이름이 두 번 · 뒤에 남은 토큰 · 루트가 객체가 아님 · JSON 이 아님
        "{\"type\":\"PAGE_VIEW\",\"landing\":true,\"consent\":false,\"consent\":true}", "{\"type\":\"PAGE_VIEW\",\"landing\":true,\"consent\":true} {}",
        "[{\"type\":\"PAGE_VIEW\",\"landing\":true,\"consent\":true}]", "\"PAGE_VIEW\"", "null", "", " ", "{", "not json"
    })
    @DisplayName("미동의 · 비유입 · 다른 이벤트 · 형식 위반은 적격이 아니다")
    void otherEventsAreNotEligible(String body) {
        assertThat(eligible("application/json", null, body)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"text/html", "application/xml", "application/problem+json", "application/json;charset=EUC-KR", "application/json;charset=nope", "not a type"})
    @DisplayName("하류가 415 로 거절할 Content-Type 은 적격이 아니다")
    void unsupportedContentTypeIsNotEligible(String contentType) {
        assertThat(eligible(contentType, null, LANDING)).isFalse();
    }

    @Test
    @DisplayName("Content-Type 이 없거나 압축한 본문은 적격이 아니다")
    void missingTypeOrEncodedBodyIsNotEligible() {
        assertThat(eligible(null, null, LANDING)).isFalse();
        assertThat(eligible("application/json", "gzip", LANDING)).isFalse();
    }

    @Test
    @DisplayName("UTF-8 로 풀리지 않는 바이트가 있으면 적격이 아니다")
    void malformedUtf8IsNotEligible() {
        byte[] body = LANDING.replace("HOME", "H?ME").getBytes(StandardCharsets.UTF_8);
        body[new String(body, StandardCharsets.UTF_8).indexOf('?')] = (byte) 0xFF;

        assertThat(eligibility.isEligible(headers("application/json", null), body)).isFalse();
    }

    private boolean eligible(String contentType, String encoding, String body) {
        return eligibility.isEligible(headers(contentType, encoding), body.getBytes(StandardCharsets.UTF_8));
    }

    private static HttpHeaders headers(String contentType, String encoding) {
        HttpHeaders headers = new HttpHeaders();
        if (contentType != null) {
            headers.set(HttpHeaders.CONTENT_TYPE, contentType);
        }
        if (encoding != null) {
            headers.set(HttpHeaders.CONTENT_ENCODING, encoding);
        }
        return headers;
    }
}
