package com.commercefoundry.domainlayer.picking.application.service;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.DeliveryAdminAuditProcessor;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.response.PickingBatchAdminResponse;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.response.PickingBulkCheckAdminResponse;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.response.PickingHoldingsAdminResponse;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.presenter.PickingBatchAdminPresenter;
import com.commercefoundry.domainlayer.picking.application.command.PickingOrderCheckCommand;
import com.commercefoundry.domainlayer.picking.application.exception.PickingErrorCode;
import com.commercefoundry.domainlayer.picking.application.exception.PickingException;
import com.commercefoundry.domainlayer.picking.application.info.PickingBatchInfo;
import com.commercefoundry.domainlayer.picking.application.info.PickingBulkCheckInfo;
import com.commercefoundry.domainlayer.picking.application.port.in.PickingBatchAdminUseCase;
import com.commercefoundry.domainlayer.picking.application.service.processor.OrderPickingSnapshotProcessor;
import com.commercefoundry.domainlayer.picking.application.service.processor.PickingBarcodeProcessor;
import com.commercefoundry.domainlayer.picking.application.service.processor.PickingBatchProcessor;
import com.commercefoundry.domainlayer.picking.domain.model.PickingBatch;
import com.commercefoundry.domainlayer.picking.domain.model.PickingCheck;
import com.commercefoundry.domainlayer.picking.domain.model.PickingCheckSubmission;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 원격 주문 조회는 트랜잭션 밖에서 하고, 묶음 저장과 검수는 기존 Processor 트랜잭션에서 처리한다. */
@Service
@RequiredArgsConstructor
public class PickingBatchAdminFacade implements PickingBatchAdminUseCase {

    /** 생성 한 요청의 시도 수 상한(처음 포함) — 점유 충돌로 진 시도만 다시 한다. */
    static final int CREATE_ATTEMPTS = 3;

    /**
     * 생성 한 요청에서 새 시도를 시작할 수 있는 마감(요청 시작 기준, 서버 {@link Clock}) — 송장 등록 {@code ShipmentAdminFacade#REQUEST_DEADLINE} 과 같은 이유다.
     * 게이트웨이 {@code response-timeout} 이 10초라 그 뒤의 응답은 운영자에게 닿지 않는다. 마감은 다시 시도하기 전에만 본다: 진행 중인 시도는 끝까지 간다
     * (주문 조회 read timeout 3초 + 트랜잭션 5초) — 마감이 지났으면 진 시도의 {@code DELIVERY_042} 로 끝낸다.
     */
    static final Duration REQUEST_DEADLINE = Duration.ofSeconds(8);

    private final OrderPickingSnapshotProcessor snapshots;
    private final PickingBatchProcessor batches;
    private final PickingBarcodeProcessor barcodes;
    private final PickingBatchAdminPresenter presenter;
    private final DeliveryAdminAuditProcessor audit;
    private final Clock clock;

    /**
     * 같은 주문을 담는 다른 생성과 점유 유일 키에서 부딪힌 시도({@code CONCURRENTLY_CREATED})만 다시 한다 — 진 시도는 Processor 트랜잭션째 롤백됐으므로
     * 트랜잭션을 걸지 않고({@code NEVER}) 시도마다 주문을 다시 읽어 새 트랜잭션에서 판정한다. 점유 사전 조회와 저장이 한 판정이라 adapter {@code REQUIRES_NEW}
     * 대신 Processor 트랜잭션을 시도 단위로 둔다({@code architecture-guide.md} §3 "유니크 키 경합"). 다시 판정하면 먼저 점유된 주문은 제외로 빠진다.
     * 최대 {@link #CREATE_ATTEMPTS} 번 시도하고 {@link #REQUEST_DEADLINE} 이 지나면 새 시도를 시작하지 않는다. 감사는 마지막 결과로 한 번 남긴다.
     */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    public PickingBatchAdminResponse create(List<Long> orderIds, long actorMemberId) {
        PickingBatch batch;
        PickingBatchAdminResponse response;
        try {
            batch = createRetryingContention(orderIds);
            response = presenter.present(new PickingBatchInfo(batch));
        } catch (RuntimeException exception) {
            if (isAuditedFailure(exception)) {
                audit.pickingBatchCreated(actorMemberId, null, false);
            }
            throw exception;
        }
        audit.pickingBatchCreated(actorMemberId, batch.id(), true);
        return response;
    }

    private PickingBatch createRetryingContention(List<Long> orderIds) {
        Instant deadline = clock.instant().plus(REQUEST_DEADLINE);
        for (int attempt = 1; ; attempt++) {
            try {
                return batches.create(snapshots.load(orderIds));
            } catch (PickingException exception) {
                if (exception.getErrorCode() != PickingErrorCode.CONCURRENTLY_CREATED || attempt >= CREATE_ATTEMPTS || !clock.instant().isBefore(deadline)) {
                    throw exception;
                }
            }
        }
    }

    @Override
    public PickingBatchAdminResponse detail(long batchId) {
        return presenter.present(new PickingBatchInfo(batches.detail(batchId)));
    }

    /** 조회만 한다 — 감사를 남기지 않고, 트랜잭션은 Processor 의 읽기 전용 한 번이다. */
    @Override
    public PickingHoldingsAdminResponse holdings(List<Long> orderIds) {
        return presenter.presentHoldings(batches.holdings(orderIds));
    }

