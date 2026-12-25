package com.commercefoundry.domainlayer.operationsassistant.application.service;

import com.commercefoundry.domainlayer.fulfillmentevidence.application.service.processor.FulfillmentEvidenceComparisonProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.AdminNotificationRecipientProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorNotificationRecipientProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorSummaryNotificationProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorSummaryNotificationPushProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.HighValueOrderSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentApprovalOutcomeSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentUnknownSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.RepeatedCancellationSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.SharedShippingAddressSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.UnresolvedReturnSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantFindingScanSchedulerUseCase;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingAlert;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingScanProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingStateProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingTypePolicy;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.HighValueOrderFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.HighValueOrderSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.OverdueFulfillmentFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.PaymentApprovalOutcomeSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.PaymentFailureSpikeFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.PaymentUnknownSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.PaymentUnknownStuckFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.RepeatedCancellationFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.RepeatedCancellationSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.SharedShippingAddressFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.SharedShippingAddressSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.UnresolvedReturnFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.UnresolvedReturnSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentApprovalOutcomes;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 운영 비서 업무 할 일 탐지 스캔 한 번 (#224 P1-3 · P2 · P3-1 PR-C · P3-2 · 고액 주문 · 같은 배송지 여러 계정 · 결제 실패 급증): 종류마다 락 → 수신자 → 원천 순회 → 저장(15초 트랜잭션) → 커밋 뒤 SSE 전달.
 *
 * <p>종류(미출고 {@code FULFILLMENT_READ} · 미처리 반품 {@code ORDER_READ} · 결제 결과 미확정 — 알림 없는 목록 전용 · 반복 취소 회원 · 고액 주문 · 같은 배송지 여러 계정 {@code ORDER_READ} ·
 * 결제 실패 급증 {@code SETTLEMENT_READ})는 서로 독립이다 — 락 · 스캔 행 · 저장 트랜잭션이 종류별이고
 * 한 종류의 원천 · 저장 · 락 실패는 그 종류에서 끝나 다음 종류를 막지 않는다. 종류를 더할 때는 {@link #scan()} 에 한 줄과 그 종류의 순회 메서드를 더한다.
 * 켜짐(공통 스캔 플래그 ∧ 종류 플래그) · 수신자 권한은 어드민 목록과 같은 {@link AssistantFindingTypePolicy} 판정을 쓴다. 알림이 없는 종류
 * ({@link AssistantFindingTypePolicy#alertRecipients} 가 {@code NONE} — 결제 결과 미확정)는 수신자 단계를 건너뛰고 알림을 저장 · 전달하지 않는다.
 *
 * <p>원격 호출(auth 수신자 · order · payment 원천)은 모두 DB 트랜잭션 밖이다. 저장 트랜잭션 하나에서 탐지 결과 반영 · 수신자별 알림 저장 · 알림 표시를 함께 커밋하거나
 * 함께 롤백하고, 커밋된 뒤에만 전달한다. 실패 처리:
 * <ul>
 *   <li>수신자 조회 실패 · 수신자 0명 — 탐지 결과는 저장하되 알림을 저장 · 표시하지 않는다({@code alerted_stage} null 유지 → 다음 주기에 다시 알린다).</li>
 *   <li>원천 실패 — 탐지 결과를 건드리지 않고 스캔 행에 사유({@code SOURCE_UNAVAILABLE})만 남긴다.</li>
 *   <li>스캔 행 NOWAIT 잠금 실패 — 다른 저장이 진행 중이다. 그 트랜잭션은 이미 중단됐으므로 롤백된 뒤 트랜잭션 밖에서 조용히 건너뛰고 다음 주기를 기다린다.</li>
 * </ul>
 * 다른 컨텍스트의 예외 타입을 이 Facade 가 알지 못하므로(H8) 원격 실패는 고정 사유로 묶는다. 로그에는 종류 · 건수 · 고정 사유만 남긴다(주문 · 결제 · 회원 아이디 · 예외 원문 없음).
 */
@Slf4j
@Service
public class AssistantFindingScanSchedulerFacade implements AssistantFindingScanSchedulerUseCase {

    /**
     * 저장 트랜잭션 시간 상한(초). 한 스캔은 원천 최대 1,000건(기본 500건) · 수신자 최대 1,000명이라 JDBC 배치 없이 한 건씩 보내도
     * 결과 INSERT · UPDATE, 안 보인 OPEN 의 해소 · 만료 UPDATE, 알림 INSERT, 알림 표시 UPDATE 합쳐 약 4,000문장 이내다
     * (operations-assistant.md "저장 트랜잭션 시간 상한" — 잘린 순회도 앞 구간을 해소해 OPEN 이 한 스캔 용량 안팎에 머문다).
     */
    static final int WRITE_TIMEOUT_SECONDS = 15;

    private final AssistantFindingScanProcessor scans;
    private final OverdueFulfillmentFindingProcessor overdue;
    private final UnresolvedReturnFindingProcessor unresolvedReturns;
    private final AssistantFindingStateProcessor states;
    private final AssistantFindingTypePolicy policy;
    private final FulfillmentEvidenceComparisonProcessor fulfillmentEvidence;
    private final UnresolvedReturnSourceProcessor returnSource;
    private final PaymentUnknownStuckFindingProcessor paymentUnknowns;
    private final PaymentUnknownSourceProcessor paymentSource;
    private final RepeatedCancellationFindingProcessor repeatedCancellations;
    private final RepeatedCancellationSourceProcessor cancellationSource;
    private final HighValueOrderFindingProcessor highValueOrders;
    private final HighValueOrderSourceProcessor highValueOrderSource;
    private final SharedShippingAddressFindingProcessor sharedAddresses;
    private final SharedShippingAddressSourceProcessor sharedAddressSource;
    private final PaymentFailureSpikeFindingProcessor paymentFailures;
    private final PaymentApprovalOutcomeSourceProcessor approvalOutcomeSource;
    private final OperatorNotificationRecipientProcessor recipients;
    private final AdminNotificationRecipientProcessor adminRecipients;
    private final OperatorSummaryNotificationProcessor summaries;
    private final OperatorSummaryNotificationPushProcessor push;
    private final TransactionTemplate write;

    public AssistantFindingScanSchedulerFacade(
        AssistantFindingScanProcessor scans, OverdueFulfillmentFindingProcessor overdue, UnresolvedReturnFindingProcessor unresolvedReturns,
        AssistantFindingStateProcessor states, AssistantFindingTypePolicy policy, FulfillmentEvidenceComparisonProcessor fulfillmentEvidence,
        UnresolvedReturnSourceProcessor returnSource, PaymentUnknownStuckFindingProcessor paymentUnknowns, PaymentUnknownSourceProcessor paymentSource,
        RepeatedCancellationFindingProcessor repeatedCancellations, RepeatedCancellationSourceProcessor cancellationSource,
        HighValueOrderFindingProcessor highValueOrders, HighValueOrderSourceProcessor highValueOrderSource,
        SharedShippingAddressFindingProcessor sharedAddresses, SharedShippingAddressSourceProcessor sharedAddressSource,
        PaymentFailureSpikeFindingProcessor paymentFailures, PaymentApprovalOutcomeSourceProcessor approvalOutcomeSource,
        OperatorNotificationRecipientProcessor recipients, AdminNotificationRecipientProcessor adminRecipients,
        OperatorSummaryNotificationProcessor summaries, OperatorSummaryNotificationPushProcessor push, PlatformTransactionManager transactions
    ) {
        this.scans = scans;
        this.overdue = overdue;
        this.unresolvedReturns = unresolvedReturns;
        this.states = states;
        this.policy = policy;
        this.fulfillmentEvidence = fulfillmentEvidence;
        this.returnSource = returnSource;
        this.paymentUnknowns = paymentUnknowns;
        this.paymentSource = paymentSource;
        this.repeatedCancellations = repeatedCancellations;
        this.cancellationSource = cancellationSource;
        this.highValueOrders = highValueOrders;
        this.highValueOrderSource = highValueOrderSource;
        this.sharedAddresses = sharedAddresses;
        this.sharedAddressSource = sharedAddressSource;
        this.paymentFailures = paymentFailures;
        this.approvalOutcomeSource = approvalOutcomeSource;
        this.recipients = recipients;
        this.adminRecipients = adminRecipients;
        this.summaries = summaries;
        this.push = push;
        this.write = new TransactionTemplate(transactions);
        this.write.setTimeout(WRITE_TIMEOUT_SECONDS);
    }

    /**
     * 원격 I/O 가 섞여 Facade 에는 트랜잭션을 걸지 않는다 — 호출자 트랜잭션이 있어도 중단(NOT_SUPPORTED)해 HTTP 동안 커넥션을 쥐지 않고,
     * 저장은 시간 상한이 있는 짧은 트랜잭션으로 좁힌다.
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void scan() {
        scanLocked(AssistantFindingType.OVERDUE_FULFILLMENT, this::scanOverdueFulfillment);
        scanLocked(AssistantFindingType.UNRESOLVED_RETURN, this::scanUnresolvedReturn);
        scanLocked(AssistantFindingType.PAYMENT_UNKNOWN_STUCK, this::scanPaymentUnknownStuck);
        scanLocked(AssistantFindingType.REPEATED_CANCELLATION, this::scanRepeatedCancellation);
        scanLocked(AssistantFindingType.HIGH_VALUE_ORDER, this::scanHighValueOrder);
        scanLocked(AssistantFindingType.SHARED_SHIPPING_ADDRESS, this::scanSharedShippingAddress);
        scanLocked(AssistantFindingType.PAYMENT_FAILURE_SPIKE, this::scanPaymentFailureSpike);
    }

    /** 꺼진 종류({@link AssistantFindingTypePolicy#enabled})는 락도 잡지 않는다. 한 종류의 실패는 여기서 끝나 다음 종류로 넘어간다. */
    private void scanLocked(AssistantFindingType type, Runnable scan) {
        if (!policy.enabled(type)) {
            return;
        }
        try {
            scans.runLocked(type, () -> runGuarded(type, scan));
        } catch (RuntimeException ignored) {
            // 실행 중 예외는 runGuarded 가 먼저 받으므로 여기 오는 것은 락 획득 단계의 실패다(ShedLock 저장소 등).
            log.warn("assistant_finding_scan_failed type={} reason=lock", type);
        }
    }

    /** 락 안의 실행. 단계별로 잡지 못한 예외(예상 밖)를 락 실패와 나눠 남긴다 — 예외 원문은 남기지 않는다. */
    private void runGuarded(AssistantFindingType type, Runnable scan) {
        try {
            scan.run();
        } catch (RuntimeException ignored) {
            log.warn("assistant_finding_scan_failed type={} reason=unexpected", type);
        }
    }

    private void scanOverdueFulfillment() {
        var type = AssistantFindingType.OVERDUE_FULFILLMENT;
        // 1) 수신자 — 종류 조회 권한(FULFILLMENT_READ) 운영자, auth 원격 조회. 실패해도 탐지 결과는 저장하고 알림만 다음 주기로 미룬다. fanOut 에는 이 목록만 넘긴다.
        var fulfillmentOperators = findRecipients(type);

        // 2) 원천 순회 — order 원격 조회. 실패하면 탐지 결과를 그대로 두고 스캔 행에 사유만 남긴다.
        var walk = overdue.startWalk();
        try {
            boolean more;
            do {
                var page = fulfillmentEvidence.readOverdueCandidates(walk.nextFrom(), walk.nextCutoff(), walk.pageSize());
                more = overdue.accept(walk, page);
            } while (more);
        } catch (RuntimeException ignored) {
            log.warn("assistant_finding_scan_failed type={} reason=source pages={}", type, walk.pages());
            recordSourceFailure(type, walk.observedAt(), OverdueFulfillmentFindingProcessor.SOURCE_UNAVAILABLE);
            return;
        }
        record(type, walk.observation(), fulfillmentOperators, overdue::alert);
    }

    private void scanUnresolvedReturn() {
        var type = AssistantFindingType.UNRESOLVED_RETURN;
        // 1) 수신자 — 종류 조회 권한(클레임 화면 /claims 을 여는 ORDER_READ) 운영자. 실패하면 알림만 다음 주기로 미룬다.
        var orderOperators = findRecipients(type);

        // 2) 원천 순회 — order 원격 조회(접수 시각 창). 실패하면 반품 탐지 결과를 그대로 두고 스캔 행에 사유만 남긴다.
        var walk = unresolvedReturns.startWalk();
        try {
            boolean more;
            do {
                var page = returnSource.readCandidates(walk.nextFrom(), walk.nextCutoff(), walk.pageSize());
                more = unresolvedReturns.accept(walk, page);
            } while (more);
        } catch (RuntimeException failure) {
            // 고정 사유 코드만 남긴다(인증 설정 사고 · 계약 위반 · 장애 구분) — 예외 원문은 남기지 않는다.
            var sourceReason = failure instanceof UnresolvedReturnSourceException source ? source.reason().name() : "UNEXPECTED";
            log.warn("assistant_finding_scan_failed type={} reason=source source_reason={} pages={}", type, sourceReason, walk.pages());
            recordSourceFailure(type, walk.observedAt(), UnresolvedReturnFindingProcessor.SOURCE_UNAVAILABLE);
            return;
        }
        record(type, walk.observation(), orderOperators, unresolvedReturns::alert);
    }

    private void scanPaymentUnknownStuck() {
        var type = AssistantFindingType.PAYMENT_UNKNOWN_STUCK;
        // 1) 수신자 없음 — 목록 전용 종류다. 결제 UNKNOWN 은 notification 의 결제 이상 알림(ADMIN · OWNER)이 이미 알린다. auth 를 부르지 않는다.
        // 2) 원천 순회 — payment 원격 조회(승인 요청 시작 시각 창). 실패하면 결과를 그대로 두고 스캔 행에 사유만 남긴다.
        //    결제 아이디는 PG 주문번호와 같은 값이라 로그에는 종류 · 쪽 수 · 고정 사유 코드만 남긴다.
        var walk = paymentUnknowns.startWalk();
        try {
            boolean more;
            do {
                var page = paymentSource.readCandidates(walk.windowStart(), walk.windowEnd(), walk.pageSize(), walk.after());
                more = walk.accept(page);
            } while (more);
        } catch (RuntimeException failure) {
            var sourceReason = failure instanceof PaymentUnknownSourceException source ? source.reason().name() : "UNEXPECTED";
            log.warn("assistant_finding_scan_failed type={} reason=source source_reason={} pages={}", type, sourceReason, walk.pages());
            recordSourceFailure(type, walk.observedAt(), PaymentUnknownStuckFindingProcessor.SOURCE_UNAVAILABLE);
            return;
        }
        // 3) 저장만 — 알림 계획이 늘 비어 있어 알림 저장 · 표시 · 전달이 없고 alerted_stage 는 null 로 남는다.
        record(type, paymentUnknowns.observation(walk), List.of(), paymentUnknowns::alert);
    }

    private void scanRepeatedCancellation() {
        var type = AssistantFindingType.REPEATED_CANCELLATION;
        // 1) 수신자 — 종류 조회 권한(클레임 화면 /claims 을 여는 ORDER_READ) 운영자. 실패하면 알림만 다음 주기로 미룬다.
        var orderOperators = findRecipients(type);

        // 2) 원천 순회 — order 원격 조회(취소 접수 시각 창 고정, 회원 아이디 keyset). 실패하면 결과를 그대로 두고 스캔 행에 사유만 남긴다.
        //    회원 아이디는 로그에 남기지 않는다 — 종류 · 쪽 수 · 고정 사유 코드만.
        var walk = repeatedCancellations.startWalk();
        int minOrders = repeatedCancellations.minOrders();
        try {
            boolean more;
            do {
                var page = cancellationSource.readMembers(walk.windowStart(), walk.windowEnd(), minOrders, walk.afterSourceId(), walk.pageSize());
                more = repeatedCancellations.accept(walk, page);
            } while (more);
        } catch (RuntimeException failure) {
            var sourceReason = failure instanceof RepeatedCancellationSourceException source ? source.reason().name() : "UNEXPECTED";
            log.warn("assistant_finding_scan_failed type={} reason=source source_reason={} pages={}", type, sourceReason, walk.pages());
            recordSourceFailure(type, walk.observedAt(), RepeatedCancellationFindingProcessor.SOURCE_UNAVAILABLE);
            return;
        }
        record(type, walk.observation(), orderOperators, repeatedCancellations::alert);
    }

    private void scanHighValueOrder() {
        var type = AssistantFindingType.HIGH_VALUE_ORDER;
        // 1) 수신자 — 종류 조회 권한(주문 화면 /orders 를 여는 ORDER_READ) 운영자. 실패하면 알림만 다음 주기로 미룬다.
        var orderOperators = findRecipients(type);

        // 2) 원천 순회 — order 원격 조회(주문 생성 시각 창 고정, 주문 아이디 keyset). 실패하면 결과를 그대로 두고 스캔 행에 사유만 남긴다.
        //    주문 아이디 · 금액은 로그에 남기지 않는다 — 종류 · 쪽 수 · 고정 사유 코드만.
        var walk = highValueOrders.startWalk();
        long minKrwAmount = highValueOrders.minKrwAmount();
        long minUsdAmount = highValueOrders.minUsdAmount();
        try {
            boolean more;
            do {
                var page = highValueOrderSource.readCandidates(walk.windowStart(), walk.windowEnd(), minKrwAmount, minUsdAmount,
                    walk.afterSourceId(), walk.pageSize());
                more = highValueOrders.accept(walk, page);
            } while (more);
        } catch (RuntimeException failure) {
            var sourceReason = failure instanceof HighValueOrderSourceException source ? source.reason().name() : "UNEXPECTED";
            log.warn("assistant_finding_scan_failed type={} reason=source source_reason={} pages={}", type, sourceReason, walk.pages());
            recordSourceFailure(type, walk.observedAt(), HighValueOrderFindingProcessor.SOURCE_UNAVAILABLE);
            return;
        }
        record(type, walk.observation(), orderOperators, highValueOrders::alert);
    }

    private void scanSharedShippingAddress() {
        var type = AssistantFindingType.SHARED_SHIPPING_ADDRESS;
        // 1) 수신자 — 종류 조회 권한(주문 화면 /orders 를 여는 ORDER_READ) 운영자. 실패하면 알림만 다음 주기로 미룬다.
        var orderOperators = findRecipients(type);

        // 2) 원천 순회 — order 원격 조회(주문 생성 시각 창 고정, 대표 주문 아이디 keyset). 실패하면 결과를 그대로 두고 스캔 행에 사유만 남긴다.
        //    배송지 · 회원 아이디는 원천이 주지 않고, 주문 아이디는 로그에 남기지 않는다 — 종류 · 쪽 수 · 고정 사유 코드만.
        var walk = sharedAddresses.startWalk();
        int minMembers = sharedAddresses.minMembers();
        try {
            boolean more;
            do {
                var page = sharedAddressSource.readGroups(walk.windowStart(), walk.windowEnd(), minMembers, walk.afterSourceId(), walk.pageSize());
                more = sharedAddresses.accept(walk, page);
            } while (more);
        } catch (RuntimeException failure) {
            var sourceReason = failure instanceof SharedShippingAddressSourceException source ? source.reason().name() : "UNEXPECTED";
            log.warn("assistant_finding_scan_failed type={} reason=source source_reason={} pages={}", type, sourceReason, walk.pages());
            recordSourceFailure(type, walk.observedAt(), SharedShippingAddressFindingProcessor.SOURCE_UNAVAILABLE);
            return;
        }
        record(type, walk.observation(), orderOperators, sharedAddresses::alert);
    }

    private void scanPaymentFailureSpike() {
        var type = AssistantFindingType.PAYMENT_FAILURE_SPIKE;
        // 1) 수신자 — 종류 조회 권한(결제 화면 /payments 를 여는 SETTLEMENT_READ) 대표 관리자(ADMIN · OWNER). 실패하면 알림만 다음 주기로 미룬다.
        var admins = findRecipients(type);

        // 2) 원천 집계 — payment 원격 조회 한 번(승인 요청 시작 시각 창, 쪽 없음). 실패하면 결과를 그대로 두고 스캔 행에 사유만 남긴다 — 실패를 0건으로 보지 않는다.
        var reading = paymentFailures.startReading();
        PaymentApprovalOutcomes outcomes;
        try {
            outcomes = approvalOutcomeSource.readOutcomes(reading.fromInclusive(), reading.cutoffExclusive());
        } catch (RuntimeException failure) {
            var sourceReason = failure instanceof PaymentApprovalOutcomeSourceException source ? source.reason().name() : "UNEXPECTED";
            log.warn("assistant_finding_scan_failed type={} reason=source source_reason={}", type, sourceReason);
            recordSourceFailure(type, reading.observedAt(), PaymentFailureSpikeFindingProcessor.SOURCE_UNAVAILABLE);
            return;
        }

        // 2-1) 이미 열린 통화 — 원격 호출이 끝난 뒤 짧은 읽기 트랜잭션으로 읽는다. 열린 통화는 여는 기준의 절반까지 유지한다. 읽지 못하면 닫거나 알리지 않고 다음 주기를 기다린다.
        Set<Long> openSourceIds;
        try {
            openSourceIds = states.findOpenSourceIds(type);
        } catch (RuntimeException ignored) {
            log.warn("assistant_finding_scan_failed type={} reason=storage", type);
            return;
        }
        var observation = paymentFailures.observation(reading, outcomes, openSourceIds);
        record(type, observation, admins, result -> paymentFailures.alert(result, observation, outcomes));
    }

    /**
     * 수신자 원격 조회(auth) — 그 종류의 조회 권한을 가진 운영자 또는 대표 관리자({@link AssistantFindingTypePolicy#alertRecipients} 가 정한다).
     * 실패하면 null — 탐지 결과는 저장하고 알림만 미룬다. 알림이 없는 종류는 묻지 않고 빈 목록이다.
     */
    private List<Long> findRecipients(AssistantFindingType type) {
        var permission = AssistantFindingTypePolicy.readPermission(type);
        try {
            return switch (AssistantFindingTypePolicy.alertRecipients(type)) {
                case NONE -> List.of();
                case OPERATORS -> recipients.findRecipients(permission);
                case ADMINS -> adminRecipients.findRecipients(permission);
            };
        } catch (RuntimeException ignored) {
            log.warn("assistant_finding_recipient_failed type={} reason=recipient", type);
            return null;
        }
    }

    private void record(
        AssistantFindingType type, AssistantFindingObservation observation, List<Long> operators,
        Function<AssistantFindingRecordResult, Optional<AssistantFindingAlert>> planAlert
    ) {
        // 3) 상태 반영 → (대기 알림이 있고 수신자 ≥ 1 일 때만) 수신자별 알림 저장 → 알림 표시. 한 트랜잭션, 15초 상한.
        Stored stored;
        try {
            stored = write.execute(status -> {
                var result = states.record(observation);
                if (!result.accepted()) {
                    // 겹친 스캔이 먼저 반영했거나(STALE) 시계가 어긋났다(FUTURE). 아무것도 쓰지 않았다.
                    return new Stored(result.rejection(), List.of());
                }
                var alert = planAlert.apply(result).orElse(null);
                if (alert == null) {
                    return Stored.accepted(List.of());
                }
                if (operators == null || operators.isEmpty()) {
                    // 표시하지 않는다 — alerted_stage 가 null 로 남아 수신자를 읽은 다음 주기에 알린다.
                    log.warn("assistant_finding_alert_deferred type={} reason={} pending={}", type,
                        operators == null ? "recipient" : "no_recipient", alert.alerted().size());
                    return Stored.accepted(List.of());
                }
                var notifications = summaries.fanOut(operators, alert.kind(), alert.severity(), alert.title(), alert.linkPath(),
                    alert.sourceType());
                states.markAlerted(type, alert.alerted());
                return Stored.accepted(notifications);
            });
        } catch (PessimisticLockingFailureException busy) {
            log.info("assistant_finding_scan_skipped type={} reason=scan_busy", type);
            return;
        } catch (RuntimeException ignored) {
            log.warn("assistant_finding_scan_failed type={} reason=storage", type);
            return;
        }
        if (stored == null) {
            log.warn("assistant_finding_scan_failed type={} reason=storage", type);
            return;
        }
        if (stored.rejection() != null) {
            log.info("assistant_finding_scan_skipped type={} reason={}", type,
                stored.rejection() == AssistantFindingRecordResult.Rejection.STALE_OBSERVATION ? "stale" : "future");
            return;
        }
        var saved = stored.notifications();
        log.info("assistant_finding_scan_recorded type={} complete={} seen={} alerts={}", type, observation.complete(), observation.items().size(),
            saved.size());

        // 4) 커밋 뒤 전달. 최선 전달이며 실패해도 저장을 되돌리지 않는다 — 운영자는 알림 목록 조회로 따라잡는다.
        if (saved.isEmpty()) {
            return;
        }
        try {
            push.push(saved);
        } catch (RuntimeException ignored) {
            log.warn("assistant_finding_push_failed type={} reason=postcommit", type);
        }
    }

    /** 저장 트랜잭션의 결과 — 거부 사유(반영했으면 null)와 커밋 뒤 전달할 알림. */
    private record Stored(AssistantFindingRecordResult.Rejection rejection, List<Notification> notifications) {

        static Stored accepted(List<Notification> notifications) {
            return new Stored(null, notifications);
        }
    }

    private void recordSourceFailure(AssistantFindingType type, Instant observedAt, String reason) {
        try {
            write.executeWithoutResult(status -> states.recordSourceFailure(type, observedAt, reason));
        } catch (PessimisticLockingFailureException busy) {
            log.info("assistant_finding_scan_skipped type={} reason=scan_busy", type);
        } catch (RuntimeException ignored) {
            log.warn("assistant_finding_scan_failed type={} reason=storage", type);
        }
    }
}
