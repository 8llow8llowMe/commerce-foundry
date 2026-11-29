package com.commercefoundry.domainlayer.settlement.adapter.out.persistence;

import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

/** H2(PostgreSQL 모드, Hibernate create-drop) — Docker 없는 로컬에서도 계약을 돌린다. 다른 컨텍스트와 DB 를 나누지 않게 이름을 따로 둔다. */
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:payment-settlement;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
    + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS payment")
class SettlementPersistenceH2Test extends SettlementPersistenceContract {
}
