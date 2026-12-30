package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.ai.masking.PiiMasker;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.Explanation;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.Sentence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.SentenceCode;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Fact;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenCounts;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 탐지 결과 설명의 문장 (#224). 건수와 탐지 설정에서 고정 문구를 만들고, 모델이 고른 문장만 골라 설명을 조립한다. 외부 호출 · 저장소 · 시각을 쓰지 않는다.
 *
 * <p>기준 문장의 뜻은 종류별 {@code *FindingProcessor} 의 판정과 그 원천(order · payment-service)의 조회 조건을 합친 것과 같아야 한다 —
 * 규칙이나 설정의 뜻을 바꾸면 여기 문장도 함께 고친다.
 * 문장에는 건수와 설정값만 둔다. 원천 아이디 · 주문번호 · 회원 · 주소 · 개별 주문의 금액은 이 클래스에 들어오지 않는다. 사고나 부정 거래로 단정하지 않는다.
 * 한국어 조사가 값에 따라 틀리지 않게, 값 뒤에는 늘 같은 단위가 온다(건 · 명 · 원 · 달러). 단위가 바뀌는 시간에는 {@link #subject} 로 조사를 붙인다.
 */
@Component
@RequiredArgsConstructor
public class AssistantFindingExplanationFactProcessor {

    static final String NOTICE_NOT_A_VERDICT = "정해진 규칙에 걸린 목록이며, 문제가 있다고 판정한 것은 아닙니다.";
    static final String NOTICE_AS_OF = "건수는 마지막으로 탐지를 실행했을 때의 결과이고, 기준값은 이 설명을 만들 때의 설정입니다. 지금 목록과 다를 수 있습니다.";
    static final String NOTICE_MAY_MISS = "마지막 탐지를 끝까지 실행하지 못해 빠진 건이 있을 수 있습니다.";
    private static final PiiMasker MASKER = new PiiMasker(Map.of());

    private final AssistantFindingProperties properties;

    /** 종류마다 정하는 문장. */
    private record Wording(String rule, String window, String unit, String next) {
    }

    /** 저장된 결과가 없을 때의 설명 — 언제나 보여 주는 두 문장뿐이라 모델이 필요 없다. */
    public Explanation withoutSelection(AssistantFindingType type, Instant countedAt, AssistantFindingOpenSnapshot snapshot) {
        return new Explanation(type, countedAt, snapshot, required(type, snapshot));
    }

    /** 모델이 고를 수 있는 문장. 전송 전 개인정보 마스킹이 바꾸는 문장은 모델이 다른 내용을 보고 고르게 되므로 뺀다. */
    public List<Sentence> candidates(AssistantFindingType type, AssistantFindingOpenCounts counts) {
        var wording = wording(type);
        return Stream.of(new Sentence(SentenceCode.SEVERITY, severityText(counts)), new Sentence(SentenceCode.WINDOW, wording.window()),
                new Sentence(SentenceCode.UNIT, wording.unit()), new Sentence(SentenceCode.ALERT, alertText(type)), new Sentence(SentenceCode.NEXT, wording.next()))
            .filter(sentence -> sentence.text().equals(MASKER.mask(sentence.text(), List.of()))).toList();
    }

    public List<Fact> facts(List<Sentence> candidates) {
        return candidates.stream().map(sentence -> new Fact(sentence.code().name(), sentence.text())).toList();
    }

    /** @param selectedIds {@link #facts} 의 아이디 가운데 모델이 고른 것 — 고른 순서를 지킨다 */
    public Explanation withSelection(AssistantFindingType type, Instant countedAt, AssistantFindingOpenSnapshot snapshot, List<Sentence> candidates,
                                     List<String> selectedIds) {
        var byId = candidates.stream().collect(Collectors.toMap(sentence -> sentence.code().name(), sentence -> sentence));
        var sentences = new ArrayList<>(required(type, snapshot));
        selectedIds.forEach(id -> sentences.add(byId.get(id)));
        return new Explanation(type, countedAt, snapshot, sentences);
    }

    /** 저장하지 않고 조회할 때 붙이는 고정 안내. */
    public List<String> notices(AssistantFindingOpenSnapshot snapshot) {
        return snapshot.mayMissFindings() ? List.of(NOTICE_NOT_A_VERDICT, NOTICE_MAY_MISS, NOTICE_AS_OF) : List.of(NOTICE_NOT_A_VERDICT, NOTICE_AS_OF);
    }

    private List<Sentence> required(AssistantFindingType type, AssistantFindingOpenSnapshot snapshot) {
        return List.of(new Sentence(SentenceCode.COUNT, countText(type.getDisplayName(), snapshot)), new Sentence(SentenceCode.RULE, wording(type).rule()));
    }

    /** 끝까지 찾아본 적이 없으면 0건을 "없다" 고 말하지 않는다. */
    private static String countText(String name, AssistantFindingOpenSnapshot snapshot) {
        if (snapshot.countUnknown()) {
            return "‘%s’ 탐지를 아직 끝까지 실행하지 못해 건수를 알 수 없습니다.".formatted(name);
        }
        long total = snapshot.counts().total();
        return total == 0 ? "확인이 필요한 ‘%s’ 탐지 결과가 없습니다.".formatted(name) : "확인이 필요한 ‘%s’ 탐지 결과는 %s건입니다.".formatted(name, number(total));
    }

    private Wording wording(AssistantFindingType type) {
        return switch (type) {
            case OVERDUE_FULFILLMENT -> {
                var settings = properties.overdueFulfillment();
                // 상태 이름은 order-service 주문 상태의 표시 이름이다
                yield new Wording("결제 후 %s 지나도록 출고되지 않은 상품 준비중 주문을 찾는 규칙입니다.".formatted(subject(threshold(settings.threshold()))),
                    "기준 시간을 넘긴 지 %s 안 된 주문만 찾습니다. 더 오래된 주문은 목록에서 빠지므로 따로 확인해야 합니다.".formatted(subject(window(settings.lookback()))),
                    "한 건은 주문 하나입니다. 결제 완료 · 제작 중 주문과 취소를 처리하고 있는 주문은 포함하지 않습니다.",
                    "탐지 결과 목록에서 주문을 하나씩 열어 출고가 늦어진 이유를 확인해 주세요.");
            }
            case UNRESOLVED_RETURN -> {
                var settings = properties.unresolvedReturn();
                yield new Wording("접수 후 %s 또는 승인 후 %s 지나도록 끝나지 않았거나, 환불 · 재고 복원에 실패한 반품을 찾는 규칙입니다."
                        .formatted(threshold(settings.requestedThreshold()), subject(threshold(settings.pendingThreshold()))),
                    "최근 %s 안에 접수한 반품만 찾습니다. 더 오래된 반품은 목록에서 빠지므로 따로 확인해야 합니다.".formatted(window(settings.lookback())),
                    "한 건은 반품 접수 하나입니다. 같은 주문이라도 접수가 다르면 따로 셉니다.",
                    "탐지 결과 목록에서 반품을 하나씩 열어 남은 처리를 확인해 주세요.");
            }
            case PAYMENT_UNKNOWN_STUCK -> {
                var settings = properties.paymentUnknownStuck();
                yield new Wording("승인 요청 후 %s 지나도록 결과가 확정되지 않았거나, 사람이 직접 확인해야 하는 결제를 찾는 규칙입니다."
                        .formatted(subject(threshold(settings.threshold()))),
                    "최근 %s 안에 승인을 요청한 결제만 찾습니다. 더 오래된 결제는 목록에서 빠지므로 따로 확인해야 합니다.".formatted(window(settings.lookback())),
                    "한 건은 결제 하나입니다.",
                    "결제 목록에서 결과가 확정되지 않은 결제를 확인해 주세요.");
            }
            case REPEATED_CANCELLATION -> {
                var settings = properties.repeatedCancellation();
                yield new Wording("최근 %s 동안 결제 후 취소를 접수한 주문이 %s건 이상인 회원을 찾는 규칙입니다.".formatted(window(settings.window()), number(settings.minOrders())),
                    "최근 %s 안에 접수한 취소만 세고, 거절된 접수도 포함합니다. 주문 수가 기준보다 적어지면 다음 확인 때 목록에서 빠집니다.".formatted(window(settings.window())),
                    "한 건은 회원 한 명입니다. 취소한 주문 수가 아닙니다.",
                    "취소 클레임 목록에서 접수 내용을 확인해 주세요.");
            }
            case HIGH_VALUE_ORDER -> {
                var settings = properties.highValueOrder();
                yield new Wording("결제 금액이 %s원 이상이거나 %s달러 이상이고 아직 출고되지 않은 주문을 찾는 규칙입니다."
                        .formatted(number(settings.minKrwAmount()), dollars(settings.minUsdAmount())),
                    "최근 %s 안에 들어온 주문만 찾습니다. 더 오래된 주문은 목록에서 빠지므로 따로 확인해야 합니다.".formatted(window(settings.lookback())),
                    "한 건은 주문 하나입니다. 결제 금액에는 배송비가 들어 있고, 취소를 요청한 주문은 포함하지 않습니다.",
                    "출고하기 전에 탐지 결과 목록에서 주문을 하나씩 열어 확인해 주세요.");
            }
            case SHARED_SHIPPING_ADDRESS -> {
                var settings = properties.sharedShippingAddress();
                yield new Wording("최근 %s 동안 서로 다른 회원 %s명 이상이 함께 쓴 배송지를 찾는 규칙입니다.".formatted(window(settings.window()), number(settings.minMembers())),
                    "최근 %s 안에 들어온 주문 가운데 결제된 주문만 세고, 취소가 끝난 주문은 뺍니다. 회원 수가 기준보다 적어지면 다음 확인 때 목록에서 빠집니다."
                        .formatted(window(settings.window())),
                    "한 건은 배송지 하나입니다. 주문 수나 회원 수가 아니며, 가족이나 회사 주소일 수 있습니다.",
                    "탐지 결과 목록에서 배송지마다 대표 주문을 열어 확인해 주세요.");
            }
            case PAYMENT_FAILURE_SPIKE -> {
                var settings = properties.paymentFailureSpike();
                yield new Wording("최근 %s 동안 결제에 실패한 주문이 %s건 이상이고 실패율이 %d%% 이상인 통화를 찾는 규칙입니다."
                        .formatted(window(settings.window()), number(settings.minFailedOrders()), settings.minFailureRatePercent()),
                    "최근 %s 안에 승인을 요청한 결제만 셉니다. 실패한 주문 수나 실패율이 기준의 절반보다 낮아지면 다음 확인 때 목록에서 빠집니다.".formatted(window(settings.window())),
                    "한 건은 원화나 달러 같은 통화 하나입니다. 실패한 결제 수가 아니며, 고객 사정으로 거절된 결제도 실패로 셉니다.",
                    "결제 목록에서 실패한 결제를 확인해 주세요.");
            }
        };
    }

    private static String alertText(AssistantFindingType type) {
        return switch (AssistantFindingTypePolicy.alertRecipients(type)) {
            case OPERATORS -> "새로 찾은 건은 이 목록을 볼 수 있는 운영자에게 알림을 보냅니다.";
            case ADMINS -> "새로 찾은 건은 대표 관리자에게만 알림을 보냅니다.";
            case NONE -> "이 탐지는 따로 알림을 보내지 않습니다. 목록에서 직접 확인해 주세요.";
        };
    }

    /** 급한 순서로 적고 0건인 심각도는 뺀다. */
    private static String severityText(AssistantFindingOpenCounts counts) {
        return AssistantFindingOpenCounts.MOST_URGENT_FIRST.stream().filter(severity -> counts.count(severity) > 0)
            .map(severity -> severity.getDisplayName() + " " + number(counts.count(severity)) + "건")
            .collect(Collectors.joining(", ", "심각도는 ", "입니다."));
    }

    /** 알림 제목과 같은 표기 — "48시간" · "90분". 알림 표기는 초를 버리므로 분으로 나누어떨어지지 않는 설정값은 초로 쓴다. */
    private static String threshold(Duration value) {
        return value.toSecondsPart() == 0 ? AssistantFindingAlert.thresholdText(value) : number(value.toSeconds()) + "초";
    }

    /** 알림 제목과 같은 표기 — "30일" · "36시간" · "90분". 초는 {@link #threshold} 와 같다. */
    private static String window(Duration value) {
        return value.toSecondsPart() == 0 ? RepeatedCancellationFindingProcessor.windowText(value) : threshold(value);
    }

    /** 시간 표기 뒤의 주격 조사 — "48시간이" · "90분이" · "30일이" · "90초가". */
    private static String subject(String duration) {
        return duration + (duration.endsWith("초") ? "가" : "이");
    }

    /** 천 단위로 끊는다. 이어 쓴 큰 수는 전송 전 개인정보 마스킹이 전화번호나 계좌번호로 볼 수 있다. */
    private static String number(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    private static String dollars(long cents) {
        return String.format(Locale.ROOT, "%,.2f", BigDecimal.valueOf(cents, 2));
    }
}
