package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:manual-refund-reconciliation;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;INIT=CREATE SCHEMA IF NOT EXISTS orders",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
class ManualRefundReconciliationH2Test extends ManualRefundReconciliationPersistenceContract {
}
