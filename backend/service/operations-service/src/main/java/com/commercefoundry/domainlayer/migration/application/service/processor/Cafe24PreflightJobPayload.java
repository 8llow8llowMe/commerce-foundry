package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24PreflightEncoding;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

/** 단일 파일의 저장 형식은 유지한다. 두 파일 입력에서는 평면 sourceId를 비워 구버전 작업기가 단일 파일로 실행하지 못하게 한다. */
@JsonInclude(JsonInclude.Include.NON_NULL)
record Cafe24PreflightJobPayload(long memberId, UUID sourceId, Cafe24PreflightEncoding encoding, Long contentLength, String eTag, Manifest manifest) {

    static final int SYNTHETIC_OPTIONS_V1 = 1;

    Cafe24PreflightJobPayload(long memberId, UUID sourceId, Cafe24PreflightEncoding encoding, long contentLength, String eTag) {
        this(memberId, sourceId, encoding, contentLength, eTag, null);
    }

    static Cafe24PreflightJobPayload paired(long memberId, Cafe24PreflightEncoding encoding, Snapshot product, Snapshot sku) {
        return new Cafe24PreflightJobPayload(memberId, null, encoding, null, null, new Manifest(SYNTHETIC_OPTIONS_V1, product, sku));
    }

    static Cafe24PreflightJobPayload read(ObjectMapper mapper, String json) {
        if (json == null) {
            throw new MigrationException(MigrationErrorCode.REGISTER_UNAVAILABLE);
        }
        Cafe24PreflightJobPayload payload;
        try {
            payload = mapper.readerFor(Cafe24PreflightJobPayload.class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT).readValue(json);
        } catch (JacksonException exception) {
            throw new MigrationException(MigrationErrorCode.REGISTER_UNAVAILABLE);
        }
        if (payload == null || payload.memberId < 1 || payload.encoding == null || !payload.validShape()) {
            throw new MigrationException(MigrationErrorCode.REGISTER_UNAVAILABLE);
        }
        return payload;
    }

    private boolean validShape() {
        if (manifest == null) {
            return sourceId != null && contentLength != null && eTag != null;
        }
        return hasPairedV1();
    }

    boolean hasPairedV1() {
        return manifest != null && sourceId == null && contentLength == null && eTag == null && manifest.version == SYNTHETIC_OPTIONS_V1
            && manifest.product != null && manifest.sku != null && manifest.product.complete() && manifest.sku.complete()
            && !manifest.product.sourceId.equals(manifest.sku.sourceId);
    }

    Snapshot product() {
        return manifest == null ? new Snapshot(sourceId, contentLength, eTag) : manifest.product;
    }

    Snapshot sku() {
        return manifest == null ? null : manifest.sku;
    }

    record Manifest(int version, Snapshot product, Snapshot sku) {
    }

    record Snapshot(UUID sourceId, Long contentLength, String eTag) {
        private boolean complete() {
            return sourceId != null && contentLength != null && eTag != null;
        }

        @Override
        public String toString() {
            return "Snapshot[redacted]";
        }
    }

    @Override
    public String toString() {
        return "Cafe24PreflightJobPayload";
    }
}
