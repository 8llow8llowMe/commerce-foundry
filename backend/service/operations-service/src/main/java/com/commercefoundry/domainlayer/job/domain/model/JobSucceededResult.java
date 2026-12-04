package com.commercefoundry.domainlayer.job.domain.model;

import java.util.Objects;

/**
 * 확정 성공(SUCCEEDED)한 작업의 결과 원문. 다른 컨텍스트에는 이 값으로만 넘기고, 결과 JSON 해석은 그 작업 종류를 소유한 컨텍스트가 한다.
 */
public record JobSucceededResult(String type, String resultJson) {

    public JobSucceededResult {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(resultJson, "resultJson");
    }

    @Override
    public String toString() {
        return "JobSucceededResult[type=" + type + ", resultLength=" + resultJson.length() + "]";
    }
}
