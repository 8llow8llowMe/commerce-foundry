package com.commercefoundry.apigateway.visitcountry;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

/**
 * 국가를 판정해도 되는 이벤트인지 본다 — <b>동의한 유입</b>({@code type=PAGE_VIEW} · {@code landing=true} · {@code consent=true})뿐이다 ({@code visit-analytics.md}, #226).
 * 동의가 확인되기 전에는 주소로 국가를 찾지 않는다.
 *
 * <p>본문은 operations-service 의 {@code VisitEventController.readEvent} 와 같은 규칙으로 읽는다. 규칙이 갈리면 하류가 거절하거나 다르게 읽을 본문에서 국가를 찾게 되므로
 * 한쪽을 바꾸면 다른 쪽도 같이 본다. 읽지 못하면 {@code false} 다 — 오류 응답(400 · 415)은 하류가 만든다.
 */
@Component
public class VisitCountryEligibility {

    private final ObjectReader reader;

    public VisitCountryEligibility(JsonMapper jsonMapper) {
        this.reader = jsonMapper.readerFor(JsonNode.class)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    boolean isEligible(HttpHeaders headers, byte[] body) {
        if (!isReadable(headers)) {
            return false;
        }
        try {
            JsonNode event = reader.readValue(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString());
            return event != null && event.isObject()
                && "PAGE_VIEW".equals(event.path("type").stringValue(null))
                && isTrue(event, "landing")
                && isTrue(event, "consent");
        } catch (JacksonException | CharacterCodingException invalidJson) {
            return false;
        }
    }

    /** JSON · 텍스트(beacon)이고, 문자 집합은 없거나 UTF-8, 압축하지 않은 본문만 읽는다. */
    private static boolean isReadable(HttpHeaders headers) {
        String encoding = headers.getFirst(HttpHeaders.CONTENT_ENCODING);
        if (encoding != null && !"identity".equalsIgnoreCase(encoding)) {
            return false;
        }
        String type = headers.getFirst(HttpHeaders.CONTENT_TYPE);
        if (type == null) {
            return false;
        }
        try {
            MediaType mediaType = MediaType.parseMediaType(type);
            return (MediaType.APPLICATION_JSON.equalsTypeAndSubtype(mediaType) || MediaType.TEXT_PLAIN.equalsTypeAndSubtype(mediaType))
                && (mediaType.getCharset() == null || StandardCharsets.UTF_8.equals(mediaType.getCharset()));
        } catch (IllegalArgumentException invalidType) {
            return false;
        }
    }

    private static boolean isTrue(JsonNode event, String field) {
        JsonNode value = event.path(field);
        return value.isBoolean() && value.booleanValue();
    }
}
