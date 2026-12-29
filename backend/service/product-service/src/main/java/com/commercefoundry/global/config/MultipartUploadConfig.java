package com.commercefoundry.global.config;

import com.commercefoundry.global.properties.MultipartUploadProperties;
import com.commercefoundry.global.properties.MultipartUploadRetentionProperties;
import com.commercefoundry.storage.client.MultipartObjectStorageClient;
import com.commercefoundry.storage.client.ObjectStorageClients;
import com.commercefoundry.storage.properties.StorageProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
@EnableConfigurationProperties({MultipartUploadProperties.class, MultipartUploadRetentionProperties.class})
public class MultipartUploadConfig {

    @Bean(defaultCandidate = false)
    @ConditionalOnProperty(prefix = "multipart-upload", name = "enabled", havingValue = "true")
    public ThreadPoolTaskScheduler multipartUploadTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("multipart-upload-cleanup-");
        return scheduler;
    }

    @Bean(defaultCandidate = false)
    @ConditionalOnProperty(name = MultipartUploadRetentionProperties.ENABLED, havingValue = "true")
    public ThreadPoolTaskScheduler multipartUploadRetentionTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("multipart-upload-retention-");
        return scheduler;
    }

    @Bean
    @ConditionalOnProperty(prefix = "multipart-upload", name = "enabled", havingValue = "true")
    public MultipartObjectStorageClient multipartObjectStorageClient(MultipartUploadProperties properties, StorageProperties publicStorage) {
        properties.validate(publicStorage);
        return ObjectStorageClients.createMultipart(properties.storageAt(properties.endpoint()), properties.storageAt(properties.presignEndpoint()));
    }
}
