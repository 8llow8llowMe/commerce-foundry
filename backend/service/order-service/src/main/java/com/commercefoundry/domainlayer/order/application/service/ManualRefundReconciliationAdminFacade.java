package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.item.ManualRefundReconciliationAdminItem;
import com.commercefoundry.domainlayer.order.adapter.in.admin.presenter.ManualRefundReconciliationAdminPresenter;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.exception.OrderFieldValidationException;
import com.commercefoundry.domainlayer.order.application.exception.OrderValidationMessage;
import com.commercefoundry.domainlayer.order.application.port.in.ManualRefundReconciliationAdminUseCase;
import com.commercefoundry.domainlayer.order.application.service.processor.ManualRefundReconciliationAdminProcessor;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.security.audit.AdminAuditLog;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Slf4j
@Service
@RequiredArgsConstructor
public class ManualRefundReconciliationAdminFacade implements ManualRefundReconciliationAdminUseCase {
    private final ManualRefundReconciliationAdminProcessor processor;
    private final ManualRefundReconciliationAdminPresenter presenter;

    @Override
    public PageResponse<ManualRefundReconciliationAdminItem> list(int page, int size, long adminId) {
        if ((long) page * size > Integer.MAX_VALUE) {
            String[] message = OrderValidationMessage.CLAIM_PAGE_OFFSET_RANGE.split(":", 2);
            throw new OrderFieldValidationException(List.of(new OrderFieldValidationException.Violation(message[0], "page", message[1])));
        }
        try {
            var response = presenter.toResponse(processor.list(page, size));
            AdminAuditLog.write("CLAIM_REFUND_RECONCILIATION_SEARCH", adminId, "manual-refund-reconciliations", true);
            return response;
        } catch (DataAccessException | TransactionException exception) {
            OrderErrorCode error = OrderErrorCode.MANUAL_REFUND_OBSERVATION_UNAVAILABLE;
            log.warn("manual refund reconciliation list unavailable. code={}, causeType={}", error.getCode(), exception.getClass().getSimpleName());
            throw new OrderException(error);
        }
    }
}
