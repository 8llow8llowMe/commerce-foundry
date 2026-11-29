package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.SkuReorderSettingResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.presenter.StockReorderAdminPresenter;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderException;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderAdminUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.StockReorderAuditProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.StockReorderSettingProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class StockReorderAdminFacade implements StockReorderAdminUseCase {

    private final StockReorderSettingProcessor processor;
    private final StockReorderAuditProcessor auditProcessor;
    private final StockReorderAdminPresenter presenter;

    @Override
    @Transactional(readOnly = true)
    public SkuReorderSettingResponse getSetting(long skuId) {
        return presenter.toSettingResponse(processor.getSetting(skuId));
    }

    @Override
    @Transactional(timeout = 5)
    public SkuReorderSettingResponse setSetting(long skuId, Integer leadTimeDays, Long incomingQuantity, long actorMemberId) {
        boolean succeeded = false;
        try {
            SkuReorderSettingResponse response = presenter.toSettingResponse(processor.setSetting(skuId, leadTimeDays, incomingQuantity));
            succeeded = true;
            return response;
        } catch (QueryTimeoutException | TransactionTimedOutException | PessimisticLockingFailureException exception) {
            throw new StockReorderException(StockReorderErrorCode.SETTING_BUSY, exception);
        } finally {
            auditProcessor.settingSet(actorMemberId, skuId, succeeded);
        }
    }

    @Override
    @Transactional(timeout = 5)
    public void clearSetting(long skuId, long actorMemberId) {
        boolean succeeded = false;
        try {
            processor.clearSetting(skuId);
            succeeded = true;
        } catch (QueryTimeoutException | TransactionTimedOutException | PessimisticLockingFailureException exception) {
            throw new StockReorderException(StockReorderErrorCode.SETTING_BUSY, exception);
        } finally {
            auditProcessor.settingCleared(actorMemberId, skuId, succeeded);
        }
    }
}
