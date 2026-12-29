package com.commercefoundry.global.config;

import com.commercefoundry.global.properties.MultipartUploadProperties;
import com.commercefoundry.messaging.config.RequiredTopicsVerifier;
import com.commercefoundry.messaging.event.TopicNames;
import com.commercefoundry.storage.client.ObjectStorageClients;
import com.commercefoundry.storage.client.PrivateObjectApprovalClient;
import com.commercefoundry.storage.properties.StorageProperties;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaAdmin;

@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty(name = {"commerce.messaging.enabled", "multipart-upload.enabled", "multipart-upload.scan-result-enabled"})
public class MultipartUploadScanResultConfig {
    public static final String EVENT = "multipart-upload-scan-result";

    @Bean
    RequiredTopicsVerifier multipartUploadScanResultTopicsVerifier(KafkaAdmin kafkaAdmin, TopicNames topicNames) {
        String result = topicNames.topic(EVENT);
        return new RequiredTopicsVerifier(kafkaAdmin, List.of(result, TopicNames.deadLetterTopic(result)));
    }

    @Bean
    PrivateObjectApprovalClient privateObjectApprovalClient(MultipartUploadProperties multipart, StorageProperties publicStorage) {
        multipart.validate(publicStorage);
        Duration timeout = multipart.scanStorageTimeout();
        if (timeout.compareTo(Duration.ofSeconds(10)) < 0 || timeout.compareTo(Duration.ofSeconds(120)) > 0) {
            throw new IllegalArgumentException("검사 승인 저장소의 호출 제한은 10초 이상 120초 이하여야 합니다.");
        }
        var internal = multipart.storageAt(multipart.endpoint());
        var approval = new StorageProperties(true, internal.endpoint(), internal.region(), internal.bucket(), internal.accessKey(),
            internal.secretKey(), internal.publicBaseUrl(), internal.pathStyleAccess(), internal.presignTtl(), internal.connectTimeout(), timeout, timeout);
        return ObjectStorageClients.createPrivateApproval(approval);
    }
}
