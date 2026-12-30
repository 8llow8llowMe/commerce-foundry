package com.commercefoundry.domainlayer.migration.adapter.out.client.storage;

import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24StagedImageStoragePort;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.storage.properties.StorageProperties;
import java.net.URI;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/** #678 D5 공개 이미지 버킷과 비공개 준비 버킷 접속. 기능을 켠 경우에만 만들고, 설정이 빠졌으면 여기서 기동을 멈춘다. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(Cafe24DetailImageProperties.class)
public class Cafe24DetailImageStorageConfig {

    static final String S3_CLIENT = "cafe24DetailImageS3Client";
    static final String STAGING_S3_CLIENT = "cafe24StagedImageS3Client";
    static final String STAGING_S3_PRESIGNER = "cafe24StagedImageS3Presigner";

    /** 다른 기능이 타입으로 주입받지 않게 기본 후보에서 뺀다. */
    @Bean(name = S3_CLIENT, destroyMethod = "close", defaultCandidate = false)
    @ConditionalOnProperty(prefix = Cafe24DetailImageProperties.PREFIX, name = "enabled", havingValue = "true")
    S3Client cafe24DetailImageS3Client(Cafe24DetailImageProperties properties, StorageProperties resultStorage) {
        properties.requireUsable(resultStorage);
        return client(properties.storage());
    }

    @Bean
    @ConditionalOnProperty(prefix = Cafe24DetailImageProperties.PREFIX, name = "enabled", havingValue = "true")
    Cafe24ManagedImageStoragePort cafe24ManagedImageStoragePort(@Qualifier(S3_CLIENT) S3Client client, Cafe24DetailImageProperties properties) {
        return new Cafe24ManagedImageS3StorageAdapter(client, properties.storage().bucket());
    }

    /** 준비 버킷은 접속과 키를 따로 받는다. 접속 빈들은 만드는 순서가 정해져 있지 않아 설정 검사를 여기서도 한다. */
    @Bean(name = STAGING_S3_CLIENT, destroyMethod = "close", defaultCandidate = false)
    @ConditionalOnProperty(prefix = Cafe24DetailImageProperties.PREFIX, name = "enabled", havingValue = "true")
    S3Client cafe24StagedImageS3Client(Cafe24DetailImageProperties properties, StorageProperties resultStorage) {
        properties.requireUsable(resultStorage);
        return client(properties.stagingStorage());
    }

    /** 운영자 확인 주소의 서명. 준비 버킷 접속만 쓴다. 로컬 계산이라 네트워크 · 시간 제한 설정이 없다. */
    @Bean(name = STAGING_S3_PRESIGNER, destroyMethod = "close", defaultCandidate = false)
    @ConditionalOnProperty(prefix = Cafe24DetailImageProperties.PREFIX, name = "enabled", havingValue = "true")
    S3Presigner cafe24StagedImageS3Presigner(Cafe24DetailImageProperties properties, StorageProperties resultStorage) {
        properties.requireUsable(resultStorage);
        var storage = properties.stagingStorage();
        return S3Presigner.builder()
            .endpointOverride(URI.create(storage.endpoint()))
            .region(Region.of(storage.region()))
            .credentialsProvider(credentials(storage))
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(storage.pathStyleAccess()).build())
            .build();
    }

    @Bean
    @ConditionalOnProperty(prefix = Cafe24DetailImageProperties.PREFIX, name = "enabled", havingValue = "true")
    Cafe24StagedImageStoragePort cafe24StagedImageStoragePort(@Qualifier(STAGING_S3_CLIENT) S3Client client,
                                                              @Qualifier(STAGING_S3_PRESIGNER) S3Presigner presigner, Cafe24DetailImageProperties properties) {
        return new Cafe24StagedImageS3StorageAdapter(client, presigner, properties.stagingStorage().bucket());
    }

    private static S3Client client(Cafe24DetailImageProperties.Storage storage) {
        return S3Client.builder()
            .endpointOverride(URI.create(storage.endpoint()))
            .region(Region.of(storage.region()))
            .credentialsProvider(credentials(storage))
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(storage.pathStyleAccess()).expectContinueEnabled(false)
                .chunkedEncodingEnabled(false).build())
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
            .httpClientBuilder(UrlConnectionHttpClient.builder().connectionTimeout(storage.connectTimeout()).socketTimeout(storage.readTimeout()))
            // SDK 재시도를 끈다. 불명확한 쓰기 뒤에는 어댑터의 HEAD 부터 다시 시작해야 하고, 그 재시도는 작업이 맡는다.
            .overrideConfiguration(override -> override.apiCallTimeout(storage.apiCallTimeout()).retryStrategy(retry -> retry.maxAttempts(1)))
            .build();
    }

    private static StaticCredentialsProvider credentials(Cafe24DetailImageProperties.Storage storage) {
        return StaticCredentialsProvider.create(AwsBasicCredentials.create(storage.accessKey(), storage.secretKey()));
    }
}
