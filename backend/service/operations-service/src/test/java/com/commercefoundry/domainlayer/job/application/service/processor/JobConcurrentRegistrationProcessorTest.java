package com.commercefoundry.domainlayer.job.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRegistration;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class JobConcurrentRegistrationProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private static final JobRequest REQUEST = new JobRequest("SYNTHETIC_TYPE", "{}", "synthetic-key", 7L, 0, null);

    private final JobRegistrationProcessor registration = mock(JobRegistrationProcessor.class);
    private final JobConcurrentRegistrationProcessor processor = new JobConcurrentRegistrationProcessor(registration);

    private static Job active(long id) {
        return Job.register(id, REQUEST.type(), REQUEST.payloadJson(), REQUEST.dedupKey(), REQUEST.requestedByMemberId(), 0, NOW, 2);
    }

    @Test
    void returnsTheRegistrationAsIs() {
        var created = new JobRegistration(active(1L), true);
        when(registration.register(REQUEST)).thenReturn(created);

        assertThat(processor.registerOrJoinActive(REQUEST)).isSameAs(created);
        verify(registration, never()).findActiveByDedupKey(anyString(), anyString());
    }

    @Test
    void joinsTheWinnerOfAConcurrentRegistrationInANewRead() {
        when(registration.register(REQUEST)).thenThrow(new JobException(JobErrorCode.JOB_DEDUP_CONFLICT));
        when(registration.findActiveByDedupKey(REQUEST.type(), REQUEST.dedupKey())).thenReturn(Optional.of(active(2L)));

        var joined = processor.registerOrJoinActive(REQUEST);

        assertThat(joined.created()).isFalse();
        assertThat(joined.job().id()).isEqualTo(2L);
    }

    @Test
    void keepsTheConflictWhenTheWinnerAlreadyFinished() {
        var conflict = new JobException(JobErrorCode.JOB_DEDUP_CONFLICT);
        when(registration.register(REQUEST)).thenThrow(conflict);
        when(registration.findActiveByDedupKey(REQUEST.type(), REQUEST.dedupKey())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> processor.registerOrJoinActive(REQUEST)).isSameAs(conflict);
    }

    @Test
    void doesNotRetryOtherRejections() {
        var unknown = new JobException(JobErrorCode.UNKNOWN_JOB_TYPE, REQUEST.type());
        when(registration.register(any())).thenThrow(unknown);

        assertThatThrownBy(() -> processor.registerOrJoinActive(REQUEST)).isSameAs(unknown);
        verify(registration, never()).findActiveByDedupKey(anyString(), anyString());
    }
}
