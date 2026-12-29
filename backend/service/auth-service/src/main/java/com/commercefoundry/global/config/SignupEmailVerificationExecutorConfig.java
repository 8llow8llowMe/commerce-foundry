package com.commercefoundry.global.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
public class SignupEmailVerificationExecutorConfig {

    @Bean(defaultCandidate = false)
    public ThreadPoolTaskExecutor signupEmailVerificationExecutor() {
        return CustomerPasswordResetExecutorConfig.mailExecutor(2, 100, "signup-email-verification-");
    }

    @Bean(defaultCandidate = false)
    public SmartLifecycle signupEmailVerificationExecutorShutdown(
        @Qualifier("signupEmailVerificationExecutor") ThreadPoolTaskExecutor executor) {
        return new CustomerPasswordResetExecutorConfig.DeliveryShutdown(executor, 2);
    }
}
