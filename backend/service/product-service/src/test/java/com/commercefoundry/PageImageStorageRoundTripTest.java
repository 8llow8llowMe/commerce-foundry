package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.pagedocument.adapter.out.storage.PageImageStorageAdapter;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageFormat;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageUploadKey;
import com.commercefoundry.storage.client.ObjectStorageClient;
import com.commercefoundry.storage.client.ObjectStorageClients;
import com.commercefoundry.storage.properties.StorageProperties;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.LoopbackTcpRelay;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * 페이지 이미지 (#75) 의 실제 서명 PUT → 확정 COPY → 인증 읽기. 공개 상품 미디어와 같은 버킷 · 같은 products/* 익명 GET 정책에서
 * 확정 객체(page-media/*)와 원본(uploads/page-media/*)이 익명에게 403 인지 본다. magic-byte fixture 라 전체 이미지 디코딩은 아니다.
 */
@Testcontainers
@EnabledWithDockerOrOnCi
class PageImageStorageRoundTripTest {
    private static final String ACCESS = "test-access-key";
    private static final String SECRET = "test-secret-key";
    private static final String BUCKET = "page-image-roundtrip";
    private static final long PAGE = 11L;
    private static final long ACTOR = 7L;
    @Container
    static final GenericContainer<?> MINIO = new GenericContainer<>(
        DockerImageName.parse("bitnamilegacy/minio@sha256:6dabb4a2088c9a79908de3bc05f4586c23ad2182c8908e7e3acbf61c1467fb20"))
        .withCreateContainerCmdModifier(command -> command.withEntrypoint("minio"))
        .withCommand("server", "/tmp/minio-data", "--address", ":9000")
        .withEnv("MINIO_ROOT_USER", ACCESS).withEnv("MINIO_ROOT_PASSWORD", SECRET).withEnv("MINIO_CI_CD", "on")
        .withExposedPorts(9000)
        .waitingFor(Wait.forHttp("/minio/health/ready").forPort(9000).withStartupTimeout(Duration.ofMinutes(2)));

    @Test
    void confirmedPageImagesAndTheirSourcesStayPrivateUnderThePublicProductsPolicy() throws Exception {
        try (var relay = new LoopbackTcpRelay(MINIO.getHost(), MINIO.getMappedPort(9000))) {
            roundTripAgainst(relay.endpoint());
        }
    }

    private static void roundTripAgainst(String endpoint) throws Exception {
        byte[] bytes = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13};
        String publicBase = endpoint + "/" + BUCKET;
        var properties = new StorageProperties(true, endpoint, "us-east-1", BUCKET, ACCESS, SECRET, publicBase, true,
            Duration.ofMinutes(5), Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofSeconds(60));
        ObjectStorageClient real = ObjectStorageClients.create(properties);
        try (S3Client inspector = S3Client.builder().endpointOverride(URI.create(endpoint)).region(Region.US_EAST_1)
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(ACCESS, SECRET))).forcePathStyle(true)
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED).build();
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            inspector.createBucket(request -> request.bucket(BUCKET));
            inspector.putBucketPolicy(request -> request.bucket(BUCKET).policy("""
                {"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"AWS":["*"]},
                "Action":["s3:GetObject"],"Resource":["arn:aws:s3:::%s/products/*"]}]}
                """.formatted(BUCKET)));
            var adapter = new PageImageStorageAdapter(real);
            var key = new PageImageUploadKey(UUID.randomUUID(), PageImageFormat.PNG);

            var ticket = adapter.issue(PAGE, ACTOR, key, bytes.length);
            var put = HttpRequest.newBuilder(URI.create(ticket.uploadUrl())).timeout(Duration.ofSeconds(30))
                .method(ticket.method(), HttpRequest.BodyPublishers.ofByteArray(bytes));
            ticket.headers().forEach(put::header);
            assertThat(http.send(put.build(), HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);

            var stored = adapter.copyToPage(PAGE, ACTOR, key);
            assertThat(stored.objectKey()).matches("page-media/" + PAGE + "/[0-9a-f]{64}\\.png");
            assertThat(stored.contentLength()).isEqualTo(bytes.length);
            assertThat(adapter.copyToPage(PAGE, ACTOR, key).objectKey()).isEqualTo(stored.objectKey());
            var copy = inspector.headObject(request -> request.bucket(BUCKET).key(stored.objectKey()));
            assertThat(copy.contentType()).isEqualTo("image/png");
            assertThat(copy.cacheControl()).isEqualTo(PageImageStorageAdapter.CACHE_CONTROL);
            assertThat(adapter.read(stored.objectKey(), bytes.length)).hasValue(bytes);

            String sourceKey = key.sourceKey(PAGE, ACTOR);
            assertThat(real.head(sourceKey)).isPresent();
            assertThat(anonymousGet(http, publicBase + "/" + stored.objectKey())).isEqualTo(403);
            assertThat(anonymousGet(http, publicBase + "/" + sourceKey)).isEqualTo(403);
            // 같은 정책에서 products/* 는 익명으로 열린다 — 위의 403 이 정책 밖이라서임을 대조한다
            real.put("products/media/control.png", bytes, "image/png", null);
            assertThat(anonymousGet(http, publicBase + "/products/media/control.png")).isEqualTo(200);
        } finally {
            if (real instanceof AutoCloseable closeable) {
                closeable.close();
            }
        }
    }

    private static int anonymousGet(HttpClient http, String url) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).GET().build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
