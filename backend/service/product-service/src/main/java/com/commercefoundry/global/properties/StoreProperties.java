package com.commercefoundry.global.properties;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * 스토어(고객사)별 설정 — 브랜드 차이는 코드 분기가 아니라 이 프로퍼티와 기능 플래그로 표현한다 ({@code architecture-guide.md} §9).
 *
 * <p>지금은 product-service 만 쓰므로 서비스 {@code global/properties} 에 둔다. 두 번째 서비스가 쓰게 되면 common-core 로 올린다.
 *
 * @param features 기능 플래그. yml 에 없으면 모두 꺼진 기본값이다
 * @param selectableCurrencies 고객이 {@code ?currency=} 로 고를 수 있는 통화 (#20 C1, {@code usd-pricing-guide.md} C1 절). 비거나 없으면 빈 목록이고
 *                             기능이 꺼진 것이다 — 그때 {@code ?currency=} 는 값과 상관없이 400 {@code PRODUCT_009} 다. 통화를 안 보낸 요청은 이 값과 무관하다.
 *                             모르는 통화 이름은 바인딩에서 거절돼 기동하지 않는다. 중복은 한 번으로 줄이고 순서는 유지한다
 */
@ConfigurationProperties(prefix = "store")
public record StoreProperties(Features features, List<CurrencyCode> selectableCurrencies) {

    @ConstructorBinding
    public StoreProperties {
        features = features == null ? Features.DISABLED : features;
        selectableCurrencies = selectableCurrencies == null
            ? List.of()
            : selectableCurrencies.stream().filter(Objects::nonNull).distinct().toList();
    }

    /** 고객 선택 통화 없음(기능 꺼짐) — 시험 · 수동 구성용. */
    public StoreProperties(Features features) {
        this(features, List.of());
    }

    /**
     * 플래그는 {@code Boolean} 으로 받아 빈 값을 꺼짐으로 정규화한다. 배포 환경이 {@code STORE_FEATURES_CUSTOM_ORDER=} 처럼 빈 환경변수를 넣으면
     * 플레이스홀더 기본값({@code :false}) 대신 빈 문자열로 풀리는데, primitive {@code boolean} 이면 바인딩이 실패해 기동하지 않는다.
     * 정규화한 뒤에는 null 이 아니다. 어느 플래그든 꺼지면 데이터는 그대로 두고 응답에서만 숨긴다.
     *
     * @param customOrder 맞춤 제작(치수 입력 · 제작 안내). 꺼지면 목록 {@code customOrder=false}, 상세 {@code customOrder=null}
     * @param preorder 프리오더(예약 판매) · 발송 예정 안내. 꺼지면 목록 {@code preorder=false}, 상세 {@code preorder=null}
     * @param productVideo 상품 상세 갤러리 영상. 꺼지면 상세 {@code images} 에서 영상을 뺀다
     * @param looks 룩(Shop the Look, #62) 고객 노출. 고객 조회 API 만 본다 — 어드민 룩 관리는 플래그와 무관하게 동작한다
     */
    public record Features(Boolean customOrder, Boolean preorder, Boolean productVideo, Boolean looks) {

        /** 모두 꺼짐 — 닫힌 기본값 ({@code bootstrap-conventions.md} 설정 파일). */
        public static final Features DISABLED = new Features(false, false, false, false);

        public Features {
            customOrder = Boolean.TRUE.equals(customOrder);
            preorder = Boolean.TRUE.equals(preorder);
            productVideo = Boolean.TRUE.equals(productVideo);
            looks = Boolean.TRUE.equals(looks);
        }
    }
}
