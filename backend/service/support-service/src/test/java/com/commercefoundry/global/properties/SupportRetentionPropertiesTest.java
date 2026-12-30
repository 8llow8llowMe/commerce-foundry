package com.commercefoundry.global.properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.commercefoundry.global.properties.SupportRetentionProperties.Mode;
import com.commercefoundry.global.properties.SupportRetentionProperties.RetentionPeriod;
import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 상담 본문 보존 정리 설정(#470) — 법정 기간보다 짧은 값 · 끝나지 않는 값으로 기동하지 않는다. */
class SupportRetentionPropertiesTest {

    private static final RetentionPeriod PERIOD = new RetentionPeriod(Period.ofYears(3), Period.ofYears(1), Period.ofDays(30));

    @ParameterizedTest
    @CsvSource({"P3Y, P1Y, P30D", "P36M, P30D, P30D", "P1096D, P12M, P2M", "P5Y, P5Y, P5Y"})
    @DisplayName("3년 이상 · 30일 이상 · 분쟁 기간 이하인 기간은 받는다")
    void acceptsPeriodsWithinTheBounds(Period dispute, Period member, Period guest) {
        assertThatCode(() -> new RetentionPeriod(dispute, member, guest)).doesNotThrowAnyException();
    }

    /** 1095일은 윤일이 낀 3년보다 하루 짧고, P1M 은 2월이면 28일이다. */
    @ParameterizedTest
    @CsvSource({
        "P2Y, P1Y, P30D, dispute", "P35M, P1Y, P30D, dispute", "P1095D, P1Y, P30D, dispute", "P-3Y, P1Y, P30D, dispute", ", P1Y, P30D, dispute",
        "P3Y, P29D, P30D, member", "P3Y, P1M, P30D, member", "P3Y, P3Y1D, P30D, member", "P3Y, P0D, P30D, member", "P3Y, , P30D, member",
        "P3Y, P1Y, P29D, guest", "P3Y, P1Y, P1M, guest", "P3Y, P1Y, P4Y, guest", "P3Y, P1Y, , guest"
    })
    @DisplayName("기간이 하한보다 짧거나 단순 문의가 분쟁 기간보다 길면 거절한다")
    void rejectsPeriodsOutsideTheBounds(Period dispute, Period member, Period guest, String key) {
        assertThatIllegalArgumentException().isThrownBy(() -> new RetentionPeriod(dispute, member, guest))
            .withMessageContaining("support.retention.period." + key);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 501})
    void rejectsABatchSizeOutsideOneToFiveHundred(int batchSize) {
        assertThatIllegalArgumentException().isThrownBy(() -> properties("0 20 4 * * *", batchSize, 2_000, Duration.ofMinutes(10)))
            .withMessageContaining("support.retention.batch-size");
    }

    @Test
    void acceptsTheBatchSizeBounds() {
        assertThatCode(() -> properties("0 20 4 * * *", 1, 1, Duration.ofMillis(1))).doesNotThrowAnyException();
        assertThatCode(() -> properties("0 20 4 * * *", 500, 1, Duration.ofMillis(1))).doesNotThrowAnyException();
    }

    @Test
    void rejectsNonPositiveLimitsAndMissingSettings() {
        assertThatIllegalArgumentException().isThrownBy(() -> properties("0 20 4 * * *", 100, 0, Duration.ofMinutes(10)))
            .withMessageContaining("support.retention.max-conversations-per-run");
        assertThatIllegalArgumentException().isThrownBy(() -> properties("0 20 4 * * *", 100, 2_000, Duration.ZERO))
            .withMessageContaining("support.retention.max-run-time");
        assertThatIllegalArgumentException().isThrownBy(() -> properties("0 20 4 * * *", 100, 2_000, null))
            .withMessageContaining("support.retention.max-run-time");
        assertThatNullPointerException().isThrownBy(() -> new SupportRetentionProperties(Mode.ERASE, "0 20 4 * * *", null, 100, 2_000, Duration.ofMinutes(10)))
            .withMessageContaining("support.retention.period");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "-", "every day"})
    void rejectsAnUnreadableSchedule(String cron) {
        assertThatIllegalArgumentException().isThrownBy(() -> properties(cron, 100, 2_000, Duration.ofMinutes(10)))
            .withMessageContaining("support.retention.cron");
    }

    @Test
    @DisplayName("모드가 비면 미리보기이고, 락은 실행 상한보다 5분 길고, 경계는 기간마다 따로 나온다")
    void derivedValues() {
        var properties = new SupportRetentionProperties(null, "0 20 4 * * *", PERIOD, 100, 2_000, Duration.ofMinutes(10));

        assertThat(properties.mode()).isEqualTo(Mode.PREVIEW);
        assertThat(properties.lockAtMostFor()).isEqualTo(Duration.ofMinutes(15));
        var cutoffs = properties.cutoffsAt(Instant.parse("2030-06-15T00:00:00Z"));
        assertThat(cutoffs.disputeRecord()).isEqualTo("2027-06-15T00:00:00Z");
        assertThat(cutoffs.memberInquiry()).isEqualTo("2029-06-15T00:00:00Z");
        assertThat(cutoffs.guestInquiry()).isEqualTo("2030-05-16T00:00:00Z");
    }

    private static SupportRetentionProperties properties(String cron, int batchSize, int maxConversations, Duration maxRunTime) {
        return new SupportRetentionProperties(Mode.ERASE, cron, PERIOD, batchSize, maxConversations, maxRunTime);
    }
}
