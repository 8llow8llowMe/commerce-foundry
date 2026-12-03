package com.commercefoundry.domainlayer.migration.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobRegistration;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.presenter.Cafe24PreflightPresenter;
import com.commercefoundry.domainlayer.migration.adapter.out.file.CsvMigrationSourceReader;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24PreflightRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24PreflightSourcePort;
import com.commercefoundry.domainlayer.migration.application.service.Cafe24PreflightAdminFacade;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24PreflightEncoding;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class Cafe24PreflightJobFlowTest {

    private static final Instant NOW = Instant.parse("2026-12-03T03:00:00Z");
    private static final UUID SOURCE_ID = sourceIdAt(NOW.minus(1, ChronoUnit.HOURS));
    private static final long MEMBER_ID = 12L;
    private static final String KEY = "repeat-migration-request";
    private static final String ETAG = "\"immutable-etag\"";
    private static final int MAX_BYTES = 1024 * 1024;
    private static final String TYPE = Cafe24ProductPreflightJobProcessor.TYPE;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Cafe24PreflightSourcePort storage = mock(Cafe24PreflightSourcePort.class);
    private final JobRegistrationProcessor jobs = mock(JobRegistrationProcessor.class);
    private final Cafe24PreflightInputProcessor input = new Cafe24PreflightInputProcessor(storage, Clock.fixed(NOW, ZoneOffset.UTC));
    private final Cafe24PreflightRegistrationProcessor registration = new Cafe24PreflightRegistrationProcessor(input, JSON);
    private final Cafe24PreflightAdminFacade facade = new Cafe24PreflightAdminFacade(registration, jobs, new Cafe24PreflightPresenter());
    private final Cafe24ProductPreflightJobProcessor handler =
        new Cafe24ProductPreflightJobProcessor(input, new Cafe24ProductPreflightProcessor(new CsvMigrationSourceReader()), JSON);

    @Test
    void snapshotsMetadataWithoutReadingTheBodyAtRegistration() {
        given(storage.head(MEMBER_ID, SOURCE_ID)).willReturn(Optional.of(new Cafe24PreflightSourcePort.Metadata(MAX_BYTES, ETAG)));
        given(jobs.register(any(JobRequest.class))).willAnswer(call -> new JobRegistration(job(call.getArgument(0)), true));

        assertThat(facade.register(command(SOURCE_ID, Cafe24PreflightEncoding.MS949)).jobId()).isEqualTo("42");

        var captured = ArgumentCaptor.forClass(JobRequest.class);
        verify(jobs).register(captured.capture());
        var request = captured.getValue();
        assertThat(request.requestedByMemberId()).isEqualTo(MEMBER_ID);
        assertThat(request.dedupKey()).matches("cafe24-product-preflight:12:[0-9a-f]{64}").doesNotContain(KEY);
        assertThat(JSON.readValue(request.payloadJson(), Cafe24PreflightJobPayload.class))
            .isEqualTo(new Cafe24PreflightJobPayload(MEMBER_ID, SOURCE_ID, Cafe24PreflightEncoding.MS949, MAX_BYTES, ETAG));
        verify(storage).head(MEMBER_ID, SOURCE_ID);
    }

    @Test
    void replaysActiveRequestWithoutLookingAtStorageAndRejectsKeyReuse() {
        given(jobs.findActiveByDedupKey(eq(TYPE), anyString())).willReturn(Optional.of(activeJob(Cafe24PreflightEncoding.UTF_8)));

        assertThat(facade.register(command(SOURCE_ID, Cafe24PreflightEncoding.UTF_8)).jobId()).isEqualTo("42");
        assertThatThrownBy(() -> facade.register(command(SOURCE_ID, Cafe24PreflightEncoding.MS949)))
            .isInstanceOfSatisfying(MigrationException.class, error -> assertThat(error.getErrorCode()).isEqualTo(MigrationErrorCode.REQUEST_KEY_CONFLICT));
        verify(storage, times(2)).requireConfigured();
        verifyNoMoreInteractions(storage);
    }

    @Test
    void refusesRegistrationWithoutConfiguredPrefixBeforeLookingUpActiveJobs() {
        willThrow(new MigrationException(MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE)).given(storage).requireConfigured();

        assertInvalidSource(SOURCE_ID, MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE);

        verify(storage).requireConfigured();
        verifyNoMoreInteractions(storage);
        verifyNoInteractions(jobs);
    }

    @Test
    void rereadsTheWinnerAfterConcurrentRegistrationFails() {
        given(jobs.findActiveByDedupKey(eq(TYPE), anyString()))
            .willReturn(Optional.empty(), Optional.of(activeJob(Cafe24PreflightEncoding.UTF_8)));
        given(storage.head(MEMBER_ID, SOURCE_ID)).willReturn(Optional.of(new Cafe24PreflightSourcePort.Metadata(5, ETAG)));
        given(jobs.register(any(JobRequest.class))).willThrow(new IllegalStateException("동시 등록 충돌"));

        assertThat(facade.register(command(SOURCE_ID, Cafe24PreflightEncoding.UTF_8)).jobId()).isEqualTo("42");
    }

    @Test
    void lookupFailureUsesTheFixedRegistrationError() {
        given(jobs.findActiveByDedupKey(eq(TYPE), anyString())).willThrow(new IllegalStateException("synthetic database detail"));
        assertInvalidSource(SOURCE_ID, MigrationErrorCode.REGISTER_UNAVAILABLE);
        verify(storage).requireConfigured();
        verifyNoMoreInteractions(storage);
    }

    @Test
    void winnerLookupFailureUsesTheFixedRegistrationError() {
        given(jobs.findActiveByDedupKey(eq(TYPE), anyString())).willReturn(Optional.empty())
            .willThrow(new IllegalStateException("synthetic database detail"));
        given(storage.head(MEMBER_ID, SOURCE_ID)).willReturn(Optional.of(new Cafe24PreflightSourcePort.Metadata(5, ETAG)));
        given(jobs.register(any(JobRequest.class))).willThrow(new IllegalStateException("synthetic race"));
        assertInvalidSource(SOURCE_ID, MigrationErrorCode.REGISTER_UNAVAILABLE);
    }

    @Test
    void checksVersionFutureAndExactExpiryBeforeInspectingTheSource() {
        assertInvalidSource(UUID.fromString("018f02ec-2f00-4000-8000-000000000001"), MigrationErrorCode.SOURCE_ID_INVALID);
        assertInvalidSource(sourceIdAt(NOW.plusMillis(1)), MigrationErrorCode.SOURCE_ID_INVALID);
        assertInvalidSource(sourceIdAt(NOW.minus(24, ChronoUnit.HOURS)), MigrationErrorCode.SOURCE_EXPIRED);
        verifyNoInteractions(storage, jobs);
    }

    @Test
    void rejectsOversizeAndWildcardTagsBeforeRegistering() {
        given(storage.head(MEMBER_ID, SOURCE_ID)).willReturn(Optional.of(new Cafe24PreflightSourcePort.Metadata(MAX_BYTES + 1L, ETAG)));
        assertInvalidSource(SOURCE_ID, MigrationErrorCode.SOURCE_SIZE_INVALID);

        given(storage.head(MEMBER_ID, SOURCE_ID)).willReturn(Optional.of(new Cafe24PreflightSourcePort.Metadata(80, "*")));
        assertInvalidSource(SOURCE_ID, MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE);
    }

    @Test
    void storesOnlyASanitizedAttachmentAndUsesThePinnedTag() {
        byte[] csv = """
            productCode,name,salePrice,listPrice,weight,hsCode
            synthetic-key,합성 상품,합성 가격 오류,,,
            """.getBytes(StandardCharsets.UTF_8);
        given(storage.read(MEMBER_ID, SOURCE_ID, MAX_BYTES, ETAG)).willReturn(csv);
        JobExecution execution = execution(SOURCE_ID, csv.length);

        var outcome = handler.execute(execution);

        assertThat(outcome.resultJson()).isNull();
        assertThat(outcome.file().sensitive()).isTrue();
        assertThat(outcome.file().fileName()).isEqualTo("cafe24-product-preflight.json");
        assertThat(outcome.file().contentType()).isEqualTo("application/json");
        String data = new String(outcome.file().bytes(), StandardCharsets.UTF_8);
        assertThat(data).contains("\"inspectedRows\":1", "\"rejectedRows\":1", "\"rowNumber\":1", "\"field\":\"salePrice\"", "PRICE_INVALID")
            .doesNotContain("synthetic-key", "합성 상품", "합성 가격 오류", SOURCE_ID.toString(), "immutable-etag");
        verify(execution).checkpoint(10, "비공개 입력 확인 중");
        verify(execution).checkpoint(90, "검증 결과 만드는 중");
    }

    @Test
    void workerRechecksExpiryAndRejectsAChangedLengthOrTag() {
        assertJobError(execution(sourceIdAt(NOW.minus(24, ChronoUnit.HOURS)), 5), MigrationErrorCode.SOURCE_EXPIRED);
        verifyNoInteractions(storage);
        given(storage.read(MEMBER_ID, SOURCE_ID, MAX_BYTES, ETAG)).willReturn(new byte[4]);
        assertJobError(execution(SOURCE_ID, 5), MigrationErrorCode.SOURCE_CHANGED);

        given(storage.read(MEMBER_ID, SOURCE_ID, MAX_BYTES, ETAG)).willThrow(new MigrationException(MigrationErrorCode.SOURCE_CHANGED));
        assertJobError(execution(SOURCE_ID, 5), MigrationErrorCode.SOURCE_CHANGED);
    }

    @Test
    void workerRejectsMalformedEncodingWithoutPreservingTheCause() {
        byte[] validPrefix = "productCode,name,salePrice\nSYNTHETIC_KEY,".getBytes(StandardCharsets.UTF_8);
        byte[] csv = Arrays.copyOf(validPrefix, validPrefix.length + 1);
        csv[validPrefix.length] = (byte) 0xc3;
        given(storage.read(MEMBER_ID, SOURCE_ID, MAX_BYTES, ETAG)).willReturn(csv);

        assertJobError(execution(SOURCE_ID, csv.length), MigrationErrorCode.SOURCE_UNREADABLE);
    }

    private void assertInvalidSource(UUID sourceId, MigrationErrorCode code) {
        assertThatThrownBy(() -> facade.register(command(sourceId, Cafe24PreflightEncoding.UTF_8)))
            .isInstanceOfSatisfying(MigrationException.class, error -> assertThat(error.getErrorCode()).isEqualTo(code));
    }

    private void assertJobError(JobExecution execution, MigrationErrorCode code) {
        assertThatThrownBy(() -> handler.execute(execution))
            .isInstanceOfSatisfying(JobExecutionException.class, error -> {
                assertThat(error.getErrorCode()).isEqualTo(code.getCode());
                assertThat(error.getMessage()).isEqualTo(code.getMessage());
                assertThat(error.getCause()).isNull();
            });
    }

    private static Cafe24PreflightRegisterCommand command(UUID sourceId, Cafe24PreflightEncoding encoding) {
        return new Cafe24PreflightRegisterCommand(MEMBER_ID, KEY, sourceId.toString(), encoding);
    }

    private Job activeJob(Cafe24PreflightEncoding encoding) {
        var payload = new Cafe24PreflightJobPayload(MEMBER_ID, SOURCE_ID, encoding, 5, ETAG);
        return job(new JobRequest(TYPE, JSON.writeValueAsString(payload), registration.deduplicationKey(MEMBER_ID, KEY), MEMBER_ID, 0, null));
    }

    private static Job job(JobRequest request) {
        return Job.register(42L, request.type(), request.payloadJson(), request.dedupKey(), request.requestedByMemberId(), 0, NOW, 3);
    }

    private static JobExecution execution(UUID sourceId, long bytes) {
        JobExecution execution = mock(JobExecution.class);
        given(execution.payloadJson()).willReturn(JSON.writeValueAsString(
            new Cafe24PreflightJobPayload(MEMBER_ID, sourceId, Cafe24PreflightEncoding.UTF_8, bytes, ETAG)));
        return execution;
    }

    private static UUID sourceIdAt(Instant instant) {
        return new UUID((instant.toEpochMilli() << 16) | 0x7000L, Long.MIN_VALUE | 1L);
    }
}
