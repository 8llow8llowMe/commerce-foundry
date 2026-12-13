package com.commercefoundry.domainlayer.payment.adapter.out.persistence;

import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 테스트별 롤백으로 데이터를 격리하는 결제 저장소 슬라이스의 PostgreSQL이다.
 * 같은 테스트 JVM에서 주소를 유지하고 JVM이 끝나면 Testcontainers가 정리한다.
 */
final class PaymentRepositoryTestPostgres {

    private static final PostgreSQLContainer INSTANCE = start();

    private PaymentRepositoryTestPostgres() {
    }

    static PostgreSQLContainer instance() {
        return INSTANCE;
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
            .withInitScript("ddl/payment-schema.sql");
        postgres.start();
        return postgres;
    }
}
