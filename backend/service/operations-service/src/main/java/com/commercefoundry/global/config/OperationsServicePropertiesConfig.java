package com.commercefoundry.global.config;

import com.commercefoundry.ai.config.AiPropertiesConfig;
import com.commercefoundry.common.config.SwaggerPropertiesConfig;
import com.commercefoundry.global.properties.AiUsageInternalProperties;
import com.commercefoundry.global.properties.AiUsageProperties;
import com.commercefoundry.global.properties.AssistantFindingExplanationProperties;
import com.commercefoundry.global.properties.AssistantSalesInquiryProperties;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.global.properties.NotificationProperties;
import com.commercefoundry.global.properties.OnboardingProperties;
import com.commercefoundry.global.properties.OperationsAssistantProperties;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.global.properties.SalesReportScheduleProperties;
import com.commercefoundry.messaging.config.MessagingPropertiesConfig;
import com.commercefoundry.persistence.config.SnowflakePropertiesConfig;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration
@Import({
    AiPropertiesConfig.class,
    InternalTokenPropertiesConfig.class,
    JwtVerificationPropertiesConfig.class,
    MessagingPropertiesConfig.class,
    SnowflakePropertiesConfig.class,
    SwaggerPropertiesConfig.class
})
@EnableConfigurationProperties({
    AiUsageProperties.class, AiUsageInternalProperties.class, AssistantFindingExplanationProperties.class, AssistantSalesInquiryProperties.class,
    JobProperties.class, NotificationProperties.class, OnboardingProperties.class, OperationsAssistantProperties.class, SalesReportProperties.class,
    SalesReportScheduleProperties.class
})
public class OperationsServicePropertiesConfig {

}
