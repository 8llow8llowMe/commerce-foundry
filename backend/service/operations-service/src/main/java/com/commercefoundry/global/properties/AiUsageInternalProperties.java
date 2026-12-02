package com.commercefoundry.global.properties;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI 사용량 원장 internal API 의 호출자별 허용 기능 (#222 A1, {@code bootstrap-conventions.md} AI 원장 internal API).
 *
 * <p><b>닫힌 기본값</b> — 블록이 없거나 목록이 비면 어느 호출자 · 기능의 예약도 허용하지 않는다(403 {@code AI_USAGE_010}). 누가 부를 수 있는지는
 * 컨트롤러의 {@code @PreAuthorize}(지금 {@code support-service} 하나)가 정하고, 이 설정은 그 호출자가 어떤 기능 이름으로 원장을 예약할 수 있는지를 정한다.
 * 판정은 application({@code AiUsageInternalFacade})이 한다. 정산은 이 목록을 보지 않는다 — 예약이 돌려준 원장 호출 아이디로만 닫는다.
 *
 * <p>이름이 틀리면 기동하지 않는다 — 오타가 조용히 403 으로 남지 않게. 메시지에는 키 이름만 싣는다.
 *
 * @param allowedFeatures 호출 서비스 ID({@code spring.application.name}, 서비스 토큰 {@code iss}) → 예약을 허용할 기능 이름(ai-core {@code AiRequest.feature}) 목록
 */
@ConfigurationProperties(prefix = "operations.ai.internal")
public record AiUsageInternalProperties(Map<String, List<String>> allowedFeatures) {

    /** 서비스 ID 모양 — 서비스 토큰 {@code iss} 검증과 같은 소문자 kebab. */
    private static final Pattern SERVICE_ID = Pattern.compile("[a-z][a-z0-9-]{0,62}");
    /** 기능 이름 모양 — ai-core {@code AiRequest.FEATURE_NAME} 과 같다. */
    private static final Pattern FEATURE_NAME = Pattern.compile("[a-z0-9][a-z0-9-]{0,62}");

    public AiUsageInternalProperties {
        Map<String, List<String>> normalized = new LinkedHashMap<>();
        if (allowedFeatures != null) {
            allowedFeatures.forEach((service, features) -> {
                if (service == null || !SERVICE_ID.matcher(service).matches()) {
                    throw new IllegalArgumentException("operations.ai.internal.allowed-features 의 키는 서비스 ID(소문자 kebab)여야 합니다.");
                }
                List<String> names = features == null ? List.of() : features.stream()
                    .filter(name -> name != null && !name.isBlank())
                    .map(String::trim)
                    .distinct()
                    .toList();
                for (String name : names) {
                    if (!FEATURE_NAME.matcher(name).matches()) {
                        throw new IllegalArgumentException("operations.ai.internal.allowed-features." + service + " 의 기능 이름은 영문 소문자 · 숫자 · 하이픈 63자 이하여야 합니다.");
                    }
                }
                normalized.put(service, names);
            });
        }
        allowedFeatures = Map.copyOf(normalized);
    }

    /** 허용 목록이 비어 있는 닫힌 기본값. */
    public static AiUsageInternalProperties closed() {
        return new AiUsageInternalProperties(Map.of());
    }

    /** {@code callerService} 가 {@code feature} 로 원장을 예약할 수 있다. 목록에 없는 호출자 · 기능은 {@code false} 다. */
    public boolean allows(String callerService, String feature) {
        if (callerService == null || feature == null) {
            return false;
        }
        return allowedFeatures.getOrDefault(callerService, List.of()).contains(feature);
    }
}
