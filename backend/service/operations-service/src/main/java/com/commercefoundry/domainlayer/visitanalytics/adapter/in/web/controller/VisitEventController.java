package com.commercefoundry.domainlayer.visitanalytics.adapter.in.web.controller;

import com.commercefoundry.domainlayer.visitanalytics.adapter.in.support.VisitAnalyticsHttpErrors;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.support.VisitEventFields;
import com.commercefoundry.domainlayer.visitanalytics.application.command.RecordPageViewCommand;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitCountry;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitUtm;
import com.commercefoundry.domainlayer.visitanalytics.application.port.in.VisitEventWebUseCase;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@Tag(name = "방문 분석", description = "동의한 상품 상세 조회 · 페이지 조회 · 체류 시간 수집")
@RestController
public class VisitEventController {

    private static final int BODY_LIMIT = 1024;
    private static final String CLIENT_SUBJECT_HEADER = "X-Client-Subject";
    /** 게이트웨이가 외부 값을 지우고 GeoIP 로 확인한 국가 코드 하나만 싣는다 (docs/visit-analytics.md). */
    private static final String VISIT_COUNTRY_HEADER = "X-Visit-Country";
    private static final Pattern SUBJECT = Pattern.compile("[A-Za-z0-9_-]{22}");
    private static final Pattern EVENT_ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    private static final Pattern PRODUCT_ID = Pattern.compile("[1-9][0-9]{0,18}");
    private static final Pattern BOT = Pattern.compile("bot|crawl|spider|slurp|headless|preview", Pattern.CASE_INSENSITIVE);
    private static final Set<String> PAGE_VIEW_REQUIRED = Set.of("type", "eventId", "page", "landing", "consent");
    private static final Set<String> PAGE_VIEW_ALLOWED =
        Set.of("type", "eventId", "page", "landing", "consent", "referrerHost", "utmSource", "utmMedium", "utmCampaign");
    private static final Set<String> DWELL_FIELDS = Set.of("type", "eventId", "page", "seconds", "consent");
    private final VisitEventWebUseCase useCase;
    private final ObjectReader reader;
    private final boolean enabled;
    private final boolean countryCollection;
    private final boolean countryGatewayHeader;

    public VisitEventController(VisitEventWebUseCase useCase, ObjectMapper mapper,
        @Value("${visit-analytics.enabled:${VISIT_ANALYTICS_ENABLED:false}}") boolean enabled,
        @Value("${visit-analytics.country-collection.enabled:${VISIT_ANALYTICS_COUNTRY_COLLECTION_ENABLED:false}}") boolean countryCollection,
        @Value("${visit-analytics.country-collection.gateway-header.enabled:${VISIT_ANALYTICS_COUNTRY_GATEWAY_HEADER_ENABLED:false}}")
        boolean countryGatewayHeader) {
        this.useCase = useCase;
        this.reader = mapper.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        this.enabled = enabled;
        this.countryCollection = countryCollection;
        this.countryGatewayHeader = countryGatewayHeader;
    }

    @Operation(summary = "동의한 방문 이벤트 수집",
        description = "익명·회원 공통. type 은 PRODUCT_VIEW(eventId · productId · consent), PAGE_VIEW(eventId · page · landing · consent, "
            + "선택 referrerHost · utmSource · utmMedium · utmCampaign), DWELL(eventId · page · seconds · consent)입니다. "
            + "eventId 는 UUID v4, page 는 고정 페이지 종류입니다. 본문은 최대 1KiB입니다.")
    @PreAuthorize("permitAll()")
    @PostMapping("/api/v1/analytics/events")
    public ResponseEntity<Void> collect(HttpServletRequest request, @AuthenticationPrincipal MemberPrincipal member) throws IOException {
        if (!enabled) {
            return noContent();
        }

        var subjects = Collections.list(request.getHeaders(CLIENT_SUBJECT_HEADER));
        if (subjects.size() != 1 || !SUBJECT.matcher(subjects.getFirst()).matches()) {
            throw VisitAnalyticsHttpErrors.clientSubjectRequired();
        }

        JsonNode event = readEvent(request);
        if (!event.isObject()) {
            throw VisitAnalyticsHttpErrors.invalidEvent();
        }
        // 형식을 모두 검증한 뒤에 동의 · 제외 여부를 본다 — 미동의 · 봇 · 운영자도 형식이 틀리면 400 이다
        switch (text(event, "type")) {
            case "PRODUCT_VIEW" -> collectProductView(event, request, member);
            case "PAGE_VIEW" -> collectPageView(event, request, member);
            case "DWELL" -> collectDwell(event, request, member);
            default -> throw VisitAnalyticsHttpErrors.invalidEvent();
        }
        return noContent();
    }

    private void collectProductView(JsonNode event, HttpServletRequest request, MemberPrincipal member) {
        JsonNode consent = event.path("consent");
        if (event.size() != 4 || !consent.isBoolean()) {
            throw VisitAnalyticsHttpErrors.invalidEvent();
        }
        UUID eventId = eventId(event);
        String productId = text(event, "productId");
        if (!PRODUCT_ID.matcher(productId).matches()) {
            throw VisitAnalyticsHttpErrors.invalidEvent();
        }
        long id;
        try {
            id = Long.parseLong(productId);
        } catch (NumberFormatException invalidId) {
            throw VisitAnalyticsHttpErrors.invalidEvent();
        }
        if (consent.booleanValue() && !isExcluded(request, member)) {
            useCase.recordProductView(eventId, id);
        }
    }

