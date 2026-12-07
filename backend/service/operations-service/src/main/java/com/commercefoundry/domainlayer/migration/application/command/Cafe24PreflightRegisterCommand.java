package com.commercefoundry.domainlayer.migration.application.command;

import com.commercefoundry.domainlayer.migration.domain.model.Cafe24PreflightEncoding;

public record Cafe24PreflightRegisterCommand(long memberId, String requestKey, String sourceId, Cafe24PreflightEncoding encoding, Files files) {

    public Cafe24PreflightRegisterCommand(long memberId, String requestKey, String sourceId, Cafe24PreflightEncoding encoding) {
        this(memberId, requestKey, sourceId, encoding, null);
    }

    public record Files(String productSourceId, String skuSourceId) {
        @Override
        public String toString() {
            return "Files[redacted]";
        }
    }

    @Override
    public String toString() {
        return "Cafe24PreflightRegisterCommand[redacted]";
    }
}
