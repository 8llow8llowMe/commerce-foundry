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
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Approval;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.ImageMapping;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Mappings;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24PreflightEncoding;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class Cafe24PreflightJobFlowTest {

    private static final Instant NOW = Instant.parse("2026-12-03T03:00:00Z");
    private static final UUID SOURCE_ID = sourceIdAt(NOW.minus(1, ChronoUnit.HOURS));
    private static final UUID SKU_ID = sourceIdAt(NOW.minus(2, ChronoUnit.HOURS));
    private static final String SKU_ETAG = "\"synthetic-sku-version\"";
    private static final byte[] PRODUCT_CSV = "productCode,name,salePrice\nSYNTHETIC_CODE,합성상품,42000\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SKU_CSV = ("productCode,skuCode,색상,크기,priceDelta,saleStatus\n"
        + "SYNTHETIC_CODE,SYNTHETIC_SKU,합성색상,합성크기,100,ON_SALE\n").getBytes(StandardCharsets.UTF_8);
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
    private final Cafe24ProductPreflightProcessor preflight = new Cafe24ProductPreflightProcessor(new CsvMigrationSourceReader());
    private final Cafe24ProductPreflightJobProcessor handler = new Cafe24ProductPreflightJobProcessor(input, preflight, JSON);
    private final Cafe24ValidatedImportPlanProcessor planner = new Cafe24ValidatedImportPlanProcessor(input, preflight);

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
    void snapshotsBothRolesWithoutReadingCsvOrLeavingALegacySourceId() {
        givenPairHeads();
        given(jobs.register(any(JobRequest.class))).willAnswer(call -> new JobRegistration(job(call.getArgument(0)), true));

        assertThat(facade.register(pairedCommand(SOURCE_ID, SKU_ID)).jobId()).isEqualTo("42");

        var captured = ArgumentCaptor.forClass(JobRequest.class);
        verify(jobs).register(captured.capture());
        var request = captured.getValue();
        var payload = Cafe24PreflightJobPayload.read(JSON, request.payloadJson());
        assertThat(request.requestedByMemberId()).isEqualTo(MEMBER_ID);
        assertThat(JSON.readTree(request.payloadJson()).has("sourceId")).isFalse();
        assertThat(payload.manifest().version()).isEqualTo(1);
        assertThat(payload.product()).isEqualTo(new Cafe24PreflightJobPayload.Snapshot(SOURCE_ID, (long) PRODUCT_CSV.length, ETAG));
        assertThat(payload.sku()).isEqualTo(new Cafe24PreflightJobPayload.Snapshot(SKU_ID, (long) SKU_CSV.length, SKU_ETAG));
        verify(storage).requireConfigured();
        verify(storage).head(MEMBER_ID, SOURCE_ID);
        verify(storage).head(MEMBER_ID, SKU_ID);
        verifyNoMoreInteractions(storage);
    }

    @Test
    void activeReplayMatchesBothRolesAndInputShapeWithoutResolvingNewVersions() {
        given(jobs.findActiveByDedupKey(eq(TYPE), anyString())).willReturn(Optional.of(job(request(pairedPayload(ETAG, SKU_ETAG)))));

        assertThat(facade.register(pairedCommand(SOURCE_ID, SKU_ID)).jobId()).isEqualTo("42");
        assertRegistrationError(pairedCommand(SOURCE_ID, sourceIdAt(NOW.minusMillis(2))), MigrationErrorCode.REQUEST_KEY_CONFLICT);
        assertRegistrationError(pairedCommand(SKU_ID, SOURCE_ID), MigrationErrorCode.REQUEST_KEY_CONFLICT);
        assertRegistrationError(command(SOURCE_ID, Cafe24PreflightEncoding.UTF_8), MigrationErrorCode.REQUEST_KEY_CONFLICT);
        assertRegistrationError(new Cafe24PreflightRegisterCommand(MEMBER_ID, KEY, null, Cafe24PreflightEncoding.MS949,
            new Cafe24PreflightRegisterCommand.Files(SOURCE_ID.toString(), SKU_ID.toString())), MigrationErrorCode.REQUEST_KEY_CONFLICT);
        verify(storage, times(5)).requireConfigured();
        verifyNoMoreInteractions(storage);
    }

    @Test
    void successorOfARegistrationRaceCannotSubstituteAChangedSkuVersion() {
        givenPairHeads();
        given(jobs.register(any(JobRequest.class))).willReturn(new JobRegistration(job(request(pairedPayload(ETAG, "\"other-etag\""))), false));

        assertRegistrationError(pairedCommand(SOURCE_ID, SKU_ID), MigrationErrorCode.REQUEST_KEY_CONFLICT);
    }

    @Test
    void invalidSecondSourceCannotRegisterOrReadBodies() {
        assertRegistrationError(pairedCommand(SOURCE_ID, SOURCE_ID), MigrationErrorCode.SOURCE_ID_INVALID);
        assertRegistrationError(pairedCommand(SOURCE_ID, sourceIdAt(NOW.minus(24, ChronoUnit.HOURS))), MigrationErrorCode.SOURCE_EXPIRED);
        assertRegistrationError(pairedCommand(SOURCE_ID, sourceIdAt(NOW.plusMillis(1))), MigrationErrorCode.SOURCE_ID_INVALID);
        verifyNoInteractions(storage, jobs);

        given(storage.head(MEMBER_ID, SOURCE_ID)).willReturn(Optional.of(new Cafe24PreflightSourcePort.Metadata(PRODUCT_CSV.length, ETAG)));
        assertRegistrationError(pairedCommand(SOURCE_ID, SKU_ID), MigrationErrorCode.SOURCE_NOT_FOUND);
        verify(storage).requireConfigured();
        verify(storage).head(MEMBER_ID, SOURCE_ID);
        verify(storage).head(MEMBER_ID, SKU_ID);
        verifyNoMoreInteractions(storage);
        verify(jobs).findActiveByDedupKey(eq(TYPE), anyString());
        verifyNoMoreInteractions(jobs);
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
    void workerReconcilesMixedRowCountsAndReturnsTheSamePrivateReportOnRerun() {
        byte[] products = """
            productCode,name,salePrice,weight,hsCode
            CASE_OK,"합성, 정상",42000,,

            CASE_WARN,합성 경고,42000,0,invalid-hs
            CASE_REJECTED,,invalid-price,,
            CASE_PARTIAL,합성 옵션 오류,42000,,
            CASE_NO_SKU,합성 품목 누락,42000,,
            """.getBytes(StandardCharsets.UTF_8);
        byte[] skus = """
            productCode,skuCode,색상,크기,priceDelta,saleStatus
            CASE_OK,SKU_OK,파랑,소형,0,ON_SALE
            CASE_WARN,SKU_WARN_1,파랑,소형,0,ON_SALE

            CASE_WARN,SKU_WARN_2,빨강,소형,100,STOP_SELLING
            CASE_REJECTED,SKU_REJECTED,파랑,소형,0,ON_SALE
            CASE_PARTIAL,SKU_VALID,파랑,소형,0,ON_SALE
            CASE_PARTIAL,,빨강,소형,invalid-delta,invalid-status
            CASE_ORPHAN,SKU_ORPHAN,파랑,소형,0,ON_SALE
            """.getBytes(StandardCharsets.UTF_8);
        given(storage.read(MEMBER_ID, SOURCE_ID, MAX_BYTES, ETAG)).willReturn(products);
        given(storage.read(MEMBER_ID, SKU_ID, MAX_BYTES, SKU_ETAG))
            .willThrow(new MigrationException(MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE)).willReturn(skus);
        var payload = Cafe24PreflightJobPayload.paired(MEMBER_ID, Cafe24PreflightEncoding.UTF_8,
            new Cafe24PreflightJobPayload.Snapshot(SOURCE_ID, (long) products.length, ETAG),
            new Cafe24PreflightJobPayload.Snapshot(SKU_ID, (long) skus.length, SKU_ETAG));
        String payloadJson = request(payload).payloadJson();

        assertJobError(execution(payloadJson), MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE);
        var result = handler.execute(execution(payloadJson));

        assertThat(result.resultJson()).isNull();
        assertThat(result.file().sensitive()).isTrue();
        assertThat(result.file().fileName()).isEqualTo("cafe24-product-preflight.json");
        assertThat(result.file().contentType()).isEqualTo("application/json");
        assertThat(JSON.readTree(result.file().bytes())).isEqualTo(JSON.readTree("""
            {
              "products": {
                "inspectedRows": 5, "acceptedRows": 4, "rejectedRows": 1,
                "issueCounts": {"WEIGHT_INVALID": 1, "HS_CODE_INVALID": 1, "NAME_REQUIRED": 1, "PRICE_INVALID": 1},
                "issues": [
                  {"rowNumber": 2, "field": "weightGrams", "code": "WEIGHT_INVALID"},
                  {"rowNumber": 2, "field": "hsCode", "code": "HS_CODE_INVALID"},
                  {"rowNumber": 3, "field": "name", "code": "NAME_REQUIRED"},
                  {"rowNumber": 3, "field": "salePrice", "code": "PRICE_INVALID"}
                ]
              },
              "options": {
                "inspectedSkuRows": 7, "normalizedProducts": 2, "normalizedSkus": 3,
                "issueCounts": {
                  "OPTION_PRODUCT_REJECTED": 1, "OPTION_PRODUCT_NOT_FOUND": 1,
                  "OPTION_SKU_KEY_REQUIRED": 1, "OPTION_STATUS_INVALID": 1,
                  "OPTION_PRICE_INVALID": 1, "OPTION_SKU_MISSING": 1
                },
                "issues": [
                  {"sourceFile": "SKU", "rowNumber": 4, "field": "sourceKey", "code": "OPTION_PRODUCT_REJECTED"},
                  {"sourceFile": "SKU", "rowNumber": 7, "field": "sourceKey", "code": "OPTION_PRODUCT_NOT_FOUND"},
                  {"sourceFile": "SKU", "rowNumber": 6, "field": "skuKey", "code": "OPTION_SKU_KEY_REQUIRED"},
                  {"sourceFile": "SKU", "rowNumber": 6, "field": "saleStatus", "code": "OPTION_STATUS_INVALID"},
                  {"sourceFile": "SKU", "rowNumber": 6, "field": "priceDelta", "code": "OPTION_PRICE_INVALID"},
                  {"sourceFile": "PRODUCT", "rowNumber": 5, "field": "skus", "code": "OPTION_SKU_MISSING"}
                ]
              }
            }
            """));
        assertThat(handler.execute(execution(payloadJson)).file().bytes()).isEqualTo(result.file().bytes());
        verify(storage, times(3)).read(MEMBER_ID, SOURCE_ID, MAX_BYTES, ETAG);
        verify(storage, times(3)).read(MEMBER_ID, SKU_ID, MAX_BYTES, SKU_ETAG);
        verifyNoMoreInteractions(storage);
    }

    @Test
    void keepsCollidingRowEvidenceSeparateAndRejectsThePlanForTheSameApprovedCsv() {
        byte[] products = """
            productCode,name,salePrice,listPrice
            SYN-READY,합성 정상 상품,39000,
            SYN-HOLD,합성 정가 보류,42000,43000

            ,합성 키 누락 상품,40000,
            SYN-BAD-SKU,합성 옵션 보류,42000,
            """.getBytes(StandardCharsets.UTF_8);
        byte[] skus = """
            productCode,skuCode,색상,크기,priceDelta,saleStatus
            SYN-BAD-SKU,SKU-VALID-SIBLING,합성 파랑,소,0,ON_SALE
            SYN-BAD-SKU,SKU-BAD-DELTA,합성 빨강,소,synthetic-invalid-delta,ON_SALE
            ,SKU-MISSING-PRODUCT,합성 검정,소,0,ON_SALE
            SYN-HOLD,SKU-PRICE-TIE,합성 파랑,중,1000,ON_SALE
            SYN-READY,SKU-READY,합성 파랑,대,0,ON_SALE
            """.getBytes(StandardCharsets.UTF_8);
        given(storage.read(MEMBER_ID, SOURCE_ID, MAX_BYTES, ETAG)).willReturn(products);
        given(storage.read(MEMBER_ID, SKU_ID, MAX_BYTES, SKU_ETAG)).willReturn(skus);
        var payload = Cafe24PreflightJobPayload.paired(MEMBER_ID, Cafe24PreflightEncoding.UTF_8,
            new Cafe24PreflightJobPayload.Snapshot(SOURCE_ID, (long) products.length, ETAG),
            new Cafe24PreflightJobPayload.Snapshot(SKU_ID, (long) skus.length, SKU_ETAG));

        var file = handler.execute(execution(request(payload).payloadJson())).file();
        var report = JSON.readTree(file.bytes());
        assertThat(report.at("/products/issues")).isEqualTo(JSON.readTree("""
            [{"rowNumber":3,"field":"sourceKey","code":"SOURCE_KEY_REQUIRED"}]
            """));
        assertThat(report.at("/options/issues")).isEqualTo(JSON.readTree("""
            [
              {"sourceFile":"SKU","rowNumber":3,"field":"sourceKey","code":"SOURCE_KEY_REQUIRED"},
              {"sourceFile":"PRODUCT","rowNumber":2,"field":"listPrice","code":"OPTION_LIST_PRICE_CONFLICT"},
              {"sourceFile":"SKU","rowNumber":2,"field":"priceDelta","code":"OPTION_PRICE_INVALID"}
            ]
            """));
        assertThat(new String(file.bytes(), StandardCharsets.UTF_8))
            .doesNotContain("SYN-READY", "SYN-HOLD", "SYN-BAD-SKU", "SKU-VALID-SIBLING", "SKU-BAD-DELTA",
                "SKU-MISSING-PRODUCT", "SKU-PRICE-TIE", "SKU-READY", "합성", "synthetic-invalid-delta",
                SOURCE_ID.toString(), SKU_ID.toString(), "immutable-etag", "synthetic-sku-version");

        var noImages = new ImageMapping(Set.of(), Map.of());
        var mappings = new Mappings(1, 1, Map.of("SYN-READY", "SYN-CATEGORY", "SYN-HOLD", "SYN-CATEGORY",
            "SYN-BAD-SKU", "SYN-CATEGORY"), Map.of("SYN-CATEGORY", 42L),
            Map.of("SYN-READY", noImages, "SYN-HOLD", noImages, "SYN-BAD-SKU", noImages));
        var approval = new Approval(planner.sourceRevision(payload, products, skus), mappings);

        assertThatThrownBy(() -> planner.assemble(approval, payload, products, skus, mappings))
            .isInstanceOfSatisfying(MigrationException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(MigrationErrorCode.IMPORT_PLAN_REJECTED);
                assertThat(failure.getMessage()).isEqualTo(MigrationErrorCode.IMPORT_PLAN_REJECTED.getMessage());
                assertThat(failure.getCause()).isNull();
            });
        verify(storage).read(MEMBER_ID, SOURCE_ID, MAX_BYTES, ETAG);
        verify(storage).read(MEMBER_ID, SKU_ID, MAX_BYTES, SKU_ETAG);
        verifyNoMoreInteractions(storage);
    }

    @Test
    void workerRejectsChangedOrMalformedSecondFileWithoutAResult() {
        given(storage.read(MEMBER_ID, SOURCE_ID, MAX_BYTES, ETAG)).willReturn(PRODUCT_CSV);
        given(storage.read(MEMBER_ID, SKU_ID, MAX_BYTES, SKU_ETAG))
            .willThrow(new MigrationException(MigrationErrorCode.SOURCE_CHANGED), new MigrationException(MigrationErrorCode.SOURCE_STORAGE_REJECTED))
            .willReturn(new byte[SKU_CSV.length - 1], "x".repeat(SKU_CSV.length).getBytes(StandardCharsets.UTF_8));
        var execution = execution(request(pairedPayload(ETAG, SKU_ETAG)).payloadJson());

        assertJobError(execution, MigrationErrorCode.SOURCE_CHANGED);
        assertJobError(execution, MigrationErrorCode.SOURCE_STORAGE_REJECTED);
        assertJobError(execution, MigrationErrorCode.SOURCE_CHANGED);
        assertJobError(execution, MigrationErrorCode.SOURCE_COLUMN_MISSING);
    }

    @ParameterizedTest
    @ValueSource(strings = {"색상", "크기"})
    void manifestRequiresBothOptionHeaders(String onlyOptionHeader) {
        var execution = pairedExecutionWithSku("""
            productCode,skuCode,%s,priceDelta,saleStatus
            SYNTHETIC_CODE,SYNTHETIC_SKU,합성옵션,100,ON_SALE
            """.formatted(onlyOptionHeader));

        assertJobError(execution, MigrationErrorCode.SOURCE_COLUMN_MISSING);
    }

    @Test
    void manifestReportsBlankOptionValuesInsteadOfAcceptingAnOptionlessSku() {
        var execution = pairedExecutionWithSku("""
            productCode,skuCode,색상,크기,priceDelta,saleStatus
            SYNTHETIC_CODE,SYNTHETIC_SKU, , ,100,ON_SALE
            """);

        var report = JSON.readTree(handler.execute(execution).file().bytes());

        assertThat(report.at("/products/acceptedRows").asInt()).isEqualTo(1);
        assertThat(report.at("/options/normalizedSkus").asInt()).isZero();
        assertThat(report.at("/options/issues").size()).isEqualTo(1);
        assertThat(report.at("/options/issues/0/sourceFile").asString()).isEqualTo("SKU");
        assertThat(report.at("/options/issues/0/rowNumber").asInt()).isEqualTo(1);
        assertThat(report.at("/options/issues/0/code").asString()).isEqualTo("OPTION_COMBINATION_INVALID");
    }

    @Test
    void workerDoesNotTreatExtraProductColumnsAsCategoryMappings() {
        byte[] productCsv = """
            productCode,name,salePrice,categoryCode,categoryId
            SYN-P1,합성 상품 A,42000,SYN-D8-REPEATED,990000000001
            SYN-P2,합성 상품 B,42000,SYN-D8-UNMAPPED
            SYN-P3,합성 상품 C,42000,SYN-D8-REPEATED,990000000002
            SYN-P4,합성 상품 D,42000,SYN-D8-BLANK," "
            SYN-P5,합성 상품 E,합성 가격 오류,SYN-D8-BAD-PRICE,990000000003
            """.getBytes(StandardCharsets.UTF_8);
        byte[] skuCsv = """
            productCode,skuCode,색상,크기,priceDelta,saleStatus
            SYN-P1,SYN-S1,합성색상,합성크기,0,ON_SALE
            SYN-P2,SYN-S2,합성색상,합성크기,0,ON_SALE
            SYN-P3,SYN-S3,합성색상,합성크기,0,ON_SALE
            SYN-P4,SYN-S4,합성색상,합성크기,0,ON_SALE
            """.getBytes(StandardCharsets.UTF_8);
        given(storage.read(MEMBER_ID, SOURCE_ID, MAX_BYTES, ETAG)).willReturn(productCsv);
        given(storage.read(MEMBER_ID, SKU_ID, MAX_BYTES, SKU_ETAG)).willReturn(skuCsv);
        var payload = Cafe24PreflightJobPayload.paired(MEMBER_ID, Cafe24PreflightEncoding.UTF_8,
            new Cafe24PreflightJobPayload.Snapshot(SOURCE_ID, (long) productCsv.length, ETAG),
            new Cafe24PreflightJobPayload.Snapshot(SKU_ID, (long) skuCsv.length, SKU_ETAG));

        var outcome = handler.execute(execution(request(payload).payloadJson()));

        assertThat(outcome.resultJson()).isNull();
        assertThat(outcome.file().sensitive()).isTrue();
        var output = new String(outcome.file().bytes(), StandardCharsets.UTF_8);
        var report = JSON.readTree(output);
        assertThat(report.at("/products/inspectedRows").asInt()).isEqualTo(5);
        assertThat(report.at("/products/acceptedRows").asInt()).isEqualTo(4);
        assertThat(report.at("/products/rejectedRows").asInt()).isEqualTo(1);
        assertThat(report.at("/products/issues").size()).isEqualTo(1);
        assertThat(report.at("/products/issues/0/rowNumber").asInt()).isEqualTo(5);
        assertThat(report.at("/products/issues/0/field").asString()).isEqualTo("salePrice");
        assertThat(report.at("/products/issues/0/code").asString()).isEqualTo("PRICE_INVALID");
        assertThat(report.at("/options/normalizedProducts").asInt()).isEqualTo(4);
        assertThat(report.at("/options/normalizedSkus").asInt()).isEqualTo(4);
        assertThat(report.at("/options/issues").size()).isZero();
        assertThat(output).doesNotContain("categoryCode", "categoryId", "SYN-D8-", "990000000001", "990000000002", "990000000003",
            "SYN-P", "SYN-S", "합성 상품", "합성 가격 오류");
    }

    @Test
    void workerRejectsDuplicateExtraCategoryHeadersAsAnUnreadableCsv() {
        byte[] csv = """
            productCode,name,salePrice,categoryCode,categoryCode
            SYN-P1,합성 상품,42000,SYN-D8-FIRST,SYN-D8-SECOND
            """.getBytes(StandardCharsets.UTF_8);
        given(storage.read(MEMBER_ID, SOURCE_ID, MAX_BYTES, ETAG)).willReturn(csv);

        assertJobError(execution(SOURCE_ID, csv.length), MigrationErrorCode.SOURCE_UNREADABLE);
    }

    @Test
    void workerRejectsAnExtraCategoryMappingRoleBeforeStorageOrReport() {
        var payload = JSON.readTree(request(pairedPayload(ETAG, SKU_ETAG)).payloadJson());
        var manifest = (ObjectNode) payload.get("manifest");
        var categorySnapshot = new Cafe24PreflightJobPayload.Snapshot(sourceIdAt(NOW.minus(3, ChronoUnit.HOURS)),
            128L, "\"synthetic-category-version\"");
        manifest.set("categoryMapping", JSON.valueToTree(categorySnapshot));
        var execution = execution(JSON.writeValueAsString(payload));

        assertJobError(execution, MigrationErrorCode.REGISTER_UNAVAILABLE);

        verifyNoInteractions(storage);
    }

    @Test
    void workerValidatesBothManifestEntriesBeforeAnyRead() {
        String payload = request(pairedPayload(ETAG, SKU_ETAG)).payloadJson();
        assertJobError(execution(payload.replace("\"version\":1", "\"version\":2")), MigrationErrorCode.REGISTER_UNAVAILABLE);
        assertJobError(execution(payload.replace("\"version\":1", "\"version\":1.5")), MigrationErrorCode.REGISTER_UNAVAILABLE);
        assertJobError(execution(payload.replace("\"sku\":{", "\"unexpectedSku\":{")), MigrationErrorCode.REGISTER_UNAVAILABLE);
        assertJobError(execution(payload.replace(SKU_ID.toString(), sourceIdAt(NOW.minus(24, ChronoUnit.HOURS)).toString())),
            MigrationErrorCode.SOURCE_EXPIRED);
        assertJobError(execution(payload.replace("synthetic-sku-version", "")), MigrationErrorCode.REGISTER_UNAVAILABLE);
        verifyNoInteractions(storage);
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
        assertRegistrationError(command(sourceId, Cafe24PreflightEncoding.UTF_8), code);
    }

    private void assertRegistrationError(Cafe24PreflightRegisterCommand command, MigrationErrorCode code) {
        assertThatThrownBy(() -> facade.register(command))
            .isInstanceOfSatisfying(MigrationException.class, error -> assertThat(error.getErrorCode()).isEqualTo(code));
    }

    private void assertJobError(JobExecution execution, MigrationErrorCode code) {
        assertThatThrownBy(() -> handler.execute(execution))
            .isInstanceOfSatisfying(JobExecutionException.class, error -> {
                assertThat(error.getErrorCode()).isEqualTo(code.getCode());
                assertThat(error.getMessage()).isEqualTo(code.getMessage());
                assertThat(error.isRetryable()).isEqualTo(code == MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE);
                assertThat(error.getCause()).isNull();
            });
    }

    private static Cafe24PreflightRegisterCommand command(UUID sourceId, Cafe24PreflightEncoding encoding) {
        return new Cafe24PreflightRegisterCommand(MEMBER_ID, KEY, sourceId.toString(), encoding);
    }

    private static Cafe24PreflightRegisterCommand pairedCommand(UUID product, UUID sku) {
        return new Cafe24PreflightRegisterCommand(MEMBER_ID, KEY, null, Cafe24PreflightEncoding.UTF_8,
            new Cafe24PreflightRegisterCommand.Files(product.toString(), sku.toString()));
    }

    private void givenPairHeads() {
        given(storage.head(MEMBER_ID, SOURCE_ID)).willReturn(Optional.of(new Cafe24PreflightSourcePort.Metadata(PRODUCT_CSV.length, ETAG)));
        given(storage.head(MEMBER_ID, SKU_ID)).willReturn(Optional.of(new Cafe24PreflightSourcePort.Metadata(SKU_CSV.length, SKU_ETAG)));
    }

    private JobExecution pairedExecutionWithSku(String skuCsv) {
        byte[] skuBytes = skuCsv.getBytes(StandardCharsets.UTF_8);
        given(storage.read(MEMBER_ID, SOURCE_ID, MAX_BYTES, ETAG)).willReturn(PRODUCT_CSV);
        given(storage.read(MEMBER_ID, SKU_ID, MAX_BYTES, SKU_ETAG)).willReturn(skuBytes);
        var payload = Cafe24PreflightJobPayload.paired(MEMBER_ID, Cafe24PreflightEncoding.UTF_8,
            new Cafe24PreflightJobPayload.Snapshot(SOURCE_ID, (long) PRODUCT_CSV.length, ETAG),
            new Cafe24PreflightJobPayload.Snapshot(SKU_ID, (long) skuBytes.length, SKU_ETAG));
        return execution(request(payload).payloadJson());
    }

    private static Cafe24PreflightJobPayload pairedPayload(String productTag, String skuTag) {
        return Cafe24PreflightJobPayload.paired(MEMBER_ID, Cafe24PreflightEncoding.UTF_8,
            new Cafe24PreflightJobPayload.Snapshot(SOURCE_ID, (long) PRODUCT_CSV.length, productTag),
            new Cafe24PreflightJobPayload.Snapshot(SKU_ID, (long) SKU_CSV.length, skuTag));
    }

    private JobRequest request(Cafe24PreflightJobPayload payload) {
        return new JobRequest(TYPE, JSON.writeValueAsString(payload), registration.deduplicationKey(MEMBER_ID, KEY), MEMBER_ID, 0, null);
    }

    private Job activeJob(Cafe24PreflightEncoding encoding) {
        var payload = new Cafe24PreflightJobPayload(MEMBER_ID, SOURCE_ID, encoding, 5, ETAG);
        return job(new JobRequest(TYPE, JSON.writeValueAsString(payload), registration.deduplicationKey(MEMBER_ID, KEY), MEMBER_ID, 0, null));
    }

    private static Job job(JobRequest request) {
        return Job.register(42L, request.type(), request.payloadJson(), request.dedupKey(), request.requestedByMemberId(), 0, NOW, 3);
    }

    private static JobExecution execution(UUID sourceId, long bytes) {
        return execution("""
            {"memberId":%d,"sourceId":"%s","encoding":"UTF_8","contentLength":%d,"eTag":"\\\"immutable-etag\\\""}
            """.formatted(MEMBER_ID, sourceId, bytes));
    }

    private static JobExecution execution(String payload) {
        JobExecution execution = mock(JobExecution.class);
        given(execution.payloadJson()).willReturn(payload);
        return execution;
    }

    private static UUID sourceIdAt(Instant instant) {
        return new UUID((instant.toEpochMilli() << 16) | 0x7000L, Long.MIN_VALUE | 1L);
    }
}
