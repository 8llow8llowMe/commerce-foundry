package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.SentenceCode.ALERT;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.SentenceCode.COUNT;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.SentenceCode.NEXT;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.SentenceCode.RULE;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.SentenceCode.SEVERITY;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.SentenceCode.UNIT;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.SentenceCode.WINDOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.Sentence;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Fact;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenCounts;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot.ScanState;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.operationsassistant.support.AssistantFindingFixtures;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** 탐지 결과 설명의 문장. 기준 문장이 종류별 규칙과 설정에서 온 값인지 문장 전체로 고정한다. */
class AssistantFindingExplanationFactProcessorTest {

    private static final Instant COUNTED_AT = Instant.parse("2026-12-30T01:00:00Z");
    private static final AssistantFindingOpenCounts COUNTS = new AssistantFindingOpenCounts(0, 11, 1);
    private static final AssistantFindingOpenSnapshot FOUND = AssistantFindingFixtures.completed(COUNTS, COUNTED_AT);
    private static final AssistantFindingOpenSnapshot NOTHING = AssistantFindingFixtures.completed(new AssistantFindingOpenCounts(0, 0, 0), COUNTED_AT);
    private static final String OPERATORS = "새로 찾은 건은 이 목록을 볼 수 있는 운영자에게 알림을 보냅니다.";

    private final AssistantFindingExplanationFactProcessor facts =
        new AssistantFindingExplanationFactProcessor(AssistantFindingFixtures.enabled(EnumSet.allOf(AssistantFindingType.class)));

