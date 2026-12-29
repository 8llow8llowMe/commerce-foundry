package com.commercefoundry.domainlayer.multipartupload.application.service;

import com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadRetentionUseCase;
import com.commercefoundry.domainlayer.multipartupload.application.service.processor.MultipartUploadApprovalProcessor;
import com.commercefoundry.domainlayer.multipartupload.application.service.processor.MultipartUploadSessionProcessor;
import com.commercefoundry.global.properties.MultipartUploadRetentionProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class MultipartUploadRetentionFacade implements MultipartUploadRetentionUseCase {

    private final MultipartUploadSessionProcessor sessions;
    private final MultipartUploadApprovalProcessor approvals;
    private final MultipartUploadRetentionProperties retention;

    @Override
    // 저장소의 객체 확인을 DB 트랜잭션 밖에서 실행한다.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void releaseDueQuarantine() {
        sessions.claimQuarantineRelease(retention.ready(), retention.rejected()).ifPresent(session -> {
            if (approvals.confirmQuarantineRelease(session)) {
                sessions.finishQuarantineRelease(session.getId(), session.getLeaseToken());
            } else {
                // 예약량을 유지한다. lease 만료 뒤에 다른 후보와 함께 다시 검사한다.
                log.warn("멀티파트 격리 원본 회수 보류 scanStatus={}", session.getScanStatus());
            }
        });
    }
}
