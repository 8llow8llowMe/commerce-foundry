package com.commercefoundry.domainlayer.product.application.port.out;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** 이관 초안의 본문과 해당 체크포인트에 묶인 승인. 호출자는 신뢰된 이관 경계에서만 이 포트를 구성한다. */
public interface ProductDetailImageDraftPort {

    /** 같은 스냅숏에서 읽은 초안 본문, 체크포인트 및 해당 초안의 승인을 돌려준다. */
    Optional<Snapshot> find(UUID draftId);

    /**
     * 현재 체크포인트, 본문 및 원본 참조별 승인이 expected와 일치할 때 본문과 다음 체크포인트를 원자적으로 저장한다.
     * 조건 불일치는 false, 기록 실패는 이전 상태를 유지한 채 예외로 반환한다.
     */
    boolean saveIfCurrent(UUID draftId, Snapshot expected, Description updated, long nextCheckpoint);

    record Snapshot(long checkpoint, Description description, Map<String, String> approvedKeys) {

        public Snapshot {
            Objects.requireNonNull(description);
            approvedKeys = Map.copyOf(approvedKeys);
        }

        @Override
        public String toString() {
            return "Snapshot[redacted]";
        }
    }

    record Description(String html, String htmlEn) {

        @Override
        public String toString() {
            return "Description[redacted]";
        }
    }
}