    static Stream<Arguments> wordings() {
        return Stream.of(
            Arguments.of(AssistantFindingType.OVERDUE_FULFILLMENT, "출고 지연 주문",
                "결제 후 48시간이 지나도록 출고되지 않은 상품 준비중 주문을 찾는 규칙입니다.",
                "기준 시간을 넘긴 지 31일이 안 된 주문만 찾습니다. 더 오래된 주문은 목록에서 빠지므로 따로 확인해야 합니다.",
                "한 건은 주문 하나입니다. 결제 완료 · 제작 중 주문과 취소를 처리하고 있는 주문은 포함하지 않습니다.", OPERATORS,
                "탐지 결과 목록에서 주문을 하나씩 열어 출고가 늦어진 이유를 확인해 주세요."),
            Arguments.of(AssistantFindingType.UNRESOLVED_RETURN, "미처리 반품",
                "접수 후 48시간 또는 승인 후 24시간이 지나도록 끝나지 않았거나, 환불 · 재고 복원에 실패한 반품을 찾는 규칙입니다.",
                "최근 31일 안에 접수한 반품만 찾습니다. 더 오래된 반품은 목록에서 빠지므로 따로 확인해야 합니다.",
                "한 건은 반품 접수 하나입니다. 같은 주문이라도 접수가 다르면 따로 셉니다.", OPERATORS,
                "탐지 결과 목록에서 반품을 하나씩 열어 남은 처리를 확인해 주세요."),
            Arguments.of(AssistantFindingType.PAYMENT_UNKNOWN_STUCK, "결제 결과 미확정",
                "승인 요청 후 1시간이 지나도록 결과가 확정되지 않았거나, 사람이 직접 확인해야 하는 결제를 찾는 규칙입니다.",
                "최근 90일 안에 승인을 요청한 결제만 찾습니다. 더 오래된 결제는 목록에서 빠지므로 따로 확인해야 합니다.",
                "한 건은 결제 하나입니다.", "이 탐지는 따로 알림을 보내지 않습니다. 목록에서 직접 확인해 주세요.",
                "결제 목록에서 결과가 확정되지 않은 결제를 확인해 주세요."),
            Arguments.of(AssistantFindingType.REPEATED_CANCELLATION, "반복 취소 회원",
                "최근 30일 동안 결제 후 취소를 접수한 주문이 3건 이상인 회원을 찾는 규칙입니다.",
                "최근 30일 안에 접수한 취소만 세고, 거절된 접수도 포함합니다. 주문 수가 기준보다 적어지면 다음 확인 때 목록에서 빠집니다.",
                "한 건은 회원 한 명입니다. 취소한 주문 수가 아닙니다.", OPERATORS,
                "취소 클레임 목록에서 접수 내용을 확인해 주세요."),
            Arguments.of(AssistantFindingType.HIGH_VALUE_ORDER, "고액 주문",
                "결제 금액이 1,000,000원 이상이거나 1,000.00달러 이상이고 아직 출고되지 않은 주문을 찾는 규칙입니다.",
                "최근 31일 안에 들어온 주문만 찾습니다. 더 오래된 주문은 목록에서 빠지므로 따로 확인해야 합니다.",
                "한 건은 주문 하나입니다. 결제 금액에는 배송비가 들어 있고, 취소를 요청한 주문은 포함하지 않습니다.", OPERATORS,
                "출고하기 전에 탐지 결과 목록에서 주문을 하나씩 열어 확인해 주세요."),
            Arguments.of(AssistantFindingType.SHARED_SHIPPING_ADDRESS, "같은 배송지 여러 계정",
                "최근 30일 동안 서로 다른 회원 3명 이상이 함께 쓴 배송지를 찾는 규칙입니다.",
                "최근 30일 안에 들어온 주문 가운데 결제된 주문만 세고, 취소가 끝난 주문은 뺍니다. 회원 수가 기준보다 적어지면 다음 확인 때 목록에서 빠집니다.",
                "한 건은 배송지 하나입니다. 주문 수나 회원 수가 아니며, 가족이나 회사 주소일 수 있습니다.", OPERATORS,
                "탐지 결과 목록에서 배송지마다 대표 주문을 열어 확인해 주세요."),
            Arguments.of(AssistantFindingType.PAYMENT_FAILURE_SPIKE, "결제 실패 급증",
                "최근 1시간 동안 결제에 실패한 주문이 10건 이상이고 실패율이 50% 이상인 통화를 찾는 규칙입니다.",
                "최근 1시간 안에 승인을 요청한 결제만 셉니다. 실패한 주문 수나 실패율이 기준의 절반보다 낮아지면 다음 확인 때 목록에서 빠집니다.",
                "한 건은 원화나 달러 같은 통화 하나입니다. 실패한 결제 수가 아니며, 고객 사정으로 거절된 결제도 실패로 셉니다.",
                "새로 찾은 건은 대표 관리자에게만 알림을 보냅니다.",
                "결제 목록에서 실패한 결제를 확인해 주세요."));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("wordings")
    @DisplayName("종류마다 건수 · 기준 문장과, 모델이 고를 수 있는 다섯 문장을 만든다")
    void writesEverySentenceOfTheType(AssistantFindingType type, String name, String rule, String window, String unit, String alert, String next) {
        var candidates = facts.candidates(type, COUNTS);

        assertThat(candidates).containsExactly(new Sentence(SEVERITY, "심각도는 긴급 1건, 주의 11건입니다."), new Sentence(WINDOW, window),
            new Sentence(UNIT, unit), new Sentence(ALERT, alert), new Sentence(NEXT, next));
        assertThat(facts.withSelection(type, COUNTED_AT, FOUND, candidates, List.of("NEXT")).sentences()).containsExactly(
            new Sentence(COUNT, "확인이 필요한 ‘" + name + "’ 탐지 결과는 12건입니다."), new Sentence(RULE, rule), new Sentence(NEXT, next));
    }

    @Test
    @DisplayName("위 문장 표가 모든 종류를 담는다")
    void coversEveryType() {
        assertThat(wordings().map(row -> row.get()[0])).containsExactlyInAnyOrder((Object[]) AssistantFindingType.values());
    }

    /** 기준값이 아주 크거나 분 단위여도 개인정보 마스킹이 문장을 바꾸지 않아 후보가 빠지지 않는다. */
    @ParameterizedTest
    @EnumSource(AssistantFindingType.class)
    @DisplayName("설정을 바꾸면 문장의 값이 따라가고, 어떤 값에서도 후보가 마스킹에 걸려 빠지지 않는다")
    void followsTheSettings(AssistantFindingType type) {
        var changed = new AssistantFindingExplanationFactProcessor(new AssistantFindingProperties(null,
            new AssistantFindingProperties.OverdueFulfillment(true, Duration.ofMinutes(2_190), Duration.ofHours(36), null, null, null),
            new AssistantFindingProperties.UnresolvedReturn(true, Duration.ofMinutes(90), Duration.ofHours(30), Duration.ofMinutes(43_201), null, null, null),
            new AssistantFindingProperties.PaymentUnknownStuck(true, Duration.ofMinutes(45), Duration.ofDays(366)),
            new AssistantFindingProperties.RepeatedCancellation(true, Duration.ofHours(36), 100, null),
            new AssistantFindingProperties.HighValueOrder(true, Duration.ofDays(7), 82_101_234_567_890L, 1_050L, null),
            new AssistantFindingProperties.SharedShippingAddress(true, Duration.ofDays(1), 100, null),
            new AssistantFindingProperties.PaymentFailureSpike(true, Duration.ofMinutes(15), 10_000, 5, null)));
        String rule = switch (type) {
            case OVERDUE_FULFILLMENT -> "결제 후 2190분이 지나도록 출고되지 않은 상품 준비중 주문을 찾는 규칙입니다.";
            case UNRESOLVED_RETURN -> "접수 후 90분 또는 승인 후 30시간이 지나도록 끝나지 않았거나, 환불 · 재고 복원에 실패한 반품을 찾는 규칙입니다.";
            case PAYMENT_UNKNOWN_STUCK -> "승인 요청 후 45분이 지나도록 결과가 확정되지 않았거나, 사람이 직접 확인해야 하는 결제를 찾는 규칙입니다.";
            case REPEATED_CANCELLATION -> "최근 36시간 동안 결제 후 취소를 접수한 주문이 100건 이상인 회원을 찾는 규칙입니다.";
            case HIGH_VALUE_ORDER -> "결제 금액이 82,101,234,567,890원 이상이거나 10.50달러 이상이고 아직 출고되지 않은 주문을 찾는 규칙입니다.";
            case SHARED_SHIPPING_ADDRESS -> "최근 1일 동안 서로 다른 회원 100명 이상이 함께 쓴 배송지를 찾는 규칙입니다.";
            case PAYMENT_FAILURE_SPIKE -> "최근 15분 동안 결제에 실패한 주문이 10,000건 이상이고 실패율이 5% 이상인 통화를 찾는 규칙입니다.";
        };
        String window = switch (type) {
            case OVERDUE_FULFILLMENT, REPEATED_CANCELLATION -> "36시간";
            case UNRESOLVED_RETURN -> "43201분";
            case PAYMENT_UNKNOWN_STUCK -> "366일";
            case HIGH_VALUE_ORDER -> "7일";
            case SHARED_SHIPPING_ADDRESS -> "1일";
            case PAYMENT_FAILURE_SPIKE -> "15분";
        };

        var candidates = changed.candidates(type, new AssistantFindingOpenCounts(82_101_234_567L, 15_991_234L, 8_210_123_456L));

        assertThat(candidates).extracting(Sentence::code).containsExactly(SEVERITY, WINDOW, UNIT, ALERT, NEXT);
        assertThat(candidates.getFirst().text()).isEqualTo("심각도는 긴급 8,210,123,456건, 주의 15,991,234건, 안내 82,101,234,567건입니다.");
        assertThat(candidates.get(1).text()).contains(window);
        assertThat(changed.withoutSelection(type, COUNTED_AT, NOTHING).sentences().get(1).text()).isEqualTo(rule);
    }

    /** 이 네 값만 초 단위를 받는다. 분으로 나누어떨어지지 않는 값을 버리고 적으면 실제보다 짧은 기준으로 읽힌다. */
    @Test
    @DisplayName("분으로 나누어떨어지지 않는 설정값은 초로 적고 조사도 맞춘다")
    void writesUnevenDurationsInSeconds() {
        var changed = new AssistantFindingExplanationFactProcessor(new AssistantFindingProperties(null,
            new AssistantFindingProperties.OverdueFulfillment(true, Duration.ofHours(48), Duration.ofSeconds(86_430), null, null, null),
            new AssistantFindingProperties.UnresolvedReturn(true, Duration.ofHours(1), Duration.ofHours(1), Duration.ofSeconds(7_201), null, null, null),
            new AssistantFindingProperties.PaymentUnknownStuck(true, Duration.ofSeconds(90), Duration.ofSeconds(3_601)), null, null, null, null));

        assertThat(changed.candidates(AssistantFindingType.OVERDUE_FULFILLMENT, COUNTS)).contains(new Sentence(WINDOW,
            "기준 시간을 넘긴 지 86,430초가 안 된 주문만 찾습니다. 더 오래된 주문은 목록에서 빠지므로 따로 확인해야 합니다."));
        assertThat(changed.candidates(AssistantFindingType.UNRESOLVED_RETURN, COUNTS)).contains(new Sentence(WINDOW,
            "최근 7,201초 안에 접수한 반품만 찾습니다. 더 오래된 반품은 목록에서 빠지므로 따로 확인해야 합니다."));
        assertThat(changed.candidates(AssistantFindingType.PAYMENT_UNKNOWN_STUCK, COUNTS)).contains(new Sentence(WINDOW,
            "최근 3,601초 안에 승인을 요청한 결제만 찾습니다. 더 오래된 결제는 목록에서 빠지므로 따로 확인해야 합니다."));
        assertThat(changed.withoutSelection(AssistantFindingType.PAYMENT_UNKNOWN_STUCK, COUNTED_AT, NOTHING).sentences()).contains(new Sentence(RULE,
            "승인 요청 후 90초가 지나도록 결과가 확정되지 않았거나, 사람이 직접 확인해야 하는 결제를 찾는 규칙입니다."));
    }

    @ParameterizedTest(name = "안내 {0} · 주의 {1} · 긴급 {2}")
    @CsvSource(delimiter = '|', value = {
        "0 | 1 | 0 | 심각도는 주의 1건입니다. | 1",
        "2 | 0 | 0 | 심각도는 안내 2건입니다. | 2",
        "2 | 0 | 1234 | 심각도는 긴급 1,234건, 안내 2건입니다. | 1,236"
    })
    @DisplayName("0건인 심각도는 빼고 급한 순서로 적으며, 건수는 천 단위로 끊는다")
    void listsOnlyTheSeveritiesThatHaveFindings(long info, long warning, long critical, String severity, String total) {
        var counts = new AssistantFindingOpenCounts(info, warning, critical);
        var candidates = facts.candidates(AssistantFindingType.HIGH_VALUE_ORDER, counts);

        assertThat(candidates.getFirst()).isEqualTo(new Sentence(SEVERITY, severity));
        assertThat(facts.withSelection(AssistantFindingType.HIGH_VALUE_ORDER, COUNTED_AT, AssistantFindingFixtures.completed(counts, COUNTED_AT), candidates,
            List.of("UNIT")).sentences().getFirst().text()).isEqualTo("확인이 필요한 ‘고액 주문’ 탐지 결과는 " + total + "건입니다.");
    }

    @Test
    @DisplayName("확인할 건이 없으면 건수 · 기준 문장만 남고, 모델이 고른 문장을 더할 수 없다")
    void explainsAnEmptyListWithTheRequiredSentencesOnly() {
        var explanation = facts.withoutSelection(AssistantFindingType.REPEATED_CANCELLATION, COUNTED_AT, NOTHING);

        assertThat(explanation.countedAt()).isEqualTo(COUNTED_AT);
        assertThat(explanation.sentences()).containsExactly(new Sentence(COUNT, "확인이 필요한 ‘반복 취소 회원’ 탐지 결과가 없습니다."),
            new Sentence(RULE, "최근 30일 동안 결제 후 취소를 접수한 주문이 3건 이상인 회원을 찾는 규칙입니다."));
        assertThatThrownBy(() -> facts.withSelection(AssistantFindingType.REPEATED_CANCELLATION, COUNTED_AT, NOTHING,
            facts.candidates(AssistantFindingType.REPEATED_CANCELLATION, COUNTS), List.of("UNIT"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> facts.withoutSelection(AssistantFindingType.REPEATED_CANCELLATION, COUNTED_AT, FOUND)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("탐지가 끝까지 간 적이 없으면 0건을 모른다고 하고, 저장된 건이 있으면 센다. 끝까지 가지 않은 두 상태에는 안내를 더 붙인다")
    void saysWhatTheLastScanCouldNotSee() {
        var type = AssistantFindingType.OVERDUE_FULFILLMENT;
        var neverScanned = AssistantFindingOpenSnapshot.of(NOTHING.counts(), null);
        var neverCompleted = AssistantFindingOpenSnapshot.of(COUNTS, null);
        var stoppedLater = new AssistantFindingOpenSnapshot(NOTHING.counts(), ScanState.INCOMPLETE, COUNTED_AT);

        assertThat(facts.withoutSelection(type, COUNTED_AT, neverScanned).sentences()).containsExactly(
            new Sentence(COUNT, "‘출고 지연 주문’ 탐지를 아직 끝까지 실행하지 못해 건수를 알 수 없습니다."),
            new Sentence(RULE, "결제 후 48시간이 지나도록 출고되지 않은 상품 준비중 주문을 찾는 규칙입니다."));
        assertThat(facts.withSelection(type, COUNTED_AT, neverCompleted, facts.candidates(type, COUNTS), List.of("UNIT")).sentences().getFirst())
            .isEqualTo(new Sentence(COUNT, "확인이 필요한 ‘출고 지연 주문’ 탐지 결과는 12건입니다."));
        assertThat(facts.withoutSelection(type, COUNTED_AT, stoppedLater).sentences().getFirst())
            .isEqualTo(new Sentence(COUNT, "확인이 필요한 ‘출고 지연 주문’ 탐지 결과가 없습니다."));

        String notAVerdict = "정해진 규칙에 걸린 목록이며, 문제가 있다고 판정한 것은 아닙니다.";
        String mayMiss = "마지막 탐지를 끝까지 실행하지 못해 빠진 건이 있을 수 있습니다.";
        String asOf = "건수는 마지막으로 탐지를 실행했을 때의 결과이고, 기준값은 이 설명을 만들 때의 설정입니다. 지금 목록과 다를 수 있습니다.";
        assertThat(facts.notices(FOUND)).containsExactly(notAVerdict, asOf);
        for (var incomplete : List.of(neverScanned, neverCompleted, stoppedLater)) {
            assertThat(facts.notices(incomplete)).containsExactly(notAVerdict, mayMiss, asOf);
        }
    }

    @Test
    @DisplayName("모델이 고른 문장은 고른 순서대로 필수 문장 뒤에 온다")
    void keepsTheSelectedOrderBehindTheRequiredSentences() {
        var candidates = facts.candidates(AssistantFindingType.UNRESOLVED_RETURN, COUNTS);

        assertThat(facts.facts(candidates)).extracting(Fact::id).containsExactly("SEVERITY", "WINDOW", "UNIT", "ALERT", "NEXT");
        assertThat(facts.facts(candidates)).extracting(Fact::value).isEqualTo(candidates.stream().map(Sentence::text).toList());
        assertThat(facts.withSelection(AssistantFindingType.UNRESOLVED_RETURN, COUNTED_AT, FOUND, candidates, List.of("NEXT", "SEVERITY", "WINDOW")).sentences())
            .extracting(Sentence::code).containsExactly(COUNT, RULE, NEXT, SEVERITY, WINDOW);
    }

    @Test
    @DisplayName("문장과 안내에 내부 이름이나 단정하는 말이 없다")
    void avoidsInternalNamesAndVerdicts() {
        var unknown = AssistantFindingOpenSnapshot.of(NOTHING.counts(), null);
        var texts = Arrays.stream(AssistantFindingType.values()).collect(Collectors.toMap(type -> type, type -> Stream.concat(
            Stream.of(NOTHING, unknown).flatMap(snapshot -> facts.withoutSelection(type, COUNTED_AT, snapshot).sentences().stream()),
            facts.candidates(type, COUNTS).stream()).map(Sentence::text).toList()));

        assertThat(texts).allSatisfy((type, sentences) -> assertThat(sentences).allSatisfy(AssistantFindingExplanationFactProcessorTest::assertPlain));
        assertThat(facts.notices(unknown)).hasSize(3).allSatisfy(AssistantFindingExplanationFactProcessorTest::assertPlain);
    }

    private static void assertPlain(String text) {
        assertThat(text).endsWith(".").doesNotContain("사기", "장애", "부정", "의심", "범죄", "null").doesNotContainPattern("[A-Za-z_]");
    }
}
