package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import com.commercefoundry.domainlayer.order.application.service.processor.SharedShippingAddressGroupProcessor;
import com.commercefoundry.domainlayer.order.support.SharedShippingAddressGroupQueryContract;
import com.commercefoundry.global.config.OrderServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 엔티티로 만든 H2 스키마(check 제약 포함)에서 같은 배송지 묶음 집계 계약을 본다 (#224). */
@DataJpaTest
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:shared-shipping-address-group;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS orders",
    "spring.jpa.properties.hibernate.default_schema=orders", "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.jpa.properties.hibernate.generate_statistics=true"
})
@Import({OrderServiceFeaturesConfig.class, QuerydslConfigurer.class, SharedShippingAddressGroupQueryAdapter.class,
    SharedShippingAddressGroupProcessor.class, SharedShippingAddressGroupQueryContract.FixedClock.class})
class SharedShippingAddressGroupH2Test extends SharedShippingAddressGroupQueryContract {
}