    @Override
    public byte[] downloadPickingList(long batchId, long actorMemberId) {
        byte[] csv;
        try {
            csv = presenter.pickingListCsv(new PickingBatchInfo(batches.detail(batchId)));
        } catch (RuntimeException exception) {
            audit.pickingListDownloaded(actorMemberId, batchId, false);
            throw exception;
        }
        audit.pickingListDownloaded(actorMemberId, batchId, true);
        return csv;
    }

    /**
     * 이전 주문의 커밋이 다음 주문의 롤백에 묶이지 않게 한다.
     * 각 프록시 호출이 묶음의 현재 버전을 읽고 기존 단건 검수를 독립 트랜잭션에서 끝낸다.
     */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    public PickingBulkCheckAdminResponse checkBulk(long batchId, List<PickingOrderCheckCommand> items, long actorMemberId) {
        List<PickingBulkCheckInfo.OrderResult> results = new ArrayList<>(items.size());
        PickingBulkCheckAdminResponse response;
        try {
            validateBulkCheck(batchId, items);
            for (PickingOrderCheckCommand item : items) {
                results.add(checkBulkOrder(batchId, item));
            }
            response = presenter.presentBulkCheck(new PickingBulkCheckInfo(batchId, results));
        } catch (RuntimeException exception) {
            if (isAuditedFailure(exception)) {
                audit.pickingBulkChecked(actorMemberId, batchId, false);
            }
            throw exception;
        }
        audit.pickingBulkChecked(actorMemberId, batchId, results.stream().allMatch(PickingBulkCheckInfo.OrderResult::successful));
        return response;
    }

    private void validateBulkCheck(long batchId, List<PickingOrderCheckCommand> items) {
        if (items.isEmpty() || items.stream().map(PickingOrderCheckCommand::orderId).distinct().count() != items.size()
            || items.size() > batches.detail(batchId).orders().size()) {
            throw new PickingException(PickingErrorCode.INVALID_BULK_CHECK);
        }
    }

    /**
     * 주문 하나의 결과 — 버전 충돌({@code 037})과 점유하지 않는 대상({@code 044})은 그 주문의 결과로 남기고 다음 주문으로 간다. 닫힌 묶음({@code 043})을 포함한
     * 나머지 오류는 요청 전체를 끝낸다(앞서 커밋된 주문의 기록은 남는다).
     */
    private PickingBulkCheckInfo.OrderResult checkBulkOrder(long batchId, PickingOrderCheckCommand item) {
        try {
            PickingBatch batch = batches.check(batchId, item.orderId(), item.quantities());
            PickingCheck check = submittedChecks(batch, item.orderId(), PickingCheck.key(item.quantities())).findFirst().orElseThrow();
            return new PickingBulkCheckInfo.Recorded(item.orderId(), check.failure());
        } catch (PickingException exception) {
            return switch (exception.getErrorCode()) {
                case CONCURRENTLY_CHANGED -> new PickingBulkCheckInfo.Conflict(item.orderId());
                case ORDER_NOT_HELD -> new PickingBulkCheckInfo.Rejected(item.orderId(), PickingErrorCode.ORDER_NOT_HELD);
                default -> throw exception;
            };
        }
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public PickingBatchAdminResponse check(long batchId, PickingOrderCheckCommand command, long actorMemberId) {
        PickingBatch batch;
        PickingBatchAdminResponse response;
        PickingCheckSubmission submission;
        try {
            // 상품 서비스 조회를 마친 뒤 기존 묶음 버전 비교로 검수 이력을 저장한다.
            submission = barcodes.resolve(command);
            batch = batches.checkSubmission(batchId, command.orderId(), submission);
            response = presenter.present(new PickingBatchInfo(batch));
        } catch (RuntimeException exception) {
            if (isAuditedFailure(exception)) {
                audit.pickingOrderChecked(actorMemberId, batchId, false);
            }
            throw exception;
        }
        audit.pickingOrderChecked(actorMemberId, batchId, submittedChecks(batch, command.orderId(), submission.key()).anyMatch(PickingCheck::successful));
        return response;
    }

    /**
     * 묶음을 닫는다(#742) — 점유를 풀어 그 주문을 새 묶음에 다시 담을 수 있게 한다. 원격 호출이 없어 쓰기는 Processor 트랜잭션 한 번이고, Facade 는
     * 트랜잭션 없이({@code NEVER}) 커밋 · 롤백이 정해진 뒤 감사를 남긴다. 이미 닫힌 묶음은 쓰지 않고 그 상세로 답한다(감사 SUCCESS).
     * 버전 충돌({@code DELIVERY_037})은 다시 시도하지 않는다 — 먼저 저장된 검수를 운영자가 확인한 뒤 다시 닫는다.
     */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    public PickingBatchAdminResponse close(long batchId, long actorMemberId) {
        PickingBatchAdminResponse response;
        try {
            PickingBatch closed = batches.close(batchId, clock.instant());
            response = presenter.present(new PickingBatchInfo(closed));
        } catch (RuntimeException exception) {
            if (isAuditedFailure(exception)) {
                audit.pickingBatchClosed(actorMemberId, batchId, false);
            }
            throw exception;
        }
        audit.pickingBatchClosed(actorMemberId, batchId, true);
        return response;
    }

    // 재시도라면 마지막 기록 대신 이 요청과 수량이 같은 기록을 사용한다.
    private Stream<PickingCheck> submittedChecks(PickingBatch batch, long orderId, String submitted) {
        return batch.checks().stream().filter(check -> check.orderId() == orderId && check.quantitiesKey().equals(submitted));
    }

    private boolean isAuditedFailure(RuntimeException exception) {
        return !(exception instanceof PickingException pickingException && pickingException.getErrorCode().getHttpStatus() == HttpStatus.BAD_REQUEST);
    }
}
