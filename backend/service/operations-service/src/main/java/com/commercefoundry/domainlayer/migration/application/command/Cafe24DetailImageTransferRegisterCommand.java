package com.commercefoundry.domainlayer.migration.application.command;

public record Cafe24DetailImageTransferRegisterCommand(long memberId, String requestKey, long productId) {

    @Override
    public String toString() {
        return "Cafe24DetailImageTransferRegisterCommand[redacted]";
    }
}
