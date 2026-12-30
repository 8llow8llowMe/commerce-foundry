package com.commercefoundry.domainlayer.migration.application.command;

import java.util.List;

/** @param sourceSha256s 공개 · 반영하기로 고른 이미지의 원본 해시 */
public record Cafe24DetailImageApplyRegisterCommand(long memberId, String requestKey, long transferJobId, List<String> sourceSha256s) {

    @Override
    public String toString() {
        return "Cafe24DetailImageApplyRegisterCommand[redacted]";
    }
}
