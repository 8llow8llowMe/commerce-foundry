package com.commercefoundry.global.config;

import com.commercefoundry.common.config.SwaggerPropertiesConfig;
import com.commercefoundry.global.properties.AdminAuditRetentionProperties;
import com.commercefoundry.global.properties.AdminOtpProperties;
import com.commercefoundry.global.properties.AdminSeedProperties;
import com.commercefoundry.global.properties.AgreementProperties;
import com.commercefoundry.global.properties.AuthLoginGuardProperties;
import com.commercefoundry.global.properties.AuthTokenProperties;
import com.commercefoundry.global.properties.CustomerPasswordResetProperties;
import com.commercefoundry.global.properties.OperatorRoleProperties;
import com.commercefoundry.global.properties.ShippingAddressProperties;
import com.commercefoundry.global.properties.SignupEmailVerificationProperties;
import com.commercefoundry.global.properties.WithdrawalProperties;
import com.commercefoundry.messaging.config.MessagingPropertiesConfig;
import com.commercefoundry.persistence.config.SnowflakePropertiesConfig;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.issuer.JwtIssuerPropertiesConfig;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration
@Import({
    InternalTokenPropertiesConfig.class,
    JwtIssuerPropertiesConfig.class,
    JwtVerificationPropertiesConfig.class,
    MessagingPropertiesConfig.class,
    SnowflakePropertiesConfig.class,
    SwaggerPropertiesConfig.class
})
@EnableConfigurationProperties({
    com.commercefoundry.global.properties.AdminPasswordResetProperties.class,
    AdminAuditRetentionProperties.class,
    AdminOtpProperties.class,
    AdminSeedProperties.class,
    AgreementProperties.class,
    AuthLoginGuardProperties.class,
    AuthTokenProperties.class,
    CustomerPasswordResetProperties.class,
    com.commercefoundry.global.properties.MarketingConsentProperties.class,
    OperatorRoleProperties.class,
    com.commercefoundry.global.properties.SocialLoginProperties.class,
    ShippingAddressProperties.class,
    SignupEmailVerificationProperties.class,
    WithdrawalProperties.class
})
public class AuthServicePropertiesConfig {

}
