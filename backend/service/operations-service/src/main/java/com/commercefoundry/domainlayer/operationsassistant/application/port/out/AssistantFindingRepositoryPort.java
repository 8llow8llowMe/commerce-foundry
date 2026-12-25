package com.commercefoundry.domainlayer.operationsassistant.application.port.out;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 운영 비서 탐지 결과 저장 (#224). 모두 호출자 트랜잭션 안에서만 동작한다.
 *
 * <p>{@link #findScanLocked} 로 그 종류의 스캔 행을 NOWAIT 로 잠근 뒤에만 나머지를 부른다 — 그 잠금이 같은 종류의 결과 행 쓰기까지 직렬화한다.
 * 쓰지 않는 읽기 트랜잭션의 {@link #findOpen} 만 잠금 없이 불러도 된다(저장 전 판정용).
 * 빈 조회 뒤에는 결과 행을 쓰기 전에 {@link #insertScan} 부터 부른다 — 동시 첫 스캔의 경합이 스캔 PK 하나에서 끝난다.
 * 그 PK 충돌은 같은 트랜잭션에서 복구하지 않는다.
 */
public interface AssistantFindingRepositoryPort {

    /** 그 종류의 스캔 행을 기다리지 않고 잠근다. 다른 저장이 쥐고 있으면 바로 실패한다. */
    Optional<AssistantFindingScan> findScanLocked(AssistantFindingType type);

    /** 새 스캔 행을 INSERT 하고 바로 flush 한다. 이 트랜잭션은 커밋까지 그 행의 잠금을 쥔다. */
    AssistantFindingScan insertScan(AssistantFindingScan scan);

    /**
     * 이 트랜잭션에서 잠근({@link #findScanLocked}) 또는 쓴({@link #insertScan} · 이 메서드) 스캔 행만 버전을 비교해 갱신한다.
     * 잠금 없이 읽은 행이면 {@code IllegalStateException} 이다.
     */
    AssistantFindingScan updateScanLocked(AssistantFindingScan scan);

    /** 그 종류의 OPEN 결과 전체(아이디 오름차순). 조회 창이 OPEN 결과 수를 묶는다. */
    List<AssistantFinding> findOpen(AssistantFindingType type);

    /** 그 종류에서 주어진 원천 아이디의 결과(상태 무관). */
    List<AssistantFinding> findBySourceIds(AssistantFindingType type, Collection<Long> sourceIds);

    /** 새 결과(version null)는 INSERT, 기존 결과는 버전을 비교해 UPDATE 하고 flush 한다. 반환은 입력 순서 · 저장 뒤 버전이다. */
    List<AssistantFinding> saveAll(List<AssistantFinding> findings);
}
