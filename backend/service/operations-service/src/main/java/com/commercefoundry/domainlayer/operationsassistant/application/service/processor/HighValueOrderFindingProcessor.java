package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingKeysetWalk;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.HighValueOrderCandidatePage;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 고액 주문 탐지 규칙 (#224, {@link AssistantFindingType#HIGH_VALUE_ORDER}). 원천 행 → 탐지 항목 판정과 알림 내용을 정한다.
 * 원격 호출 · 저장은 하지 않는다 — 원천 조회는 {@link HighValueOrderSourceProcessor}, 수신자(notification)는 스캔 Facade, 저장은 {@link AssistantFindingStateProcessor} 다.
 *
 * <p>원천이 준 주문은 모두 1 · WARNING 이다. 금액 하한 판정은 원천 몫이고 응답에 금액이 없어 여기서 다시 보지 않는다. {@code occurred_at} 은 주문 생성 시각이다.
 * 출고 · 취소된 주문은 원천에서 빠져 해소된다. 순회는 주문 아이디 keyset({@link AssistantFindingKeysetWalk})이라 쪽 수 상한에 닿으면 아무것도 해소하지 않는다.
 * 알림에는 건수와 고정 화면 경로만 둔다 — 주문번호 · 금액 · 회원을 넣지 않고, 이 클래스는 로그를 남기지 않는다.
 */
@Component
@RequiredArgsConstructor
public class HighValueOrderFindingProcessor {

    /** 알림 출처 종류. 수신자마다 새 아이디를 쓰므로 주문 아이디가 알림 행에 남지 않는다. */
    public static final String SOURCE_TYPE = "ASSISTANT_HIGH_VALUE_ORDER";
    /** 알림이 여는 화면 — 주문 목록에 금액 필터가 없어 이 종류로 거른 탐지 결과 목록(화면 권한 ORDER_READ 포함)으로 보낸다. 목록 행의 링크는 주문 상세다. */
    public static final String LINK_PATH = "/admin/assistant/findings?type=HIGH_VALUE_ORDER";
    /** 원천(order)을 읽지 못한 스캔의 사유 코드. 원격 본문 · 예외 원문을 사유로 남기지 않는다. */
    public static final String SOURCE_UNAVAILABLE = "SOURCE_UNAVAILABLE";
    /** 창 끝을 관측 시각보다 앞당기는 양. 원천은 컷오프가 원천 서버의 현재 시각을 넘으면 400 으로 거절하므로 인스턴스 간 시계 차를 흡수한다. */
    public static final Duration SOURCE_CUTOFF_MARGIN = Duration.ofMinutes(1);
    /** 원천 한 쪽(계약 상한). */
    static final int PAGE_SIZE = AssistantFindingProperties.MAX_PAGE_SIZE;
    /** 쪽 수 상한 — 쪽 크기 × 쪽 수 = 500건으로 다른 종류의 기본값과 같다(저장 트랜잭션 상한 1,000 이하). */
    static final int MAX_PAGES = 10;

    static final int STAGE = 1;

    private static final AssistantFindingType TYPE = AssistantFindingType.HIGH_VALUE_ORDER;
    private static final AssistantFinding.Severity SEVERITY = AssistantFinding.Severity.WARNING;

    private final AssistantFindingProperties properties;
    private final Clock clock;

    /** 지금(원천을 읽기 시작하는 로컬 시각) 시작하는 순회. 창은 주문 생성 시각 {@code [지금 − 조회 기간, 지금 − 1분)}. */
    public AssistantFindingKeysetWalk startWalk() {
        return AssistantFindingKeysetWalk.start(TYPE, clock.instant(), SOURCE_CUTOFF_MARGIN, properties.highValueOrder().lookback(), PAGE_SIZE, MAX_PAGES);
    }

    /** 원천에 넘길 KRW 결제 금액 하한(원). */
    public long minKrwAmount() {
        return properties.highValueOrder().minKrwAmount();
    }

    /** 원천에 넘길 USD 결제 금액 하한(센트). */
    public long minUsdAmount() {
        return properties.highValueOrder().minUsdAmount();
    }

    /**
     * 원천 한 쪽을 순회에 반영한다. 원천이 준 주문은 모두 탐지 항목이다.
     *
     * @return 다음 쪽을 더 읽어야 하면 true
     * @throws IllegalArgumentException 순서 · 창 위반(원천 계약 위반 — 스캔은 원천 실패로 남긴다)
     */
    public boolean accept(AssistantFindingKeysetWalk walk, HighValueOrderCandidatePage page) {
        Objects.requireNonNull(walk, "walk");
        Objects.requireNonNull(page, "page");
        if (walk.type() != TYPE) {
            throw new IllegalArgumentException("walk");
        }
        var items = page.candidates().stream()
            .map(candidate -> new AssistantFindingObservation.Item(candidate.orderId(), candidate.orderedAt(), STAGE, SEVERITY))
            .toList();
        return walk.accept(items, page.truncated());
    }

    /** 반영 결과로 보낼 알림({@link AssistantFindingAlert#plan} — 종류 공통 규칙). 건수만 싣는다. */
    public Optional<AssistantFindingAlert> alert(AssistantFindingRecordResult result) {
        Objects.requireNonNull(result, "result");
        return AssistantFindingAlert.plan(result, properties.highValueOrder().reminderInterval(), clock.instant(), SEVERITY,
            pending -> "결제 금액이 기준 이상인 출고 전 주문 %d건을 새로 확인했습니다. 출고 전에 주문을 확인해 주세요.".formatted(pending.size()),
            open -> "기준 금액 이상인 출고 전 주문 %d건이 아직 남아 있습니다. 출고 전에 주문을 확인해 주세요.".formatted(open),
            LINK_PATH, SOURCE_TYPE);
    }
}
