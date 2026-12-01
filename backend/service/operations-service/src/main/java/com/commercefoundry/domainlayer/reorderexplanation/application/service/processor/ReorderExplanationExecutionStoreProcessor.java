package com.commercefoundry.domainlayer.reorderexplanation.application.service.processor;

import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationExecutionPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationInputPort;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationExecution;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationExecution.Result;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;

/** 실행 예약의 저장 경계. 실패한 트랜잭션은 Facade가 종료한 뒤 재조회한다. */
@RequiredArgsConstructor
public class ReorderExplanationExecutionStoreProcessor {

    private final ReorderExplanationInputPort inputs;
    private final ReorderExplanationExecutionPort executions;

    public Optional<ReorderExplanationInput> findInput(Key key) {
        return inputs.find(key);
    }

    public Optional<ReorderExplanationExecution> findExecution(Key key) {
        return executions.find(key);
    }

    public void insert(ReorderExplanationExecution execution) {
        try {
            executions.insert(execution);
        } catch (ReorderExplanationExecutionPort.DuplicateKey duplicate) {
            throw new DuplicateReservation();
        }
    }

    public boolean complete(Key key, long jobId, UUID token, Result result) {
        return executions.complete(key, jobId, token, result);
    }

    public static final class DuplicateReservation extends RuntimeException {
    }
}
