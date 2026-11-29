package com.commercefoundry.domainlayer.settlementreconcile.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.settlementreconcile.application.command.SettlementReconcileRegisterCommand;
import com.commercefoundry.domainlayer.settlementreconcile.application.exception.SettlementReconcileErrorCode;
import com.commercefoundry.domainlayer.settlementreconcile.application.exception.SettlementReconcileException;
import com.commercefoundry.domainlayer.settlementreconcile.domain.model.SettlementReconcilePeriod;
import java.time.Clock;
import java.time.LocalDate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 어드민 정산 재대사 등록의 입력 판정과 작업 요청 만들기 (#219 PR3c). 작업 엔진에 쓰는 일은 Facade 가 {@code JobRegistrationProcessor} 로 한다.
 * DB 도 외부도 부르지 않는다 — 시계와 플래그만 본다.
 */
@Component
public class SettlementReconcileRegistrationProcessor {

    private final Clock clock;
    private final boolean enabled;

    public SettlementReconcileRegistrationProcessor(Clock clock, @Value("${operations.settlement-reconcile.enabled:false}") boolean enabled) {
        this.clock = clock;
        this.enabled = enabled;
    }

    /** 정산 대사 플래그가 꺼져 있으면 409 — 작업을 등록하지 않는다(등록해 봤자 핸들러가 재시도 없는 실패로 끝낸다). */
    public void requireEnabled() {
        if (!enabled) {
            throw new SettlementReconcileException(SettlementReconcileErrorCode.DISABLED);
        }
    }

    /** 요청 기간을 오늘(KST, 주입 시계) 기준으로 판정한다. 규칙은 {@link SettlementReconcilePeriod} — payment 의 대사 허용 범위와 같은 경계다. 위반하면 400. */
    public SettlementReconcilePeriod period(SettlementReconcileRegisterCommand command) {
        LocalDate today = SettlementReconcilePeriod.today(clock);
        SettlementReconcilePeriod.violation(command.from(), command.to(), today).ifPresent(violation -> {
            throw new SettlementReconcileException(switch (violation) {
                case ORDER_INVALID -> SettlementReconcileErrorCode.PERIOD_ORDER_INVALID;
                case TO_NOT_PAST -> SettlementReconcileErrorCode.TO_NOT_PAST;
                case FROM_TOO_OLD -> SettlementReconcileErrorCode.FROM_TOO_OLD;
            });
        });
        return new SettlementReconcilePeriod(command.from(), command.to());
    }

    /**
     * 묶음 하나의 작업 요청. payload 는 날짜 둘뿐이고(날짜는 ISO 문자열이라 이스케이프가 필요 없다) 멱등 키는 같은 묶음을 가린다 — 같은 묶음의 활성 작업이
     * 있으면 엔진이 새로 만들지 않고 그 작업을 돌려주므로 더블 클릭이 안전하다. 끝난 작업의 키는 다시 쓸 수 있어 재대사를 다시 요청할 수 있다.
     */
    public JobRequest jobRequest(SettlementReconcilePeriod batch, long memberId) {
        String payload = "{\"from\":\"" + batch.from() + "\",\"to\":\"" + batch.to() + "\"}";
        String dedupKey = "settlement-reconcile:" + batch.from() + ":" + batch.to();
        return new JobRequest(SettlementReconcileJobProcessor.TYPE, payload, dedupKey, memberId, 0, null);
    }
}
