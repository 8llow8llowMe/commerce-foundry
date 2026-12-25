package com.commercefoundry.global.config;

import com.commercefoundry.common.config.SwaggerPropertiesConfig;
import com.commercefoundry.global.properties.ClaimManualNoRefundProperties;
import com.commercefoundry.global.properties.ClaimOrderSettlementProperties;
import com.commercefoundry.global.properties.ClaimRefundRecordingAlertProperties;
import com.commercefoundry.global.properties.ClaimUnreconciledRefundProperties;
import com.commercefoundry.global.properties.OrderAutoConfirmationProperties;
import com.commercefoundry.global.properties.OrderCancellationProperties;
import com.commercefoundry.global.properties.OrderPaymentExpiryProperties;
import com.commercefoundry.global.properties.OrderPaymentRestorationProperties;
import com.commercefoundry.global.properties.OrderProperties;
import com.commercefoundry.global.properties.OrderQuantityLimitProperties;
import com.commercefoundry.messaging.config.MessagingPropertiesConfig;
import com.commercefoundry.persistence.config.SnowflakePropertiesConfig;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration
@EnableConfigurationProperties({
    OrderProperties.class, OrderPaymentExpiryProperties.class, OrderAutoConfirmationProperties.class, OrderQuantityLimitProperties.class,
    OrderCancellationProperties.class, OrderPaymentRestorationProperties.class, ClaimRefundRecordingAlertProperties.class,
    ClaimOrderSettlementProperties.class, ClaimManualNoRefundProperties.class, ClaimUnreconciledRefundProperties.class
})
@Import({
    InternalTokenPropertiesConfig.class,
    JwtVerificationPropertiesConfig.class,
    MessagingPropertiesConfig.class,
    SnowflakePropertiesConfig.class,
    SwaggerPropertiesConfig.class
})
public class OrderServicePropertiesConfig {

}
