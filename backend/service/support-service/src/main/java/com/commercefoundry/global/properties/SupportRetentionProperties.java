package com.commercefoundry.global.properties;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionCutoffs;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.Objects;
import java.util.stream.IntStream;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.scheduling.support.CronExpression;

/**
 * 상담 메시지 본문 보존 정리({@code support.retention.*}, #470). 기본값은 {@code application.yml} 에 둔다. 비밀값이 아니다.
 * {@code support.retention.enabled} 가 켜질 때만 읽는다 — 꺼진 채 잘못 넣은 값이 기동을 막지 않는다. 켰는데 아래 조건을 어기면 기동하지 않는다.
 *
 * @param mode 비우면 {@link Mode#PREVIEW} — 켜기만 해서는 지우지 않는다
 * @param cron 실행 시각(Asia/Seoul)
 * @param batchSize 한 트랜잭션에서 살펴볼 대화 수(1~500)
 * @param maxConversationsPerRun 한 실행에서 지울 대화 수 상한. 묶음 사이에서만 확인해 한 묶음까지 넘을 수 있다. 미리보기에는 적용하지 않는다
 * @param maxRunTime 한 실행의 시간 상한. 묶음 사이에서만 확인한다
 */
@ConfigurationProperties(prefix = "support.retention")
public record SupportRetentionProperties(Mode mode, String cron, RetentionPeriod period, int batchSize, int maxConversationsPerRun, Duration maxRunTime) {

    private static final String PREFIX = "support.retention.";
    private static final int MAX_BATCH_SIZE = 500;
    /** 마지막 묶음의 트랜잭션 상한(30초)과 건수 집계가 끝나고도 남을 여유. */
    private static final Duration LOCK_MARGIN = Duration.ofMinutes(5);

    public SupportRetentionProperties {
        mode = mode == null ? Mode.PREVIEW : mode;
        require(cron != null && CronExpression.isValidExpression(cron), "cron", "는 스프링 cron 식이어야 합니다: ", cron);
        Objects.requireNonNull(period, PREFIX + "period 설정이 없습니다.");
        require(batchSize >= 1 && batchSize <= MAX_BATCH_SIZE, "batch-size", " 는 1~" + MAX_BATCH_SIZE + " 이어야 합니다: ", batchSize);
        require(maxConversationsPerRun >= 1, "max-conversations-per-run", " 은 1 이상이어야 합니다: ", maxConversationsPerRun);
        require(maxRunTime != null && maxRunTime.isPositive(), "max-run-time", " 은 0 보다 커야 합니다: ", maxRunTime);
    }

    public enum Mode {
        /** 지울 건수만 센다. */
        PREVIEW,
        /** 본문을 고정 문구로 덮는다. 되돌릴 수 없다. */
        ERASE
    }

    /**
     * @param dispute 교환 · 환불 · 파손 · 오배송 · 결제 문의와 이관 · 불확실한 대화. 전자상거래법 시행령 6조의 3년보다 짧을 수 없다
     * @param member 회원의 단순 문의. 30일 이상이고 {@code dispute} 이하
     * @param guest 비회원의 단순 문의. 30일 이상이고 {@code dispute} 이하
     */
    public record RetentionPeriod(Period dispute, Period member, Period guest) {
        private static final Period DISPUTE_MINIMUM = Period.ofYears(3);
        private static final Period INQUIRY_MINIMUM = Period.ofDays(30);

        public RetentionPeriod {
            require(dispute != null && atLeast(dispute, DISPUTE_MINIMUM), "period.dispute", " 는 3년 이상이어야 합니다: ", dispute);
            requireInquiry(member, dispute, "period.member");
            requireInquiry(guest, dispute, "period.guest");
        }

        private static void requireInquiry(Period period, Period dispute, String key) {
            require(period != null && atLeast(period, INQUIRY_MINIMUM) && atLeast(dispute, period), key,
                " 는 30일 이상이고 period.dispute 이하여야 합니다: ", period);
        }

        /** 윤년 · 달 길이에 따라 판정이 흔들리지 않게 4년 주기의 모든 달 첫날에서 비교한다 — P1M 은 30일보다 짧은 달이 있어 30일 미만이다. */
        private static boolean atLeast(Period period, Period minimum) {
            LocalDate anchor = LocalDate.of(2024, 1, 1);
            return IntStream.range(0, 48).mapToObj(anchor::plusMonths).allMatch(start -> !start.plus(period).isBefore(start.plus(minimum)));
        }
    }

    public ConversationRetentionCutoffs cutoffsAt(Instant now) {
        return ConversationRetentionCutoffs.at(now, period.dispute(), period.member(), period.guest());
    }

    /** 인스턴스가 죽어도 락이 이 시간 뒤 풀린다. 살아 있는 실행보다 먼저 풀리지 않게 실행 상한보다 길다. */
    public Duration lockAtMostFor() {
        return maxRunTime.plus(LOCK_MARGIN);
    }

    private static void require(boolean valid, String key, String message, Object value) {
        if (!valid) {
            throw new IllegalArgumentException(PREFIX + key + message + value);
        }
    }
}
