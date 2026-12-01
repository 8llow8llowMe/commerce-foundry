package com.commercefoundry.domainlayer.order.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.order.domain.model.ManualRefundScanCursor;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "manual_refund_scan_cursor", check = {
    @CheckConstraint(name = "ck_manual_refund_scan_cursor_singleton", constraint = "id = 1"),
    @CheckConstraint(name = "ck_manual_refund_scan_cursor_generation", constraint = "generation > 0"),
    @CheckConstraint(name = "ck_manual_refund_scan_cursor_position",
        constraint = "(after_claim_id = 0 and upper_claim_id is null) or (after_claim_id > 0 and upper_claim_id is not null and upper_claim_id > after_claim_id)")
})
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ManualRefundScanCursorEntity {

    @Id
    private Short id;

    @Column(nullable = false)
    private long generation;

    @Column(nullable = false)
    private long afterClaimId;

    private Long upperClaimId;

    public static ManualRefundScanCursorEntity from(short id, ManualRefundScanCursor cursor) {
        var entity = new ManualRefundScanCursorEntity();
        entity.id = id;
        entity.advance(cursor);
        return entity;
    }

    public ManualRefundScanCursor toDomain() {
        return new ManualRefundScanCursor(generation, afterClaimId, upperClaimId);
    }

    public void advance(ManualRefundScanCursor cursor) {
        generation = cursor.generation();
        afterClaimId = cursor.afterClaimId();
        upperClaimId = cursor.upperClaimId();
    }
}
