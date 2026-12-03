package com.commercefoundry.domainlayer.migration.application.command;

import com.commercefoundry.domainlayer.migration.domain.model.Cafe24PreflightEncoding;

public record Cafe24PreflightRegisterCommand(long memberId, String requestKey, String sourceId, Cafe24PreflightEncoding encoding) {
}
