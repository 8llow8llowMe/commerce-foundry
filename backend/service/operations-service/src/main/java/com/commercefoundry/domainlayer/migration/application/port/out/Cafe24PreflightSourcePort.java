package com.commercefoundry.domainlayer.migration.application.port.out;

import java.util.Optional;
import java.util.UUID;

/** 사전 배치한 비공개 CSV의 메타데이터와 조건부 본문 읽기. */
public interface Cafe24PreflightSourcePort {

    /** 입력 경로 설정을 네트워크 호출 없이 확인한다. */
    void requireConfigured();

    Optional<Metadata> head(long memberId, UUID sourceId);

    byte[] read(long memberId, UUID sourceId, int maxBytes, String expectedETag);

    record Metadata(long contentLength, String eTag) {
    }
}
