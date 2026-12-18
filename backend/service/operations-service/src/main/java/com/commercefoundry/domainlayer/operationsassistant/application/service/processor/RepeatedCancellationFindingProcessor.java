package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingKeysetWalk;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.RepeatedCancellationMemberPage;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 반복 취소 회원 탐지 규칙 (#224 P3-2, {@link AssistantFindingType#REPEATED_CANCELLATION}). 원천 행 → 탐지 항목 판정과 알림 내용을 정한다.
 * 원격 호출 · 저장은 하지 않는다 — 원천 조회는 {@link RepeatedCancellationSourceProcessor}, 수신자(notification)는 스캔 Facade, 저장은 {@link AssistantFindingStateProcessor} 다.
 *
 * <ul>
 *   <li>1 · WARNING — 원천이 준 회원 전부. 원천이 창 안 결제 후 취소 <b>접수</b>(거절 포함) 주문 수가 {@code min-orders} 이상인 회원만 주므로 기준 판정은 원천 몫이고,
 *       여기서는 원천이 하한을 지켰는지만 다시 본다(어기면 계약 위반 → 원천 실패).</li>
 * </ul>
 * 탐지 결과의 기준 시각({@code occurred_at})은 그 회원의 마지막 취소 접수 시각이다 — 관측마다 새 값으로 바뀌고, 창보다 이르면 만료 판정의 축이 된다.
 * 순회는 회원 아이디 keyset({@link AssistantFindingKeysetWalk})이라 쪽 수 상한에 닿으면 아무것도 해소하지 않는다.
 * 알림 제목 · 링크에는 건수 · 창 길이 · 하한 · 고정 화면 경로만 둔다 — 회원 아이디 · 이름 · 주문번호 · 금액을 넣지 않고, 이 클래스는 로그를 남기지 않는다.
 */
@Component
@RequiredArgsConstructor
public class RepeatedCancellationFindingProcessor {

    /** 알림 출처 종류. 수신자마다 새 아이디를 쓰므로 회원 아이디가 알림 행에 남지 않는다. */
    public static final String SOURCE_TYPE = "ASSISTANT_REPEATED_CANCELLATION";
    /** 어드민 취소 클레임 목록(고정 경로, 콘솔 {@code /claims?type=CANCELLATION} — 화면 권한 ORDER_READ). 회원 필터 화면이 없어 회원 아이디를 넣지 않는다. */
    public static final String LINK_PATH = AssistantFindingTypePolicy.linkPath(AssistantFindingType.REPEATED_CANCELLATION, 0L);
    /** 원천(order)을 읽지 못한 스캔의 사유 코드. 원격 본문 · 예외 원문을 사유로 남기지 않는다. */
    public static final String SOURCE_UNAVAILABLE = "SOURCE_UNAVAILABLE";
    /** 창 끝을 관측 시각보다 앞당기는 양. 원천은 컷오프가 원천 서버의 현재 시각을 넘으면 400 으로 거절하므로 인스턴스 간 시계 차를 흡수한다. */
    public static final Duration SOURCE_CUTOFF_MARGIN = Duration.ofMinutes(1);
    /** 원천 한 쪽(계약 상한). */
    static final int PAGE_SIZE = AssistantFindingProperties.MAX_PAGE_SIZE;
    /**
     * 쪽 수 상한 — 쪽 크기 × 쪽 수 = 500명으로 다른 종류의 기본값과 같다(저장 트랜잭션 상한 1,000 이하). order 원천은 쪽마다 창 안 취소 클레임 전체를 다시 집계하므로
     * 한 스캔의 원천 비용은 쪽 수 × 취소 클레임 수다({@code operations-assistant.md} "반복 취소 회원").
     */
    static final int MAX_PAGES = 10;

    static final int STAGE = 1;

    private static final AssistantFindingType TYPE = AssistantFindingType.REPEATED_CANCELLATION;
    private static final AssistantFinding.Severity SEVERITY = AssistantFinding.Severity.WARNING;

    private final AssistantFindingProperties properties;
    private final Clock clock;

    /** 지금(원천을 읽기 시작하는 로컬 시각) 시작하는 순회. 창은 취소 접수 시각 {@code [지금 − 창 길이, 지금 − 1분)}. */
    public AssistantFindingKeysetWalk startWalk() {
        return AssistantFindingKeysetWalk.start(TYPE, clock.instant(), SOURCE_CUTOFF_MARGIN, properties.repeatedCancellation().window(), PAGE_SIZE, MAX_PAGES);
    }

    /** 원천에 넘길 취소 주문 수 하한. */
    public int minOrders() {
        return properties.repeatedCancellation().minOrders();
    }

    /**
     * 원천 한 쪽을 순회에 반영한다. 원천이 준 회원은 모두 탐지 항목이다.
     *
     * @return 다음 쪽을 더 읽어야 하면 true
     * @throws IllegalArgumentException 하한 미만 회원 · 순서 · 창 위반(원천 계약 위반 — 스캔은 원천 실패로 남긴다)
     */
    public boolean accept(AssistantFindingKeysetWalk walk, RepeatedCancellationMemberPage page) {
        Objects.requireNonNull(walk, "walk");
        Objects.requireNonNull(page, "page");
        if (walk.type() != TYPE) {
            throw new IllegalArgumentException("walk");
        }
        int minOrders = minOrders();
        var items = page.members().stream().map(member -> {
            if (member.canceledOrderCount() < minOrders) {
                throw new IllegalArgumentException("canceledOrderCount");
            }
            return new AssistantFindingObservation.Item(member.memberId(), member.lastRequestedAt(), STAGE, SEVERITY);
        }).toList();
        return walk.accept(items, page.truncated());
    }

    /** 반영 결과로 보낼 알림({@link AssistantFindingAlert#plan} — 종류 공통 규칙). 건수 · 창 길이 · 하한만 싣는다. */
    public Optional<AssistantFindingAlert> alert(AssistantFindingRecordResult result) {
        Objects.requireNonNull(result, "result");
        var settings = properties.repeatedCancellation();
        var window = windowText(settings.window());
        int minOrders = settings.minOrders();
        return AssistantFindingAlert.plan(result, settings.reminderInterval(), clock.instant(), SEVERITY,
            pending -> "최근 %s 동안 주문 %d건 이상에 결제 후 취소를 접수한 회원 %d명을 새로 확인했습니다. 취소 클레임을 확인해 주세요."
                .formatted(window, minOrders, pending.size()),
            open -> "결제 후 취소를 반복 접수한 회원 %d명이 아직 기준 이상입니다. 취소 클레임을 확인해 주세요.".formatted(open),
            LINK_PATH, SOURCE_TYPE);
    }

    /** 분 단위 창 길이를 제목용으로 쓴다 — 일로 나누어떨어지면 "30일", 시간이면 "36시간", 아니면 "90분". */
    static String windowText(Duration window) {
        if (window.toMinutesPart() == 0 && window.toHoursPart() == 0) {
            return window.toDays() + "일";
        }
        return AssistantFindingAlert.thresholdText(window);
    }
}
