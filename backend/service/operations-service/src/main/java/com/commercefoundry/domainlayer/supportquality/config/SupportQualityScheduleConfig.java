package com.commercefoundry.domainlayer.supportquality.config;

import java.time.LocalTime;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SupportQualityScheduleConfig.Schedule.class)
public class SupportQualityScheduleConfig {

    @ConfigurationProperties("operations.support-quality.schedule")
    public record Schedule(@DefaultValue("false") boolean enabled, @DefaultValue("00:05") LocalTime dailyAt) {
    }
}
