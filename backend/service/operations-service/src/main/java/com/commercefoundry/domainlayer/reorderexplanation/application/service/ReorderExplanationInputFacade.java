package com.commercefoundry.domainlayer.reorderexplanation.application.service;

import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.in.ReorderExplanationInputUseCase;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationInputPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationInputProcessor;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ReorderExplanationInputFacade implements ReorderExplanationInputUseCase {

    private static final int TRANSACTION_TIMEOUT_SECONDS = 5;

    private final ReorderExplanationInputProcessor processor;
    private final TransactionTemplate write;
    private final TransactionTemplate read;

    public ReorderExplanationInputFacade(ReorderExplanationInputProcessor processor, PlatformTransactionManager transactionManager) {
        this.processor = processor;
        this.write = transaction(transactionManager, false);
        this.read = transaction(transactionManager, true);
    }

    @Override
    public ReorderExplanationInput prepare(PrepareReorderExplanationInputCommand command) {
        try {
            return write.execute(status -> processor.replay(command).orElseGet(() -> {
                var input = processor.capture(command);
                processor.insert(input);
                return input;
            }));
        } catch (ReorderExplanationInputPort.DuplicateKey duplicate) {
            // 기본키 위반으로 중단된 쓰기가 롤백된 다음, 별도 트랜잭션에서 커밋된 승자를 읽는다.
            return Objects.requireNonNull(read.execute(status -> processor.replay(command))).orElseThrow(() -> duplicate);
        }
    }

    private static TransactionTemplate transaction(PlatformTransactionManager transactionManager, boolean readOnly) {
        var transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(TRANSACTION_TIMEOUT_SECONDS);
        transaction.setReadOnly(readOnly);
        return transaction;
    }
}
