package com.commercefoundry.domainlayer.migration.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobSucceededResult;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageReviewResponse;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.presenter.Cafe24DetailImageReviewPresenter;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24DetailImageReviewAdminUseCase;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageReviewProcessor;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferJobProcessor;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 결과 조회가 {@code REQUIRES_NEW} 로 자기 읽기 트랜잭션을 연다. 여기에도 걸면 커넥션을 둘 잡고, 트랜잭션 시작 · 커밋 실패가
 * 514 번역과 감사를 벗어나므로 걸지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class Cafe24DetailImageReviewAdminFacade implements Cafe24DetailImageReviewAdminUseCase {

    private final Cafe24DetailImageReviewProcessor reviews;
    private final JobContextReadProcessor results;
    private final Cafe24DetailImageReviewPresenter presenter;

    @Override
    public Cafe24DetailImageReviewResponse issueViews(long transferJobId, long actorMemberId) {
        boolean issued = false;
        try {
            reviews.requireEnabled();
            var response = presenter.present(reviews.sign(transferJobId, findTransfer(transferJobId)));
            issued = true;
            return response;
        } finally {
            reviews.audited(transferJobId, actorMemberId, issued);
        }
    }

    /** 작업 엔진 · DB 오류의 원문과 cause 는 전달하지 않고 예외 이름만 남긴다. */
    private Optional<JobSucceededResult> findTransfer(long transferJobId) {
        try {
            return results.findSucceededResult(transferJobId, Cafe24DetailImageTransferJobProcessor.TYPE);
        } catch (RuntimeException failure) {
            log.warn("cafe24 detail image view lookup failed. causeType={}", failure.getClass().getSimpleName());
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_VIEW_UNAVAILABLE);
        }
    }
}
