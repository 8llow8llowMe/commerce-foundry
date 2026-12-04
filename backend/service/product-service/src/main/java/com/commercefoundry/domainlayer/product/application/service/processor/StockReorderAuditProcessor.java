package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.model.StockReorderAuditAction;
import com.commercefoundry.security.audit.AdminAuditLog;
import org.springframework.stereotype.Component;

/** 설정 값 · 재고 수량은 기록하지 않고, 커밋 결과와 JWT 운영자 · SKU 식별자만 남긴다. */
@Component
public class StockReorderAuditProcessor {

    public void explanationRequested(long actorMemberId, long skuId, boolean succeeded) {
        AdminAuditLog.write(StockReorderAuditAction.STOCK_REORDER_EXPLANATION_REQUEST.name(), actorMemberId, AdminAuditLog.target("sku", skuId), succeeded);
    }

    public void settingSet(long actorMemberId, long skuId, boolean succeeded) {
        AdminAuditLog.write(StockReorderAuditAction.STOCK_REORDER_SETTING_SET.name(), actorMemberId, AdminAuditLog.target("sku", skuId), succeeded);
    }

    public void settingCleared(long actorMemberId, long skuId, boolean succeeded) {
        AdminAuditLog.write(StockReorderAuditAction.STOCK_REORDER_SETTING_CLEAR.name(), actorMemberId, AdminAuditLog.target("sku", skuId), succeeded);
    }
}
