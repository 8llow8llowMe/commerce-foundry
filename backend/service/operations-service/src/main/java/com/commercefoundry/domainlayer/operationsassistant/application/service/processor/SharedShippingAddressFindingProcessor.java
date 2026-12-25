package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingKeysetWalk;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.SharedShippingAddressGroupPage;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 같은 배송지 여러 계정 탐지 규칙 (#224, {@link AssistantFindingType#SHARED_SHIPPING_ADDRESS}). 원천 행 → 탐지 항목 판정과 알림 내용을 정한다.
 * 원격 호출 · 저장은 하지 않는다 — 원천 조회는 {@link SharedShippingAddressSourceProcessor}, 수신자(notification)는 스캔 Facade, 저장은 {@link AssistantFindingStateProcessor} 다.
 *
 * <p>원천이 준 묶음은 모두 1 · WARNING 이다. 배송지 비교와 하한 판정은 원천 몫이고 여기서는 원천이 하한({@code min-members})을 지켰는지만 다시 본다(어기면 계약 위반 → 원천 실패).
 * 원천 아이디는 창 안 그 묶음의 가장 작은 주문 아이디(대표 주문)다 — 대표 주문이 창 밖으로 빠지거나 취소 완료되면 다음 주문이, 더 앞선 주문이 늦게 결제되면
 * 그 주문이 대표가 되어 이전 결과는 닫히고 새 결과로 다시 알린다(미완 관측이면 이전 결과가 열린 채 남는다).
 * {@code occurred_at} 은 묶음의 마지막 주문 생성 시각이다 — 관측마다 새 값으로 바뀌고, 창보다 이르면 만료 판정의 축이 된다.
 * 순회는 대표 주문 아이디 keyset({@link AssistantFindingKeysetWalk})이라 쪽 수 상한에 닿으면 아무것도 해소하지 않는다.
 * 알림에는 건수 · 창 길이 · 하한 · 고정 화면 경로만 둔다 — 배송지 · 주문 아이디 · 회원을 넣지 않고, 이 클래스는 로그를 남기지 않는다.
 */
@Component
@RequiredArgsConstructor
public class SharedShippingAddressFindingProcessor {

    /** 알림 출처 종류. 출처 종류 32자 상한에 맞춘 이름이다. 수신자마다 새 아이디를 쓰므로 대표 주문 아이디가 알림 행에 남지 않는다. */
    public static final String SOURCE_TYPE = "ASSISTANT_SHARED_ADDRESS";
    /** 알림이 여는 화면 — 주문 목록에 배송지 필터가 없어 이 종류로 거른 탐지 결과 목록(화면 권한 ORDER_READ 포함)으로 보낸다. 목록 행의 링크는 대표 주문 상세다. */
    public static final String LINK_PATH = "/admin/assistant/findings?type=SHARED_SHIPPING_ADDRESS";
    /** 원천(order)을 읽지 못한 스캔의 사유 코드. 원격 본문 · 예외 원문을 사유로 남기지 않는다. */
    public static final String SOURCE_UNAVAILABLE = "SOURCE_UNAVAILABLE";
    /** 창 끝을 관측 시각보다 앞당기는 양. 원천은 컷오프가 원천 서버의 현재 시각을 넘으면 400 으로 거절하므로 인스턴스 간 시계 차를 흡수한다. */
    public static final Duration SOURCE_CUTOFF_MARGIN = Duration.ofMinutes(1);
    /**
     * 원천 한 쪽(이 원천의 계약 상한). order 원천은 쪽마다 창 안 주문 전체를 다시 묶으므로 50 × 10쪽이면 같은 집계를 열 번 한다 — 그래서 다른 종류의 공용 상한
     * ({@link AssistantFindingProperties#MAX_PAGE_SIZE})을 쓰지 않고 한 번에 읽는다.
     */
    static final int PAGE_SIZE = 500;
    /**
     * 쪽 수 상한 — 한 스캔에 한 번만 부른다. 500묶음은 다른 종류의 기본값과 같다(저장 트랜잭션 상한 {@link AssistantFindingProperties#MAX_ITEMS_PER_SCAN} 이하).
     * 넘으면 미완 관측({@code MAX_PAGES})이라 아무것도 해소하지 않는다({@code operations-assistant.md} "같은 배송지 여러 계정").
     */
    static final int MAX_PAGES = 1;

    static final int STAGE = 1;

    private static final AssistantFindingType TYPE = AssistantFindingType.SHARED_SHIPPING_ADDRESS;
    private static final AssistantFinding.Severity SEVERITY = AssistantFinding.Severity.WARNING;

    private final AssistantFindingProperties properties;
    private final Clock clock;

    /** 지금(원천을 읽기 시작하는 로컬 시각) 시작하는 순회. 창은 주문 생성 시각 {@code [지금 − 창 길이, 지금 − 1분)}. */
    public AssistantFindingKeysetWalk startWalk() {
        return AssistantFindingKeysetWalk.start(TYPE, clock.instant(), SOURCE_CUTOFF_MARGIN, properties.sharedShippingAddress().window(), PAGE_SIZE, MAX_PAGES);
    }

    /** 원천에 넘길 한 배송지의 서로 다른 회원 수 하한. */
    public int minMembers() {
        return properties.sharedShippingAddress().minMembers();
    }

    /**
     * 원천 한 쪽을 순회에 반영한다. 원천이 준 묶음은 모두 탐지 항목이다.
     *
     * @return 다음 쪽을 더 읽어야 하면 true
     * @throws IllegalArgumentException 하한 미만 묶음 · 순서 · 창 위반(원천 계약 위반 — 스캔은 원천 실패로 남긴다)
     */
    public boolean accept(AssistantFindingKeysetWalk walk, SharedShippingAddressGroupPage page) {
        Objects.requireNonNull(walk, "walk");
        Objects.requireNonNull(page, "page");
        if (walk.type() != TYPE) {
            throw new IllegalArgumentException("walk");
        }
        int minMembers = minMembers();
        var items = page.groups().stream().map(group -> {
            if (group.memberCount() < minMembers) {
                throw new IllegalArgumentException("memberCount");
            }
            return new AssistantFindingObservation.Item(group.representativeOrderId(), group.lastOrderedAt(), STAGE, SEVERITY);
        }).toList();
        return walk.accept(items, page.truncated());
    }

    /** 반영 결과로 보낼 알림({@link AssistantFindingAlert#plan} — 종류 공통 규칙). 건수 · 창 길이 · 하한만 싣는다. */
    public Optional<AssistantFindingAlert> alert(AssistantFindingRecordResult result) {
        Objects.requireNonNull(result, "result");
        var settings = properties.sharedShippingAddress();
        var window = RepeatedCancellationFindingProcessor.windowText(settings.window());
        int minMembers = settings.minMembers();
        return AssistantFindingAlert.plan(result, settings.reminderInterval(), clock.instant(), SEVERITY,
            pending -> "최근 %s 동안 계정 %d개 이상이 함께 쓴 배송지 %d곳을 새로 확인했습니다. 주문을 확인해 주세요."
                .formatted(window, minMembers, pending.size()),
            open -> "여러 계정이 함께 쓰는 배송지 %d곳이 아직 기준 이상입니다. 주문을 확인해 주세요.".formatted(open),
            LINK_PATH, SOURCE_TYPE);
    }
}
