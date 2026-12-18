package com.commercefoundry.domainlayer.notification.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * 상담 장기 미수락 재알림(#471 PR-2b)의 순수 판정. 원격 조회 · 저장은 하지 않는다.
 *
 * <p>경과 = 관측 시각 − 대기 시작점. 경과가 {@code [interval, interval × (maxCount + 1))} 이면 재알림 후보다. 후보가 실제로 알림을 받는지는
 * 대화별 억제 기록의 조건부 UPDATE(창 = {@code interval})가 정한다 — 한 대화는 {@code interval} 에 한 번 이하라 이 구간 안에서 최대 {@code maxCount} 번이다.
 * 상한을 지난 대기는 더 알리지 않는다(어드민 상담 큐에서 본다).
 *
 * @param interval 재알림 간격이자 관측 API 의 최소 대기({@code minWaitMinutes}). 분 단위, 1분 이상 1일 이하
 * @param maxCount 한 대기 구간에서 다시 알리는 최대 횟수, 1~{@value #MAX_COUNT_LIMIT}
 */
public record CsHandoffReminderPolicy(Duration interval, int maxCount) {
    public static final int MAX_COUNT_LIMIT = 10;
    /** support 관측 API 의 {@code minWaitMinutes} 상한(1440)과 같다. */
    public static final Duration MAX_INTERVAL = Duration.ofDays(1);
    /** support 관측 API 의 {@code size} 상한. */
    public static final int PAGE_SIZE_LIMIT = 100;
    /** 한 주기가 읽는 페이지 수의 절대 상한. */
    public static final int MAX_PAGES_LIMIT = 50;
    /** 알림 수신자 상한 — 대화 하나의 알림 저장 한 번(5,000)과 SSE 전달 배치 상한 안이다. */
    public static final int MAX_RECIPIENTS = 1000;

    public CsHandoffReminderPolicy {
        Objects.requireNonNull(interval, "interval");
        if (interval.compareTo(Duration.ofMinutes(1)) < 0 || interval.compareTo(MAX_INTERVAL) > 0
            || interval.toSecondsPart() != 0 || interval.toNanosPart() != 0) {
            throw new IllegalArgumentException("상담 재알림 간격은 1분 이상 1일 이하의 분 단위여야 합니다.");
        }
        if (maxCount < 1 || maxCount > MAX_COUNT_LIMIT) {
            throw new IllegalArgumentException("상담 재알림 최대 횟수가 허용 범위를 벗어났습니다.");
        }
    }

    /** 관측 API 에 넘길 최소 대기 분. */
    public int minWaitMinutes() {
        return Math.toIntExact(interval.toMinutes());
    }

    /** 이 경과 이상이면 더 알리지 않는다(제외). */
    public Duration giveUpAfter() {
        return interval.multipliedBy(maxCount + 1L);
    }

    /** 경과가 {@code [interval, interval × (maxCount + 1))} 안인가. 대기 시작점이 관측 시각보다 늦으면 아니다. */
    public boolean isDue(Instant observedAt, Instant waitingSince) {
        Duration elapsed = Duration.between(Objects.requireNonNull(waitingSince, "waitingSince"), Objects.requireNonNull(observedAt, "observedAt"));
        return elapsed.compareTo(interval) >= 0 && elapsed.compareTo(giveUpAfter()) < 0;
    }

    /** 페이지들에서 후보 대화 아이디를 오래 기다린 순으로 고른다. 페이지 사이 재이관으로 같은 대화가 다시 보여도 한 번만 넣는다. */
    public List<Long> dueConversationIds(List<CsHandoffWaitingPage> pages) {
        var due = new LinkedHashSet<Long>();
        for (CsHandoffWaitingPage page : pages) {
            for (CsHandoffWaitingPage.Waiting waiting : page.items()) {
                if (isDue(page.observedAt(), waiting.waitingSince())) {
                    due.add(waiting.conversationId());
                }
            }
        }
        return List.copyOf(due);
    }
}
