package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.mediaupload.adapter.out.storage.MediaStorageAdapter;
import com.commercefoundry.domainlayer.mediaupload.domain.model.MediaFormat;
import com.commercefoundry.domainlayer.mediaupload.domain.model.MediaUploadKey;
import com.commercefoundry.global.media.MediaUrlPolicy;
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
import software.amazon.awssdk.services.s3.model.BucketVersioningStatus;
import software.amazon.awssdk.services.s3.model.ObjectVersion;

/** Actual signed PUT and anonymous products/media GET for image (#508) and MP4 (#796). Magic fixtures are not fully decodable media. */
@Testcontainers
@EnabledWithDockerOrOnCi
class MediaStorageRoundTripTest {
    private static final String ACCESS = "test-access-key";
    private static final String SECRET = "test-secret-key";
    @Container
    static final GenericContainer<?> MINIO = new GenericContainer<>(
        DockerImageName.parse("bitnamilegacy/minio@sha256:6dabb4a2088c9a79908de3bc05f4586c23ad2182c8908e7e3acbf61c1467fb20"))
        .withCreateContainerCmdModifier(command -> command.withEntrypoint("minio"))
        .withCommand("server", "/tmp/minio-data", "--address", ":9000")
        .withEnv("MINIO_ROOT_USER", ACCESS).withEnv("MINIO_ROOT_PASSWORD", SECRET).withEnv("MINIO_CI_CD", "on")
        .withExposedPorts(9000)
        .waitingFor(Wait.forHttp("/minio/health/ready").forPort(9000).withStartupTimeout(Duration.ofMinutes(2)));

    @Test
    void signedUploadConfirmsIntoPublicProductsNamespaceAndKeepsPrivateSource() throws Exception {
        byte[] bytes = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13};
        roundTrip("media-roundtrip", new MediaUploadKey(UUID.randomUUID(), MediaFormat.PNG), bytes);
    }

    @Test
    void signedMp4UploadConfirmsIntoSamePublicNamespaceAsVideoMp4() throws Exception {
        // ffmpeg-shaped ftyp (isom, minor 0x200, isom iso2 avc1 mp41) followed by an empty free box.
        byte[] bytes = {0, 0, 0, 32, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 0, 0, 2, 0,
            'i', 's', 'o', 'm', 'i', 's', 'o', '2', 'a', 'v', 'c', '1', 'm', 'p', '4', '1',
            0, 0, 0, 8, 'f', 'r', 'e', 'e'};
        roundTrip("media-roundtrip-video", new MediaUploadKey(UUID.randomUUID(), MediaFormat.MP4), bytes);
    }

    private static void roundTrip(String bucket, MediaUploadKey key, byte[] bytes) throws Exception {
        try (var relay = new LoopbackTcpRelay(MINIO.getHost(), MINIO.getMappedPort(9000))) {
            roundTripAgainst(relay.endpoint(), bucket, key, bytes);
        }
    }

    private static void roundTripAgainst(String endpoint, String bucket, MediaUploadKey key, byte[] bytes) throws Exception {
        String publicBase = endpoint + "/" + bucket;
        var properties = new StorageProperties(true, endpoint, "us-east-1", bucket, ACCESS, SECRET, publicBase, true,
            Duration.ofMinutes(5), Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofSeconds(60));
        ObjectStorageClient real = ObjectStorageClients.create(properties);
        try (S3Client inspector = S3Client.builder().endpointOverride(URI.create(endpoint)).region(Region.US_EAST_1)
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(ACCESS, SECRET))).forcePathStyle(true)
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED).build();
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            inspector.createBucket(request -> request.bucket(bucket));
            inspector.putBucketVersioning(request -> request.bucket(bucket)
                .versioningConfiguration(configuration -> configuration.status(BucketVersioningStatus.ENABLED)));
            inspector.putBucketPolicy(request -> request.bucket(bucket).policy("""
                {"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"AWS":["*"]},
                "Action":["s3:GetObject"],"Resource":["arn:aws:s3:::%s/products/*"]}]}
                """.formatted(bucket)));
            var adapter = new MediaStorageAdapter(real, MediaUrlPolicy.of(publicBase));
            var ticket = adapter.issue(7, key, bytes.length);
            var put = HttpRequest.newBuilder(URI.create(ticket.uploadUrl())).timeout(Duration.ofSeconds(30))
                .method(ticket.method(), HttpRequest.BodyPublishers.ofByteArray(bytes));
            ticket.headers().forEach(put::header);
            assertThat(http.send(put.build(), HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
            var confirmed = adapter.confirm(7, key);
            assertThat(confirmed.contentType()).isEqualTo(key.format().getContentType());
            assertThat(confirmed.publicUrl()).contains("/products/media/7/" + key.id() + "/").endsWith("." + key.format().getExtension());
            assertThat(adapter.confirm(7, key).publicUrl()).isEqualTo(confirmed.publicUrl());
            var publicGet = http.send(HttpRequest.newBuilder(URI.create(confirmed.publicUrl())).timeout(Duration.ofSeconds(30)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
            assertThat(publicGet.statusCode()).isEqualTo(200);
            assertThat(publicGet.body()).isEqualTo(bytes);
            assertThat(publicGet.headers().firstValue("Content-Type")).contains(key.format().getContentType());
            assertThat(publicGet.headers().firstValue("Cache-Control")).contains(MediaStorageAdapter.CACHE_CONTROL);
            var sourceGet = HttpRequest.newBuilder(URI.create(publicBase + "/" + key.sourceKey(7)))
                .timeout(Duration.ofSeconds(30)).GET().build();
            assertThat(http.send(sourceGet, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
            String sourceKey = key.sourceKey(7);
            assertThat(real.head(sourceKey)).isPresent();
            // 객체의 삭제 마커와 버전 이력을 실제 MinIO에서 확인한다.
            var sourceHistory = inspector.listObjectVersions(request -> request.bucket(bucket).prefix(sourceKey));
            assertThat(sourceHistory.versions()).extracting(ObjectVersion::key).containsExactly(sourceKey);
            assertThat(sourceHistory.deleteMarkers()).isEmpty();
        } finally {
            if (real instanceof AutoCloseable closeable) {
                closeable.close();
            }
        }
    }
}
