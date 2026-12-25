package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingRepositoryPort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult.Rejection;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 운영 비서 탐지 결과의 저장 경계 (#224). 원천 · 수신자 원격 조회와 커밋 뒤 전달은 호출 쪽(스캔 Facade)의 책임이다.
 *
 * <p>쓰는 메서드는 모두 호출자 트랜잭션에 합류한다(MANDATORY) — 스캔 Facade 가 시간 상한이 있는 트랜잭션 하나에서
 * 상태 반영 · 수신자별 알림 저장(notification) · 알림 표시를 함께 커밋하거나 함께 롤백한다.
 * 먼저 그 종류의 스캔 행을 NOWAIT 로 잠근다 — 겹친 스캔은 잠금에서 바로 실패해 롤백되고, 잠금 뒤에는 관측 시작 시각이
 * 마지막 반영보다 엄격히 뒤일 때만 쓴다. 로그에는 종류 · 건수 · 고정 사유만 남긴다(원천 아이디를 넣지 않는다).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssistantFindingStateProcessor {

    private final AssistantFindingRepositoryPort findings;
    private final SnowflakeIdGenerator ids;
    private final Clock clock;

    /**
     * 그 종류에서 지금 OPEN 인 원천 아이디. 저장 전 판정에만 쓰는 짧은 읽기라 잠그지 않고 자기 트랜잭션에서 끝난다 — 원격 호출과 같은 트랜잭션에 두지 않는다.
     * 같은 종류의 스캔은 락으로 하나만 돌고, 그래도 겹치면 {@link #record} 의 잠금 · 관측 시각 비교가 거른다.
     */
    @Transactional(readOnly = true, timeout = 5)
    public Set<Long> findOpenSourceIds(AssistantFindingType type) {
        Objects.requireNonNull(type, "type");
        return findings.findOpen(type).stream().map(AssistantFinding::sourceId).collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 한 종류의 스캔 결과를 반영한다. 본 원천은 OPEN 으로 upsert(닫혀 있던 것은 새 회차)하고, 원천 기준 시각이 조회 창보다 이른 OPEN 은
     * EXPIRED, 해소 판정 구간 {@code [창 시작, coveredUntil)}(완전 스캔이면 창 전체)에서 보이지 않은 OPEN 은 RESOLVED 로 닫는다.
     * 잘린 스캔의 구간 뒤에서 보이지 않은 결과는 그대로 둔다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public AssistantFindingRecordResult record(AssistantFindingObservation observation) {
        Objects.requireNonNull(observation, "observation");
        var type = observation.type();
        var previous = findings.findScanLocked(type).orElse(null);
        var rejection = rejection(type, previous, observation.observedAt());
        if (rejection != null) {
            return AssistantFindingRecordResult.rejected(rejection, previous);
        }
        var now = now();
        // 첫 스캔은 결과 행보다 스캔 행을 먼저 INSERT · flush 한다 — 동시 첫 스캔의 경합을 스캔 PK 하나로 모아, 진 쪽이 결과 행
        // 유니크(uk_assistant_finding_type_source_id)에서 기다리거나 교착(40P01)하지 않고 결과 행을 쓰기 전에 PK 충돌(23505)로 끝나게 한다.
        var inserted = previous == null ? findings.insertScan(AssistantFindingScan.first(observation)) : null;
        var open = new LinkedHashMap<Long, AssistantFinding>();
        findings.findOpen(type).forEach(finding -> open.put(finding.sourceId(), finding));
        var reappearing = observation.items().stream().map(AssistantFindingObservation.Item::sourceId).filter(id -> !open.containsKey(id)).toList();
        var closed = new HashMap<Long, AssistantFinding>();
        if (!reappearing.isEmpty()) {
            for (var finding : findings.findBySourceIds(type, reappearing)) {
                if (finding.status() == AssistantFinding.Status.OPEN) {
                    throw new IllegalStateException("Assistant finding rows changed during the scan");
                }
                closed.put(finding.sourceId(), finding);
            }
        }

        var changes = new ArrayList<AssistantFinding>();
        int opened = 0;
        int reopened = 0;
        int updated = 0;
        var seen = new HashSet<Long>();
        for (var item : observation.items()) {
            seen.add(item.sourceId());
            var current = open.get(item.sourceId());
            var earlier = current != null ? current : closed.get(item.sourceId());
            if (earlier == null) {
                changes.add(AssistantFinding.open(ids.generateId(), type, item, now));
                opened++;
            } else {
                changes.add(earlier.observe(item, now));
                if (current != null) {
                    updated++;
                } else {
                    reopened++;
                }
            }
        }
        int resolved = 0;
        int expired = 0;
        for (var finding : open.values()) {
            if (seen.contains(finding.sourceId())) {
                continue;
            }
            if (finding.occurredAt().isBefore(observation.windowStart())) {
                changes.add(finding.expire(now));
                expired++;
            } else if (finding.occurredAt().isBefore(observation.coveredUntil())) {
                // [창 시작, coveredUntil) 은 이번 스캔이 빠짐없이 읽은 구간이다(완전 스캔이면 창 끝). 잘린 스캔도 이 앞 구간은 해소를 판정한다 —
                // 판정하지 않으면 적체가 길 때 이미 출고된 결과가 OPEN 으로 쌓이고, 적체가 풀린 첫 완전 스캔이 그만큼의 UPDATE 를 한 번에 떠안는다.
                changes.add(finding.resolve(now));
                resolved++;
            }
        }

        var saved = changes.isEmpty() ? List.<AssistantFinding>of() : findings.saveAll(changes);
        var scan = inserted != null ? inserted : findings.updateScanLocked(previous.accept(observation));
        if (!observation.complete()) {
            log.warn("assistant_finding_scan_incomplete type={} reason={} seen={}", type, observation.incompleteReason(), observation.items().size());
        }

        // 반영 뒤 상태: 건드리지 않은 OPEN 위에 저장 결과를 덮는다.
        var after = new TreeMap<Long, AssistantFinding>();
        open.values().forEach(finding -> after.put(finding.id(), finding));
        saved.forEach(finding -> after.put(finding.id(), finding));
        var stillOpen = after.values().stream().filter(finding -> finding.status() == AssistantFinding.Status.OPEN).toList();
        var pending = stillOpen.stream().filter(AssistantFinding::alertPending).toList();
        return new AssistantFindingRecordResult(null, scan, opened, reopened, updated, resolved, expired, stillOpen.size(), pending);
    }

    /**
     * 원천을 읽지 못한 스캔을 남긴다 — 탐지 결과는 그대로 두고 스캔 행의 관측 시각 · 사유만 바꾼다.
     *
     * @return 남겼으면 true. 미래 · 이미 반영한 스캔보다 늦지 않은 관측이면 아무것도 쓰지 않고 false
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean recordSourceFailure(AssistantFindingType type, Instant observedAt, String reason) {
        Objects.requireNonNull(type, "type");
        var failure = AssistantFindingScan.firstFailure(type, observedAt, reason);
        var previous = findings.findScanLocked(type).orElse(null);
        if (rejection(type, previous, failure.lastScanAt()) != null) {
            return false;
        }
        if (previous == null) {
            findings.insertScan(failure);
        } else {
            findings.updateScanLocked(previous.fail(failure.lastScanAt(), reason));
        }
        log.warn("assistant_finding_scan_failed type={} reason={}", type, reason);
        return true;
    }

    /**
     * 이 트랜잭션에서 수신자 알림을 저장한 결과에 알린 단계를 표시하고 스캔 행에 마지막 알림 시각을 남긴다.
     * 넘기는 결과는 같은 트랜잭션의 {@link #record} 가 돌려준 알림 대기 목록(저장 뒤 버전)이다 — 버전이 다르면 저장이 실패해 전체가 롤백된다.
     * 빈 목록이면 결과는 그대로 두고 마지막 알림 시각만 남긴다(재알림).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public AssistantFindingScan markAlerted(AssistantFindingType type, List<AssistantFinding> alerted) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(alerted, "alerted");
        var scan = findings.findScanLocked(type).orElseThrow(() -> new IllegalStateException("Assistant finding scan must exist before an alert"));
        var distinct = new HashSet<Long>();
        var marked = new ArrayList<AssistantFinding>(alerted.size());
        for (var finding : alerted) {
            if (finding == null || finding.type() != type || finding.version() == null || !distinct.add(finding.id())) {
                throw new IllegalArgumentException("Invalid alerted assistant findings");
            }
            marked.add(finding.markAlerted());
        }
        if (!marked.isEmpty()) {
            findings.saveAll(marked);
        }
        return findings.updateScanLocked(scan.alerted(now()));
    }

    private Rejection rejection(AssistantFindingType type, AssistantFindingScan previous, Instant observedAt) {
        // 잠금 뒤의 로컬 시각으로 판정한다.
        if (observedAt.isAfter(now())) {
            log.warn("assistant_finding_scan_rejected type={} reason=future_observation", type);
            return Rejection.FUTURE_OBSERVATION;
        }
        if (previous != null && !previous.accepts(observedAt)) {
            log.warn("assistant_finding_scan_rejected type={} reason=stale_observation", type);
            return Rejection.STALE_OBSERVATION;
        }
        return null;
    }

    /** 저장 열(timestamptz)의 정밀도로 자른다 — 저장 뒤에도 시각 비교가 그대로다. */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
