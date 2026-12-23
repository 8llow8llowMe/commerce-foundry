package com.commercefoundry.domainlayer.campaign.application.command;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import java.time.Duration;
import java.time.Instant;

/** 서비스 내부 조회 조건. 다음 페이지에서도 같은 범위와 상태를 사용한다. */
public record MarketingDeliveryHistoryQuery(
    Instant createdFromInclusive, Instant createdToExclusive, MarketingDeliveryStatus status, Cursor after, int size
) {

    private static final Duration MAX_RANGE = Duration.ofDays(31);
    private static final int MAX_SIZE = 100;

    public MarketingDeliveryHistoryQuery {
        if (!acceptsPeriod(createdFromInclusive, createdToExclusive)) {
            throw new IllegalArgumentException("발송 예약 생성 시각 범위는 마이크로초 정밀도로 최대 31일까지 지정해야 합니다.");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw new IllegalArgumentException("발송 예약 페이지 크기는 1~100이어야 합니다.");
        }
        if (after != null && (after.createdAt().isBefore(createdFromInclusive) || !after.createdAt().isBefore(createdToExclusive))) {
            throw new IllegalArgumentException("발송 예약 커서가 조회 기간 밖입니다.");
        }
    }

    /** 조회할 수 있는 기간인가 — 마이크로초 정밀도의 {@code [from, to)} 이고 최대 31일이다. */
    public static boolean acceptsPeriod(Instant createdFromInclusive, Instant createdToExclusive) {
        return hasDatabasePrecision(createdFromInclusive) && hasDatabasePrecision(createdToExclusive)
            && createdFromInclusive.isBefore(createdToExclusive)
            && Duration.between(createdFromInclusive, createdToExclusive).compareTo(MAX_RANGE) <= 0;
    }

    private static boolean hasDatabasePrecision(Instant instant) {
        return instant != null && instant.getNano() % 1_000 == 0;
    }

    /** 생성 시각이 같을 때 예약 식별자로 다음 행을 찾는다. */
    public record Cursor(Instant createdAt, long deliveryId) {
        public Cursor {
            if (!hasDatabasePrecision(createdAt)) {
                throw new IllegalArgumentException("발송 예약 커서는 마이크로초 정밀도여야 합니다.");
            }
            if (deliveryId <= 0) {
                throw new IllegalArgumentException("커서의 발송 예약 아이디는 양수여야 합니다.");
            }
        }
    }
}
