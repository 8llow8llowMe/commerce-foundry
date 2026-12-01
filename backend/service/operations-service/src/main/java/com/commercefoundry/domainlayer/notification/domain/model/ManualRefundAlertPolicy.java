package com.commercefoundry.domainlayer.notification.domain.model;

import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation.Category;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/** 수동 환불 대사 집계에서 분류별 사고와 신호를 결정한다. */
public final class ManualRefundAlertPolicy {

    private ManualRefundAlertPolicy() {
    }

    public enum Signal { OPENED, REPEATED, RESOLVED }

    public record Settings(Duration maxObservationAge, Duration suppression, Duration continuityGap) {
        public Settings {
            requirePositive(maxObservationAge);
            requirePositive(suppression);
            requirePositive(continuityGap);
        }

        public static Settings defaults() {
            return new Settings(Duration.ofSeconds(30), Duration.ofHours(1), Duration.ofMinutes(5));
        }

        private static void requirePositive(Duration value) {
            if (value == null || value.isZero() || value.isNegative()) {
                throw new IllegalArgumentException("Invalid manual refund alert duration");
            }
        }
    }

    /** 마지막 알림 시각이 있는 분류가 열린 사고다. */
    public record State(Instant lastObservedAt, long lastGeneration, Instant lastAcceptedLocalAt,
                        Map<Category, Instant> lastAlertAt) {
        public State {
            Objects.requireNonNull(lastObservedAt);
            Objects.requireNonNull(lastAcceptedLocalAt);
            lastAlertAt = Map.copyOf(lastAlertAt);
            if (lastGeneration <= 0 || lastObservedAt.getNano() % 1000 != 0 || lastObservedAt.isAfter(lastAcceptedLocalAt)
                || lastAlertAt.values().stream().anyMatch(at -> at.isAfter(lastAcceptedLocalAt))) {
                throw new IllegalArgumentException("Invalid manual refund alert state");
            }
        }
    }

    /** elapsedNanos는 HTTP 시작부터 사고를 판정하는 시점까지 같은 단조 시계로 잰 값이다. */
    public record Timing(Instant beforeHttp, Instant afterHttp, Instant decisionNow, long elapsedNanos) {
        public Timing {
            Objects.requireNonNull(beforeHttp);
            Objects.requireNonNull(afterHttp);
            Objects.requireNonNull(decisionNow);
        }
    }

    public record Decision(State state, Map<Category, Signal> signals) {
        public Decision {
            signals = Map.copyOf(signals);
        }
    }

    /** 재시작 뒤 첫 유효 표본을 기준선으로 쓸 경우 forceBaseline을 주며, 커밋 이후에만 다음 판정을 허용한다. */
    public static Decision evaluate(State previous, ManualRefundAlertObservation sample, Timing timing, boolean forceBaseline, Settings settings) {
        Objects.requireNonNull(settings);
        if (sample == null || timing == null || invalid(previous, sample, timing, settings.maxObservationAge())) {
            return new Decision(previous, Map.of());
        }
        Instant now = timing.decisionNow();
        if (previous == null || forceBaseline || Duration.between(previous.lastAcceptedLocalAt(), now).compareTo(settings.continuityGap()) > 0) {
            return new Decision(new State(sample.observedAt(), sample.scanGeneration(), now, previous == null ? Map.of() : previous.lastAlertAt()),
                Map.of());
        }

        var active = new EnumMap<Category, Instant>(Category.class);
        active.putAll(previous.lastAlertAt());
        var signals = new EnumMap<Category, Signal>(Category.class);
        for (Category category : Category.values()) {
            Instant lastAlert = active.get(category);
            if (sample.bucket(category).count() == 0) {
                if (lastAlert != null) {
                    active.remove(category);
                    signals.put(category, Signal.RESOLVED);
                }
            } else if (lastAlert == null) {
                active.put(category, now);
                signals.put(category, Signal.OPENED);
            } else if (Duration.between(lastAlert, now).compareTo(settings.suppression()) >= 0) {
                active.put(category, now);
                signals.put(category, Signal.REPEATED);
            }
        }
        return new Decision(new State(sample.observedAt(), sample.scanGeneration(), now, active), signals);
    }

    private static boolean invalid(State previous, ManualRefundAlertObservation sample, Timing timing, Duration maxAge) {
        Instant now = timing.decisionNow();
        return timing.afterHttp().isBefore(timing.beforeHttp()) || now.isBefore(timing.afterHttp())
            || timing.elapsedNanos() < 0 || Duration.ofNanos(timing.elapsedNanos()).compareTo(maxAge) > 0
            || sample.observedAt().isAfter(now) || Duration.between(sample.observedAt(), now).compareTo(maxAge) > 0
            || previous != null && (!sample.observedAt().isAfter(previous.lastObservedAt()) || sample.scanGeneration() <= previous.lastGeneration()
                || timing.beforeHttp().isBefore(previous.lastAcceptedLocalAt()));
    }
}
