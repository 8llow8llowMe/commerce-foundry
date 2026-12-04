package com.commercefoundry.domainlayer.reorderexplanation.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort.BudgetExceeded;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort.Facts;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort.NotSent;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationSnapshotPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.ReorderExplanationExecutionFacade;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.ReorderExplanationExecutionFacade.Acquired;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.ReorderExplanationExecutionFacade.Replayed;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationExecution.Result;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;

/** 재주문 추천 세대를 확인하고 설명을 저장하는 전용 작업 핸들러. */
@RequiredArgsConstructor
public class ReorderExplanationJobProcessor implements JobHandler {

    private static final JobHandlerOptions OPTIONS = new JobHandlerOptions(null, 2, Duration.ofSeconds(75), 1);

    private final ReorderExplanationExecutionFacade state;
    private final ReorderExplanationSnapshotPort snapshots;
    private final ReorderExplanationProviderPort provider;
    private final Clock clock;

    @Override
    public String type() {
        return JobRequesterAccess.REORDER_EXPLANATION;
    }

    @Override
    public AdminPermission permission() {
        return AdminPermission.INVENTORY_READ;
    }

    @Override
    public String displayName() {
        return "재주문 추천 설명";
    }

    @Override
    public String failureNotice(String errorCode) {
        return ReorderExplanationJobFailure.notice(errorCode);
    }

    @Override
    public JobHandlerOptions options() {
        return OPTIONS;
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        execution.checkpoint(5, "추천 설명 요청을 확인하고 있습니다.");
        var payload = ReorderExplanationJobPayload.parse(execution.payloadJson());
        Key key = payload.key();
        var facts = payload.project(state.readInput(execution, key));

        // 이미 교체된 세대에는 전송 예약도 만들지 않는다.
        requireCurrent(key, ReorderExplanationJobFailure.SNAPSHOT_UNAVAILABLE);
        execution.checkpoint(20, "추천 스냅숏을 확인했습니다.");
        var reservation = state.reserve(key, execution.jobId());
        Result result = switch (reservation) {
            case Acquired acquired -> generate(execution, key, facts, acquired);
            case Replayed replayed -> replayed.result();
        };

        requireCurrent(key, ReorderExplanationJobFailure.SNAPSHOT_UNAVAILABLE);
        execution.checkpoint(95, "추천 설명을 확인했습니다.");
        return ReorderExplanationJobPayload.outcome(result);
    }

    private Result generate(JobExecution execution, Key key, Facts facts, Acquired reservation) {
        var json = sendWithOneSafeRetry(execution, key, facts);
        var result = ReorderExplanationJobPayload.parseExplanation(json, clock.instant().truncatedTo(ChronoUnit.MICROS));
        execution.checkpoint(85, "설명 결과를 저장하고 있습니다.");
        // 엔진 성공 커밋 전에 실행이 사라져도 검증된 후보를 같은 작업에서 재생할 수 있다.
        state.complete(key, execution.jobId(), reservation.token(), result);
        return result;
    }

    private String sendWithOneSafeRetry(JobExecution execution, Key key, Facts facts) {
        beforeSend(execution, key);
        try {
            return send(facts);
        } catch (NotSent provedNotSent) {
            beforeSend(execution, key);
            try {
                return send(facts);
            } catch (NotSent again) {
                throw ReorderExplanationJobFailure.NOT_SENT.failure();
            }
        }
    }

    private void beforeSend(JobExecution execution, Key key) {
        requireCurrent(key, ReorderExplanationJobFailure.SNAPSHOT_UNAVAILABLE_RESERVED);
        execution.checkpoint(40, "추천 설명을 만들고 있습니다.");
    }

    private String send(Facts facts) {
        try {
            return provider.generate(facts);
        } catch (NotSent | JobCancelledException definite) {
            throw definite;
        } catch (BudgetExceeded budgetExceeded) {
            throw ReorderExplanationJobFailure.BUDGET_EXCEEDED.failure();
        } catch (RuntimeException maybeSent) {
            throw ReorderExplanationJobFailure.SEND_UNKNOWN.failure();
        }
    }

    private void requireCurrent(Key key, ReorderExplanationJobFailure unavailable) {
        final ReorderExplanationSnapshotPort.State state;
        try {
            state = snapshots.check(key);
        } catch (JobCancelledException stopped) {
            throw stopped;
        } catch (RuntimeException checkFailed) {
            throw unavailable.failure();
        }
        if (state == ReorderExplanationSnapshotPort.State.STALE) {
            throw ReorderExplanationJobFailure.SNAPSHOT_STALE.failure();
        }
        if (state != ReorderExplanationSnapshotPort.State.CURRENT) {
            throw unavailable.failure();
        }
    }
}
