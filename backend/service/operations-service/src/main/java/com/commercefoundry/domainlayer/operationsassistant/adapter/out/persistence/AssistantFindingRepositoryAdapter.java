package com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.entity.AssistantFindingEntity;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.entity.AssistantFindingScanEntity;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.repository.AssistantFindingRepository;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.repository.AssistantFindingScanRepository;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingRepositoryPort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.hibernate.LockMode;
import org.hibernate.Session;
import org.hibernate.SessionCheckMode;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class AssistantFindingRepositoryAdapter implements AssistantFindingRepositoryPort {

    /** IN 절 한 번의 아이디 수. 결과가 많아도 바인드 파라미터 상한에 닿지 않게 나눈다. */
    static final int CHUNK = 1000;

    /**
     * 이 트랜잭션이 스캔 행의 배타 잠금을 쥐고 있다는 Hibernate 잠금 모드. NOWAIT 잠금 조회는 {@code PESSIMISTIC_WRITE}({@code UPGRADE_NOWAIT}) 이고,
     * 같은 트랜잭션에서 그 행을 INSERT · UPDATE 해 flush 하면 Hibernate 가 {@code WRITE} 로 바꾼다(JPA {@code getLockMode} 는
     * {@code PESSIMISTIC_FORCE_INCREMENT} 로 보인다) — 다시 잠금 조회해도 {@code PESSIMISTIC_WRITE} 로 돌아오지 않는다. 행 잠금은 둘 다 커밋까지 유지된다.
     * 잠금 없이 읽은 행({@code NONE} · {@code READ}) · 공유 잠금은 받지 않는다.
     */
    private static final Set<LockMode> ROW_LOCK_HELD = EnumSet.of(LockMode.PESSIMISTIC_WRITE, LockMode.UPGRADE_NOWAIT, LockMode.WRITE,
        LockMode.PESSIMISTIC_FORCE_INCREMENT);

    private final AssistantFindingRepository findings;
    private final AssistantFindingScanRepository scans;
    private final EntityManager entityManager;

    @Override
    public Optional<AssistantFindingScan> findScanLocked(AssistantFindingType type) {
        return scans.findByIdForUpdate(type.name()).map(AssistantFindingScanEntity::toDomain);
    }

    @Override
    public AssistantFindingScan insertScan(AssistantFindingScan scan) {
        // 빈 조회 뒤 경쟁자가 먼저 커밋해도 신규 INSERT 를 유지한다(PK 충돌이면 트랜잭션 전체 실패). 재조회 · upsert 하지 않는다.
        return scans.saveAndFlush(new AssistantFindingScanEntity(scan)).toDomain();
    }

    @Override
    public AssistantFindingScan updateScanLocked(AssistantFindingScan scan) {
        // WRITE 는 INSERT · UPDATE 가 DB 에 나간 뒤에야 행 잠금이다 — 판정 전에 쌓인 쓰기를 내보낸다.
        entityManager.flush();
        var row = entityManager.getReference(AssistantFindingScanEntity.class, scan.type().name());
        // getReference 는 잠금 증거가 아니다. 필드 접근 전에 같은 영속성 컨텍스트에서 로딩 · 배타 행 잠금을 확인한다.
        if (!entityManager.contains(row) || !entityManager.getEntityManagerFactory().getPersistenceUnitUtil().isLoaded(row)
            || !ROW_LOCK_HELD.contains(entityManager.unwrap(Session.class).getCurrentLockMode(row))) {
            throw new IllegalStateException("Assistant finding scan must be loaded and locked in this transaction");
        }
        row.accept(scan);
        entityManager.flush();
        return row.toDomain();
    }

    @Override
    public List<AssistantFinding> findOpen(AssistantFindingType type) {
        return findings.findByStatusAndTypeOrderByIdAsc(AssistantFinding.Status.OPEN, type.name()).stream().map(AssistantFindingEntity::toDomain).toList();
    }

    @Override
    public List<AssistantFinding> findBySourceIds(AssistantFindingType type, Collection<Long> sourceIds) {
        var result = new ArrayList<AssistantFinding>(sourceIds.size());
        for (var chunk : chunks(List.copyOf(sourceIds))) {
            findings.findByTypeAndSourceIdIn(type.name(), chunk).forEach(row -> result.add(row.toDomain()));
        }
        return result;
    }

    @Override
    public List<AssistantFinding> saveAll(List<AssistantFinding> changes) {
        var existing = changes.stream().filter(finding -> finding.version() != null).map(AssistantFinding::id).toList();
        // 기존 행을 한 번에 영속성 컨텍스트로 올린다 — merge 가 행마다 SELECT 하지 않게. 이미 올라온 행(같은 트랜잭션의 조회 · 저장)은
        // 다시 읽지 않고(session check), 나머지만 묶어 읽는다. DB 에 없는 행은 저장하지 않는다. 올라온 뒤 다른 트랜잭션이 바꾸거나 지운 행은
        // 아래 merge 의 버전 비교(UPDATE ... where version = ?)가 낙관적 락 실패로 막는다.
        var session = entityManager.unwrap(Session.class);
        long loaded = 0;
        for (var chunk : chunks(existing)) {
            loaded += session.findMultiple(AssistantFindingEntity.class, chunk, SessionCheckMode.ENABLED).stream().filter(Objects::nonNull).count();
        }
        if (loaded != existing.size()) {
            throw new IllegalStateException("Assistant finding rows changed during the scan");
        }
        // 새 행(version null)은 persist, 기존 행은 merge 가 버전을 비교한다 — 다르면 ObjectOptimisticLockingFailureException 으로 전체가 롤백된다.
        var saved = findings.saveAll(changes.stream().map(AssistantFindingEntity::from).toList());
        findings.flush();
        return saved.stream().map(AssistantFindingEntity::toDomain).toList();
    }

    private static List<List<Long>> chunks(List<Long> ids) {
        var result = new ArrayList<List<Long>>();
        for (int from = 0; from < ids.size(); from += CHUNK) {
            result.add(ids.subList(from, Math.min(ids.size(), from + CHUNK)));
        }
        return result;
    }
}
