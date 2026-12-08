package com.commercefoundry.domainlayer.aiusage.adapter.out.persistence;

import com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.entity.AiUsageReservationOperationEntity;
import com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.repository.AiUsageReservationOperationRepository;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiDailyBudgetExceededException;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageBudgetSavepointPort;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageReservationOperationPort;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiCost;
import java.sql.Savepoint;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class AiUsageReservationOperationAdapter implements AiUsageReservationOperationPort, AiUsageBudgetSavepointPort {

    private final AiUsageReservationOperationRepository repository;
    private final JdbcTemplate jdbc;

    @Override
    public boolean claim(String ownerService, String operationHash, String inputHash, Instant now) {
        return repository.claim(ownerService, operationHash, inputHash, now, AiCost.CURRENCY) == 1;
    }

    @Override
    public StoredDecision findDecision(String ownerService, String operationHash) {
        var key = new AiUsageReservationOperationEntity.Key(ownerService, operationHash);
        var row = repository.findById(key).orElseThrow(() -> new IllegalStateException("예약 작업 판정 행을 찾을 수 없습니다."));
        if (row.getDecision() == null) {
            throw new IllegalStateException("완료되지 않은 예약 작업 판정입니다.");
        }
        return new StoredDecision(row.getInputHash(), row.getDecision(), row.getCallId(), row.getPeriod(), row.getDailyBudgetDate(),
            row.getEstimateMicros());
    }

    @Override
    public void complete(String ownerService, String operationHash, StoredDecision result) {
        if (repository.complete(ownerService, operationHash, result.inputHash(), result.decision(), result.callId(),
            result.period(), result.dailyBudgetDate(), result.estimateMicros()) != 1) {
            throw new IllegalStateException("예약 작업 판정을 확정할 수 없습니다.");
        }
    }

    @Override
    public <T> Optional<T> attempt(Supplier<T> reserve) {
        // JPA와 같은 트랜잭션 연결이다. 일 거절은 호출 엔티티 삽입 전에 발생하므로 복구할 쓰기는 벌크 DML뿐이다.
        return jdbc.execute((ConnectionCallback<Optional<T>>) connection -> {
            Savepoint savepoint = connection.setSavepoint();
            Optional<T> attempt;
            try {
                attempt = Optional.of(reserve.get());
            } catch (AiDailyBudgetExceededException rejected) {
                connection.rollback(savepoint);
                attempt = Optional.empty();
            }
            connection.releaseSavepoint(savepoint);
            return attempt;
        });
    }
}
