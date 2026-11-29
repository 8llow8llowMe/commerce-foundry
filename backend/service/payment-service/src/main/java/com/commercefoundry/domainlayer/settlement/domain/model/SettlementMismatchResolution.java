package com.commercefoundry.domainlayer.settlement.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 불일치를 닫은 방법. 값을 더하면 {@code settlement_mismatch.resolution} 의 enum check 제약(Hibernate 가 이름 없이 만든다)도 운영 DDL 로 바꿔야 한다 —
 * MANUAL(#219 PR3b)이 그 선례다(이름을 조회한 뒤 drop / add).
 */
@Getter
@RequiredArgsConstructor
public enum SettlementMismatchResolution implements CodeNameDescribable {

    AUTO_CLEARED("자동 해소", "다시 대사했을 때 더는 어긋나지 않아 자동으로 닫았습니다."),
    MANUAL("직접 확인 후 해소", "운영자가 확인하고 직접 닫았습니다.");

    private final String displayName;
    private final String description;
}
