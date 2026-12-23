package com.commercefoundry.global.config;

import com.commercefoundry.common.config.SwaggerPropertiesConfig;
import com.commercefoundry.global.properties.SupportAutomaticResolutionMetricsProperties;
import com.commercefoundry.global.properties.SupportBusinessHoursProperties;
import com.commercefoundry.global.properties.SupportFaqAnswerProperties;
import com.commercefoundry.global.properties.SupportRecontactMetricsProperties;
import com.commercefoundry.global.properties.SupportStoreProperties;
import com.commercefoundry.messaging.config.MessagingPropertiesConfig;
import com.commercefoundry.persistence.config.SnowflakePropertiesConfig;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration
@EnableConfigurationProperties({SupportStoreProperties.class, SupportBusinessHoursProperties.class, SupportRecontactMetricsProperties.class,
    SupportAutomaticResolutionMetricsProperties.class, SupportFaqAnswerProperties.class})
@Import({
    InternalTokenPropertiesConfig.class,
    JwtVerificationPropertiesConfig.class,
    MessagingPropertiesConfig.class,
    SnowflakePropertiesConfig.class,
    SwaggerPropertiesConfig.class
})
public class SupportServicePropertiesConfig {

}
