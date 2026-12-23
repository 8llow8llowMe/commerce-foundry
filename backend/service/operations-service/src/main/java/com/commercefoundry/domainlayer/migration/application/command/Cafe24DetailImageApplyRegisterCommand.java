package com.commercefoundry.domainlayer.migration.application.command;

public record Cafe24DetailImageApplyRegisterCommand(long memberId, String requestKey, long transferJobId) {

    @Override
    public String toString() {
        return "Cafe24DetailImageApplyRegisterCommand[redacted]";
    }
}
