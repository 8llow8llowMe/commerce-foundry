package com.commercefoundry.support;

import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 테스트별 롤백으로 데이터를 격리하는 배송 저장소 슬라이스의 PostgreSQL이다.
 * Spring 컨텍스트가 살아 있는 동안 같은 주소를 유지하고, 테스트 JVM이 끝나면 Testcontainers가 정리한다.
 */
public final class DeliveryRepositoryPostgres {

    private static final PostgreSQLContainer INSTANCE = start();

    private DeliveryRepositoryPostgres() {
    }

    public static PostgreSQLContainer instance() {
        return INSTANCE;
    }

    private static PostgreSQLContainer start() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
            .withInitScript("ddl/delivery-schema.sql");
        postgres.start();
        return postgres;
    }
}