    private void collectPageView(JsonNode event, HttpServletRequest request, MemberPrincipal member) {
        VisitEventFields.requireFields(event, PAGE_VIEW_REQUIRED, PAGE_VIEW_ALLOWED);
        UUID eventId = eventId(event);
        VisitPage page = VisitEventFields.page(event);
        boolean landing = VisitEventFields.bool(event, "landing");
        boolean consent = VisitEventFields.bool(event, "consent");
        String referrerHost = VisitEventFields.referrerHost(event);
        String utmSource = VisitEventFields.utm(event, "utmSource");
        String utmMedium = VisitEventFields.utm(event, "utmMedium");
        String utmCampaign = VisitEventFields.utm(event, "utmCampaign");
        if (consent && !isExcluded(request, member)) {
            useCase.recordPageView(new RecordPageViewCommand(eventId, page, landing, referrerHost,
                VisitUtm.ofNullable(utmSource, utmMedium, utmCampaign), country(request, landing)));
        }
    }

    /**
     * 국가 수집 OFF 면 null, 아니면 확인된 국가 또는 미확인이다. 국가 입력은 게이트웨이 전달 헤더뿐이고 IP · 본문 · 다른 국가 헤더는 읽지 않는다.
     * 헤더가 정확히 하나이고 허용 코드와 그대로 같을 때만 인정한다 — 보정(trim · 대문자화)하지 않고, 틀려도 400 대신 미확인으로 센다. 값은 로그하지 않는다.
     * 유입만 세는 집계 정책은 VisitAnalyticsProcessor 가 정한다. 여기의 landing 조건은 필요 없는 요청의 헤더를 읽지 않기 위한 것이다.
     */
    private VisitCountry country(HttpServletRequest request, boolean landing) {
        if (!countryCollection) {
            return null;
        }
        if (!countryGatewayHeader || !landing) {
            return VisitCountry.unknown();
        }
        var countries = Collections.list(request.getHeaders(VISIT_COUNTRY_HEADER));
        return countries.size() == 1 ? VisitCountry.of(countries.getFirst()) : VisitCountry.unknown();
    }

    private void collectDwell(JsonNode event, HttpServletRequest request, MemberPrincipal member) {
        VisitEventFields.requireFields(event, DWELL_FIELDS, DWELL_FIELDS);
        UUID eventId = eventId(event);
        VisitPage page = VisitEventFields.page(event);
        long seconds = VisitEventFields.seconds(event);
        if (VisitEventFields.bool(event, "consent") && !isExcluded(request, member)) {
            useCase.recordDwell(eventId, page, seconds);
        }
    }

    private static UUID eventId(JsonNode event) {
        String eventId = text(event, "eventId");
        if (!EVENT_ID.matcher(eventId).matches()) {
            throw VisitAnalyticsHttpErrors.invalidEvent();
        }
        return UUID.fromString(eventId);
    }

    private JsonNode readEvent(HttpServletRequest request) throws IOException {
        String type = request.getContentType();
        String encoding = request.getHeader(HttpHeaders.CONTENT_ENCODING);
        MediaType mediaType;
        try {
            mediaType = type == null ? MediaType.APPLICATION_OCTET_STREAM : MediaType.parseMediaType(type);
            if ((!MediaType.APPLICATION_JSON.equalsTypeAndSubtype(mediaType) && !MediaType.TEXT_PLAIN.equalsTypeAndSubtype(mediaType))
                || (mediaType.getCharset() != null && !StandardCharsets.UTF_8.equals(mediaType.getCharset()))
                || (encoding != null && !"identity".equalsIgnoreCase(encoding))) {
                throw VisitAnalyticsHttpErrors.unsupportedBody();
            }
        } catch (IllegalArgumentException invalidType) {
            throw VisitAnalyticsHttpErrors.unsupportedBody();
        }

        if (request.getContentLengthLong() > BODY_LIMIT) {
            throw VisitAnalyticsHttpErrors.bodyTooLarge();
        }
        byte[] bytes = request.getInputStream().readNBytes(BODY_LIMIT + 1);
        if (bytes.length > BODY_LIMIT) {
            throw VisitAnalyticsHttpErrors.bodyTooLarge();
        }
        try {
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return reader.readValue(json);
        } catch (JacksonException | CharacterCodingException invalidJson) {
            throw VisitAnalyticsHttpErrors.invalidEvent();
        }
    }

    private static String text(JsonNode object, String field) {
        JsonNode value = object.path(field);
        return value.isTextual() ? value.textValue() : "";
    }

    private static boolean isExcluded(HttpServletRequest request, MemberPrincipal member) {
        if (member != null && member.role().isOperator()) {
            return true;
        }
        var agents = Collections.list(request.getHeaders(HttpHeaders.USER_AGENT));
        if (agents.size() != 1) {
            return true;
        }
        String agent = agents.getFirst();
        return agent.isBlank() || BOT.matcher(agent).find();
    }

    private static ResponseEntity<Void> noContent() {
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
