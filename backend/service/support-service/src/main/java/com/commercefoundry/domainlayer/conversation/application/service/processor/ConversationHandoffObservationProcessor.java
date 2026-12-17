package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.info.HandoffObservationInfo;
import com.commercefoundry.domainlayer.conversation.application.model.HandoffObservationCursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationHandoffObservationReadPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.WaitingHandoffQueryResult;
import com.commercefoundry.domainlayer.conversation.domain.model.BusinessHours;
import com.commercefoundry.domainlayer.conversation.domain.model.BusinessHoursState;
import com.commercefoundry.global.properties.SupportBusinessHoursProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 장기 미수락 상담 관측 (#471, support-conversation-guide.md "장기 미수락 관측 internal API"). 재알림 판정 · 알림 생성은 operations 가 한다 — 여기는 읽기만 한다.
 *
 * <ul>
 *   <li>대기 시작점 {@code waitingSince} = max(이관 요청 시각, 지금 이어지는 영업 구간의 시작). 영업시간 밖에 접수돼 개장을 기다린 시간은 대기로 세지 않는다.
 *       영업 구간 시작은 31일 안에서만 찾는다 — 요청이 31일 안이면 영업 구간 시작과 견준 값이고, 구간이 31일 넘게 이어져 시작을 못 찾으면
 *       그보다 오래된 대기는 요청 시각부터 센다. 설정이 꺼져 있으면 이관 요청 시각 그대로다.</li>
 *   <li>영업시간 밖이면 비운다(밤사이 재알림 없음). 커서와 무관하다.</li>
 *   <li>DB 는 {@code handoffRequestedAt ≤ observedAt - minWait} 로만 거른다. 영업시간 시작 {@code openedAt} 이 그 경계 이하면 걸러진 행은 모두
 *       {@code waitingSince ≤ 경계} 라 조건을 만족하고, 경계보다 늦으면 어떤 행도 만족하지 못해 DB 를 읽지 않는다 — 넉넉히 읽어 다시 거를 필요가 없다.
 *       {@code waitingSince} 는 요청 시각에 대해 단조 증가라 DB 의 (요청 시각, 아이디) 순서가 곧 오래 기다린 순이다(같은 영업 시작에 묶인 행은 요청 시각 순).</li>
 *   <li>keyset 페이지 — 커서를 주면 (요청 시각, 아이디)가 커서보다 뒤인 행부터 읽는다. 경계 · 영업시간 판정은 페이지마다 그 요청의 관측 시각으로 다시 한다.</li>
 * </ul>
 */
@Component
public class ConversationHandoffObservationProcessor {

    public static final int MIN_WAIT_MINUTES = 1;
    public static final int MAX_WAIT_MINUTES = 1440;
    public static final int MIN_SIZE = 1;
    public static final int MAX_SIZE = 100;

    private final BusinessHours businessHours;
    private final Clock clock;
    private final ConversationHandoffObservationReadPort readPort;

    public ConversationHandoffObservationProcessor(SupportBusinessHoursProperties properties, Clock clock, ConversationHandoffObservationReadPort readPort) {
        this.businessHours = properties.businessHours().orElse(null);
        this.clock = clock;
        this.readPort = readPort;
    }

    /** @param after 다음 페이지 커서. 첫 페이지면 {@code null} */
    public HandoffObservationInfo observe(int minWaitMinutes, int size, HandoffObservationCursor after) {
        if (minWaitMinutes < MIN_WAIT_MINUTES || minWaitMinutes > MAX_WAIT_MINUTES || size < MIN_SIZE || size > MAX_SIZE) {
            throw new IllegalArgumentException("minWaitMinutes 는 1~1440, size 는 1~100 입니다.");
        }
        // 저장 시각이 마이크로초라 경계를 같은 정밀도로 맞춘다(커서 시각은 HandoffObservationCursor 가 같은 정밀도로 버린다)
        Instant observedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant requestedAtOrBefore = observedAt.minus(Duration.ofMinutes(minWaitMinutes));

        BusinessHoursState state;
        Instant openedAt = null;
        if (businessHours == null) {
            state = BusinessHoursState.NOT_CONFIGURED;
        } else if (!businessHours.isOpen(observedAt)) {
            return HandoffObservationInfo.empty(observedAt, BusinessHoursState.CLOSED);
        } else {
            state = BusinessHoursState.OPEN;
            // 31일 넘게 이어진 영업 구간이면 빈 값 — 31일 안의 요청은 모두 그 구간 안에 접수됐으므로 요청 시각이 곧 max 다
            openedAt = businessHours.openedAt(observedAt).orElse(null);
        }
        if (openedAt != null && openedAt.isAfter(requestedAtOrBefore)) {
            return HandoffObservationInfo.empty(observedAt, state);
        }

        List<WaitingHandoffQueryResult> rows = readPort.findWaitingRequestedAtOrBefore(requestedAtOrBefore, after, size + 1);
        Instant waitingFloor = openedAt;
        List<HandoffObservationInfo.Item> items = rows.stream().limit(size)
            .map(row -> new HandoffObservationInfo.Item(row.conversationId(), row.handoffRequestedAt(), waitingSince(row.handoffRequestedAt(), waitingFloor)))
            .toList();
        return new HandoffObservationInfo(observedAt, state, items, rows.size() > size);
    }

    private static Instant waitingSince(Instant handoffRequestedAt, Instant openedAt) {
        return openedAt != null && openedAt.isAfter(handoffRequestedAt) ? openedAt : handoffRequestedAt;
    }
}
