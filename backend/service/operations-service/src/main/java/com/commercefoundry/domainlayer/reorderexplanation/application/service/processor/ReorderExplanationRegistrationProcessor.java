package com.commercefoundry.domainlayer.reorderexplanation.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Facts;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationRegistrationCommand;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationErrorCode;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationException;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationRegistrationPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationRegistrationSnapshotPort;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationRegistration;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ReorderExplanationRegistrationProcessor {

    private final ReorderExplanationRegistrationPort registrations;
    private final ReorderExplanationInputProcessor inputs;
    private final ObjectProvider<ReorderExplanationRegistrationSnapshotPort> snapshots;

    public Optional<Long> replay(ReorderExplanationRegistrationCommand command) {
        return registrations.find(command.key()).map(registration -> {
            if (registration.requestedByMemberId() != command.requestedByMemberId()) {
                throw new ReorderExplanationException(ReorderExplanationErrorCode.INPUT_CONFLICT);
            }
            return registration.jobId();
        });
    }

    public Facts loadSnapshot(ReorderExplanationRegistrationCommand command) {
        var source = snapshots.getIfAvailable();
        if (source == null) {
            throw new ReorderExplanationException(ReorderExplanationErrorCode.UNAVAILABLE);
        }
        return source.load(command.key());
    }

    public JobRequest prepare(ReorderExplanationRegistrationCommand command, Facts facts) {
        var preparation = new PrepareReorderExplanationInputCommand(command.key(), command.requestedByMemberId(), facts);
        var input = inputs.replay(preparation).orElseGet(() -> {
            var captured = inputs.capture(preparation);
            inputs.insert(captured);
            return captured;
        });
        return ReorderExplanationJobPayload.request(input);
    }

    public void record(ReorderExplanationRegistrationCommand command, long jobId) {
        registrations.insert(new ReorderExplanationRegistration(command.key(), command.requestedByMemberId(), jobId));
    }
}
