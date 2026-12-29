package com.commercefoundry.domainlayer.multipartupload.application.service;

import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadScanResultCommand;
import com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadScanResultEventUseCase;
import com.commercefoundry.domainlayer.multipartupload.application.service.processor.MultipartUploadApprovalProcessor;
import com.commercefoundry.domainlayer.multipartupload.application.service.processor.MultipartUploadSessionProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 승인 복사와 전체 바이트 읽기는 DB 트랜잭션 밖에서 실행한다. */
@Component
@RequiredArgsConstructor
public class MultipartUploadScanResultEventFacade implements MultipartUploadScanResultEventUseCase {

    private final MultipartUploadSessionProcessor sessions;
    private final MultipartUploadApprovalProcessor approvals;

    @Override
    public Outcome accept(MultipartUploadScanResultCommand result) {
        var claim = sessions.claimScanResult(result);
        if (claim.outcome() != Outcome.APPLIED) {
            return claim.outcome();
        }

        var session = claim.session();
        try {
            var verified = approvals.verify(session, result);
            sessions.finishScanResult(result, session.getLeaseToken(), verified.orElse(null));
            return Outcome.APPLIED;
        } catch (RuntimeException exception) {
            // 일시 실패나 저장 롤백은 다음 Kafka 시도가 이미 복사된 승인본을 다시 검사할 수 있게 한다.
            try {
                sessions.releaseScanResult(session.getId(), session.getLeaseToken());
            } catch (RuntimeException releaseFailed) {
                exception.addSuppressed(releaseFailed);
            }
            throw exception;
        }
    }
}
