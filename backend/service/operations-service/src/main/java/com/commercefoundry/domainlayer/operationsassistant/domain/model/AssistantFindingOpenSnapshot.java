package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import java.time.Instant;
import java.util.Objects;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 한 탐지 종류의 지금 저장된 {@code OPEN} 결과 건수와, 그 건수를 남긴 스캔이 끝까지 갔는지 (#224). 건수는 원천을 다시 센 값이 아니라 마지막 스캔의 결과라
 * 스캔 상태 없이는 0건이 "없음" 인지 "아직 모름" 인지 가를 수 없다. 원천 아이디와 스캔이 멈춘 사유는 담지 않는다.
 *
 * @param lastCompleteScanAt 마지막으로 끝까지 간 스캔의 관측 시작 시각. {@link ScanState#NEVER_COMPLETED} 일 때만 null 이다
 */
public record AssistantFindingOpenSnapshot(AssistantFindingOpenCounts counts, ScanState scanState, Instant lastCompleteScanAt) {

    public AssistantFindingOpenSnapshot {
        Objects.requireNonNull(counts, "counts");
        Objects.requireNonNull(scanState, "scanState");
        if ((scanState == ScanState.NEVER_COMPLETED) != (lastCompleteScanAt == null)) {
            throw new IllegalArgumentException("탐지 스캔 상태와 마지막 완료 시각이 서로 맞지 않습니다.");
        }
    }

    /** @param scan 그 종류의 스캔 상태. 한 번도 스캔하지 않아 행이 없으면 null */
    public static AssistantFindingOpenSnapshot of(AssistantFindingOpenCounts counts, AssistantFindingScan scan) {
        if (scan == null || scan.lastCompleteScanAt() == null) {
            return new AssistantFindingOpenSnapshot(counts, ScanState.NEVER_COMPLETED, null);
        }
        return new AssistantFindingOpenSnapshot(counts, scan.incompleteReason() == null ? ScanState.COMPLETED : ScanState.INCOMPLETE, scan.lastCompleteScanAt());
    }

    /** 저장된 결과가 없지만 끝까지 찾아본 적도 없어, 0건이라고 말할 수 없다. */
    public boolean countUnknown() {
        return counts.total() == 0 && scanState == ScanState.NEVER_COMPLETED;
    }

    /** 마지막 스캔이 끝까지 가지 못해 아직 찾지 못한 건이 있을 수 있다. */
    public boolean mayMissFindings() {
        return scanState != ScanState.COMPLETED;
    }

    @Getter
    @RequiredArgsConstructor
    public enum ScanState implements CodeNameDescribable {
        COMPLETED("끝까지 실행함", "마지막 탐지를 끝까지 실행했습니다."),
        INCOMPLETE("끝까지 실행하지 못함", "마지막 탐지를 끝까지 실행하지 못해 빠진 건이 있을 수 있습니다."),
        NEVER_COMPLETED("끝까지 실행한 적 없음", "탐지를 아직 한 번도 끝까지 실행하지 못했습니다.");

        private final String displayName;
        private final String description;
    }
}
