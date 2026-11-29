package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.custom.OrderSalesSummaryCustomRepositoryImpl;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderSalesSummaryProcessor;
import com.commercefoundry.domainlayer.order.support.OrderReturnTestConfig;
import com.commercefoundry.domainlayer.order.support.OrderSalesSummaryQueryContract;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:order-sales-summary;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS orders",
    "spring.jpa.properties.hibernate.default_schema=orders", "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false", "commerce.messaging.enabled=false"
})
@Import({OrderReturnTestConfig.class, QuerydslConfigurer.class, OrderSalesSummaryCustomRepositoryImpl.class, OrderSalesSummaryQueryAdapter.class,
    OrderSalesSummaryProcessor.class})
class OrderSalesSummaryH2Test extends OrderSalesSummaryQueryContract {
}
