package com.commercefoundry.domainlayer.reorderexplanation.application.port.out;

import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationExecution;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationExecution.Result;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import java.util.Optional;
import java.util.UUID;

public interface ReorderExplanationExecutionPort {

    Optional<ReorderExplanationExecution> find(Key key);

    /** 새 예약의 복합 키 충돌만 DuplicateKey로 변환한다. 호출한 트랜잭션은 롤백해야 한다. */
    void insert(ReorderExplanationExecution execution);

    boolean complete(Key key, long jobId, UUID token, Result result);

    final class DuplicateKey extends RuntimeException {
    }
}
