package com.commercefoundry.domainlayer.product.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 재주문 추천 수량의 결정적 산식(#229 ②). 금액을 다루지 않고 자동 발주하지 않는다. AI 설명(#815)은 이 결과를 바꾸지 않는다.
 *
 * <pre>
 * W = 판매 기간, D = min(W, SKU 생성 후 일수) 최소 1
 * sold = 기간 안 결제 확정 수량 − 그 선점에서 결제 후 복원된 수량
 * L = SKU 납기 ?? 기본 납기 ?? 없음, S = 안전 일수, C = 보충 주기
 * reorderPoint = ceil(sold × (L + S) / D), target = ceil(sold × (L + S + C) / D)
 * position = 가용 재고 + (입고 예정 ?? 0)
 * recommended = L 없음 → null, 아니면 max(0, target − position)
 * daysOfCover = sold = 0 → null, 아니면 floor(가용 재고 × D / sold)
 * </pre>
 */
public final class StockReorderPolicy {

    /** 최근 추세 비교 구간(최근 7일 · 직전 7일). */
    public static final int TREND_DAYS = 7;
    public static final int MAX_DAYS = 365;

    private StockReorderPolicy() {
    }

    /** 배포 설정 값. 업무 기본값은 설정 파일이 정하고 코드에 고정하지 않는다. */
    public record Settings(int salesWindowDays, Integer defaultLeadTimeDays, int safetyDays, int coverDays, long lowSampleQuantity) {

        public Settings {
            if (salesWindowDays < TREND_DAYS * 2 || salesWindowDays > MAX_DAYS) {
                throw new IllegalArgumentException("판매 기간은 14~365일이어야 합니다.");
            }
            if (defaultLeadTimeDays != null && (defaultLeadTimeDays < SkuReorderSetting.MIN_LEAD_TIME_DAYS || defaultLeadTimeDays > MAX_DAYS)) {
                throw new IllegalArgumentException("기본 납기는 1~365일이어야 합니다.");
            }
            if (safetyDays < 0 || safetyDays > MAX_DAYS || coverDays < 1 || coverDays > MAX_DAYS || lowSampleQuantity < 0) {
                throw new IllegalArgumentException("안전 일수 0~365, 보충 주기 1~365, 표본 기준 0 이상이어야 합니다.");
            }
        }
    }

    /**
     * 한 SKU의 계산 입력. 판매 수량은 이미 기간 · 구간별로 합산된 값이다.
     *
     * @param restockedAfterIncoming 입고 예정 수량을 입력한 뒤 재고 "입고" 조정이 있었는가
     */
    public record Source(
        long skuId, Instant skuCreatedAt, long availableQuantity, long netSoldQuantity, long recentSoldQuantity, long previousSoldQuantity,
        Integer leadTimeDays, Long incomingQuantity, boolean restockedAfterIncoming
    ) {

        public Source {
            Objects.requireNonNull(skuCreatedAt, "skuCreatedAt");
        }
    }

    /** 목록 정렬 순위가 선언 순서다: 지금 주문 → 납기 미입력 → 충분 → 최근 판매 없음. 어드민 문구는 운영자 업무 언어다. */
    @Getter
    @RequiredArgsConstructor
    public enum Status implements CodeNameDescribable {
        REORDER_NOW("지금 주문 필요", "입고까지 버틸 재고가 부족합니다. 추천 수량만큼 주문을 검토해 주세요."),
        LEAD_TIME_MISSING("납기 입력 필요", "최근 판매가 있지만 납기를 몰라 수량을 계산하지 못했습니다. 납기를 입력해 주세요."),
        SUFFICIENT("재고 충분", "지금 재고와 입고 예정 수량으로 다음 주문 시점까지 버틸 수 있습니다."),
        NO_RECENT_SALES("최근 판매 없음", "판매 기간 동안 판매가 없어 주문을 권하지 않습니다.");

        private final String displayName;
        private final String description;
    }

    @Getter
    @RequiredArgsConstructor
    public enum LeadTimeSource implements CodeNameDescribable {
        SKU("상품별 납기", "이 상품 옵션에 입력한 납기를 썼습니다."),
        DEFAULT("기본 납기", "상품별 납기가 없어 기본 납기를 썼습니다."),
        NONE("납기 없음", "납기를 몰라 추천 수량을 계산하지 않았습니다.");

        private final String displayName;
        private final String description;
    }

    @Getter
    @RequiredArgsConstructor
    public enum Uncertainty implements CodeNameDescribable {
        LEAD_TIME_DEFAULTED("기본 납기 사용", "상품별 납기 대신 기본 납기로 계산했습니다. 실제 납기를 입력하면 더 정확해집니다."),
        INCOMING_UNKNOWN("입고 예정 모름", "이미 주문해 기다리는 수량을 모르는 상태로 계산했습니다. 추천 수량이 많게 나올 수 있습니다."),
        INCOMING_POSSIBLY_STALE("입고 예정 확인 필요", "입고 예정 수량을 입력한 뒤 입고 처리가 있었습니다. 남은 입고 예정 수량을 고쳐 주세요."),
        SHORT_HISTORY("판매 기간 짧음", "등록된 지 오래되지 않아 짧은 기간의 판매로 계산했습니다."),
        LOW_SAMPLE("판매 적음", "판매 수가 적어 계산이 흔들릴 수 있습니다."),
        STOCKOUT_NOW("지금 품절", "품절 기간에는 판매가 잡히지 않아 실제보다 적게 계산됐을 수 있습니다.");

        private final String displayName;
        private final String description;
    }

    public record Suggestion(
        long skuId, long availableQuantity, long netSoldQuantity, int effectiveDays, Long daysOfCover, Integer leadTimeDays,
        LeadTimeSource leadTimeSource, Long incomingQuantity, Long reorderPointQuantity, Long recommendedQuantity,
        long recentSoldQuantity, long previousSoldQuantity, Status status, Set<Uncertainty> uncertainties
    ) {

        public Suggestion {
            uncertainties = uncertainties.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(uncertainties));
        }
    }

    public static Suggestion suggest(Source source, Settings settings, Instant now) {
        int window = settings.salesWindowDays();
        long ageDays = Math.max(0, Duration.between(source.skuCreatedAt(), now).toDays());
        int effectiveDays = (int) Math.max(1, Math.min(window, ageDays));
        long sold = Math.max(0, source.netSoldQuantity());
        long available = Math.max(0, source.availableQuantity());

        Integer leadTime = source.leadTimeDays() != null ? source.leadTimeDays() : settings.defaultLeadTimeDays();
        LeadTimeSource leadTimeSource = source.leadTimeDays() != null ? LeadTimeSource.SKU
            : settings.defaultLeadTimeDays() != null ? LeadTimeSource.DEFAULT : LeadTimeSource.NONE;

        Long reorderPoint = null;
        Long recommended = null;
        Status status;
        if (leadTime == null) {
            status = sold == 0 ? Status.NO_RECENT_SALES : Status.LEAD_TIME_MISSING;
        } else {
            long position = available + (source.incomingQuantity() == null ? 0 : source.incomingQuantity());
            reorderPoint = Math.ceilDiv(sold * (leadTime + settings.safetyDays()), effectiveDays);
            long target = Math.ceilDiv(sold * (leadTime + settings.safetyDays() + settings.coverDays()), effectiveDays);
            recommended = Math.max(0, target - position);
            status = sold == 0 ? Status.NO_RECENT_SALES : position <= reorderPoint ? Status.REORDER_NOW : Status.SUFFICIENT;
        }
        Long daysOfCover = sold == 0 ? null : available * effectiveDays / sold;

        Set<Uncertainty> uncertainties = EnumSet.noneOf(Uncertainty.class);
        if (leadTimeSource == LeadTimeSource.DEFAULT) {
            uncertainties.add(Uncertainty.LEAD_TIME_DEFAULTED);
        }
        if (source.incomingQuantity() == null) {
            uncertainties.add(Uncertainty.INCOMING_UNKNOWN);
        } else if (source.restockedAfterIncoming()) {
            uncertainties.add(Uncertainty.INCOMING_POSSIBLY_STALE);
        }
        if (effectiveDays < window) {
            uncertainties.add(Uncertainty.SHORT_HISTORY);
        }
        if (sold > 0 && sold < settings.lowSampleQuantity()) {
            uncertainties.add(Uncertainty.LOW_SAMPLE);
        }
        if (sold > 0 && available == 0) {
            uncertainties.add(Uncertainty.STOCKOUT_NOW);
        }
        return new Suggestion(source.skuId(), available, sold, effectiveDays, daysOfCover, leadTime, leadTimeSource, source.incomingQuantity(),
            reorderPoint, recommended, Math.max(0, source.recentSoldQuantity()), Math.max(0, source.previousSoldQuantity()), status, uncertainties);
    }
}
