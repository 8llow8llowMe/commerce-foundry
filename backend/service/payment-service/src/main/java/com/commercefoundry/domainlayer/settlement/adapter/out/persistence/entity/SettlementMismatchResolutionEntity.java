package com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatch;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolutionRecord;
import com.commercefoundry.persistence.entity.BaseEntity;
import com.commercefoundry.shared.commerce.CurrencyCode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

/**
 * 정산 불일치 수동 해소 이력 (#219 PR3b) — 운영자가 직접 닫을 때마다 한 행을 <b>더하기만</b> 한다(수정 · 삭제 없음). 불일치 행은 재대사가 다시 열면 해소한 관리자 · 사유를
 * 비우므로 이 표가 "누가 · 언제 · 어떤 금액을 보고 · 어떤 사유로 닫았는지" 의 원본이다. 불일치 아이디는 물리 FK 를 두지 않는 raw 참조다
 * ({@code coding-conventions.md} §9 — 연관관계 어노테이션 없음).
 *
 * <p>아이디(Snowflake)를 직접 넣고 {@code @Version} 이 없어 {@link Persistable} 로 새 행을 감사 시각으로 판정한다 — 기본 {@code save} 의 merge(행마다 SELECT)를 피한다
 * ({@link PgSettlementItemEntity} 와 같다). 상태 엔티티가 아니라 setter · 도메인 전이가 없다.
 */
@Entity
@Table(
    name = "settlement_mismatch_resolution",
    comment = "정산 불일치 수동 해소 이력 (해소할 때마다 한 행, 수정 · 삭제하지 않는다)",
    // 불일치 하나의 해소 이력 조회(후속 API)와 불일치 삭제 · 정리의 근거. 한 불일치의 이력은 몇 건뿐이라 해소 시각 정렬은 인덱스에 싣지 않는다
    indexes = @Index(name = "idx_settlement_mismatch_resolution_mismatch_id", columnList = "mismatch_id")
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SettlementMismatchResolutionEntity extends BaseEntity implements Persistable<Long> {

    @Id
    @Column(name = "id", comment = "해소 이력 아이디 (Snowflake)")
    private Long id;

    @Column(name = "mismatch_id", nullable = false, comment = "해소한 불일치 아이디 (FK: settlement_mismatch.id)")
    private Long mismatchId;

    @Column(name = "resolved_by", nullable = false, comment = "해소한 관리자 회원 아이디 (FK: member.id)")
    private Long resolvedBy;

    @Column(name = "note", nullable = false, length = SettlementMismatch.RESOLUTION_NOTE_MAX_LENGTH, comment = "운영자가 적은 해소 사유 (자유 입력 — 로그 출력 금지)")
    private String note;

    @Column(name = "expected_amount", nullable = false, comment = "해소할 때 운영자가 본 우리 기록 쪽 금액 (최소 화폐 단위)")
    private long expectedAmount;

    @Column(name = "actual_amount", nullable = false, comment = "해소할 때 운영자가 본 PG 쪽 금액 (최소 화폐 단위, 음수일 수 있다)")
    private long actualAmount;

    @Enumerated(EnumType.STRING)
    @Column(name = "currency", nullable = false, length = 3, comment = "금액 통화")
    private CurrencyCode currency;

    @Column(name = "resolved_at", nullable = false, comment = "해소한 시각")
    private Instant resolvedAt;

    public static SettlementMismatchResolutionEntity from(SettlementMismatchResolutionRecord record) {
        SettlementMismatchResolutionEntity entity = new SettlementMismatchResolutionEntity();
        entity.id = record.id();
        entity.mismatchId = record.mismatchId();
        entity.resolvedBy = record.resolvedBy();
        entity.note = record.note();
        entity.expectedAmount = record.expectedAmount();
        entity.actualAmount = record.actualAmount();
        entity.currency = record.currency();
        entity.resolvedAt = record.resolvedAt();
        return entity;
    }

    public SettlementMismatchResolutionRecord toDomain() {
        return new SettlementMismatchResolutionRecord(id, mismatchId, resolvedBy, note, expectedAmount, actualAmount, currency, resolvedAt);
    }

    /** 감사 시각은 persist 때 채워진다 — 비어 있으면 아직 저장하지 않은 행이다. */
    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
