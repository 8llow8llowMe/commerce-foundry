package com.commercefoundry.domainlayer.migration.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24ManagedImageS3StorageAdapter;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.RawResponse;
import com.commercefoundry.domainlayer.migration.application.service.processor.ManagedRewriteObjectGateway.Request;
import com.commercefoundry.domainlayer.product.application.port.out.ProductDetailImageDraftPort.Description;
import com.commercefoundry.domainlayer.product.application.port.out.ProductDetailImageDraftPort.Snapshot;
import com.commercefoundry.domainlayer.product.application.service.processor.ManagedRewriteDraftFixture;
import com.commercefoundry.domainlayer.product.application.service.processor.ManagedRewriteDraftFixture.Rewrite;
import com.commercefoundry.storage.client.ObjectStorageClient;
import com.commercefoundry.storage.client.ObjectStorageClients;
import com.commercefoundry.storage.properties.StorageProperties;
import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.URI;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

@Timeout(30)
class Cafe24ManagedImageDraftRoundTripTest {

    private static final String SOURCE_HOST = "catalog-images.example.test";
    private static final String PNG_SOURCE = "https://" + SOURCE_HOST + "/chart.png";
    private static final String JPEG_SOURCE = "https://" + SOURCE_HOST + "/detail.jpg";
    private static final String UNAPPROVED = "https://" + SOURCE_HOST + "/unapproved.png";
    private static final String MEDIA = "https://media.example.test";
    private static final String ALREADY_MANAGED = MEDIA + "/products/migrated/" + "b".repeat(64) + ".webp";
    private static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452");
    private static final byte[] JPEG = HexFormat.of().parseHex("ffd8ffe000104a464946000101");
    private static final String ACCESS = "fixture-access";
    private static final String SECRET = "fixture-secret";
    private static final long CHECKPOINT = 9;

    @Test
    void stagesAndReusesObjectsButCommitsDraftAndCheckpointOnlyAfterBothApprovedReadsSucceed() throws Exception {
        try (var gateway = new ManagedRewriteObjectGateway(); var client = stageClient(gateway.endpoint())) {
            var stage = new Cafe24ManagedImageStageProcessor(
                new Cafe24ManagedImageS3StorageAdapter(client, ManagedRewriteObjectGateway.BUCKET), URI.create(MEDIA));
            var validator = validator();
            var pngInput = validator.fetch(PNG_SOURCE);
            var jpegInput = validator.fetch(JPEG_SOURCE);
            var png = stage.stage(pngInput);
            var jpeg = stage.stage(jpegInput);
            var approvals = Map.of(PNG_SOURCE, png.storageKey(), JPEG_SOURCE, jpeg.storageKey());
            var original = new Snapshot(CHECKPOINT,
                new Description("<p>국문</p>" + img(PNG_SOURCE) + img(UNAPPROVED), "<p>English</p>" + img(JPEG_SOURCE) + img(ALREADY_MANAGED)),
                approvals);
            assertThat(approvals.values()).doesNotHaveDuplicates();
            assertThat(gateway.stored(png.storageKey()).bytes()).containsExactly(PNG);
            assertThat(gateway.stored(jpeg.storageKey()).bytes()).containsExactly(JPEG);
            assertThat(puts(gateway)).hasSize(2).allMatch(put -> "*".equals(put.ifNoneMatch()));

            ObjectStorageClient productClient = productClient(gateway.endpoint());
            try (var productStorage = (AutoCloseable) productClient;
                 var draft = new ManagedRewriteDraftFixture(original, productClient, MEDIA)) {
                gateway.rejectVersionedRangeFor(jpeg.storageKey());
                int beforeFailure = gateway.requests().size();

                assertThatThrownBy(() -> draft.rewrite(CHECKPOINT)).hasMessage("IMAGE_UNCONFIRMED");

                assertThat(draft.snapshot()).isEqualTo(original);
                assertThat(draft.saveAttempts()).isZero();
                assertProductReads(gateway, beforeFailure, png.storageKey(), jpeg.storageKey());

                gateway.rejectVersionedRangeFor(null);
                assertThat(stage.stage(pngInput)).isEqualTo(png);
                assertThat(stage.stage(jpegInput)).isEqualTo(jpeg);
                assertThat(puts(gateway)).hasSize(2);
                int beforeCommit = gateway.requests().size();

                assertThat(draft.rewrite(CHECKPOINT)).isEqualTo(new Rewrite(CHECKPOINT + 1, 2, 1));

                var committed = new Snapshot(CHECKPOINT + 1,
                    new Description("<p>국문</p>" + img(png.publicUrl()) + img(UNAPPROVED),
                        "<p>English</p>" + img(jpeg.publicUrl()) + img(ALREADY_MANAGED)),
                    approvals);
                assertThat(draft.snapshot()).isEqualTo(committed);
                assertThat(draft.saveAttempts()).isOne();
                assertProductReads(gateway, beforeCommit, png.storageKey(), jpeg.storageKey());

                int beforeReplay = gateway.requests().size();
                assertThatThrownBy(() -> draft.rewrite(CHECKPOINT)).hasMessage("CHECKPOINT_CHANGED");
                assertThat(draft.rewrite(CHECKPOINT + 1)).isEqualTo(new Rewrite(CHECKPOINT + 1, 0, 1));
                assertThat(draft.snapshot()).isEqualTo(committed);
                assertThat(draft.saveAttempts()).isOne();
                assertThat(gateway.requests()).hasSize(beforeReplay);
            }
        }
    }

    private static void assertProductReads(ManagedRewriteObjectGateway gateway, int from, String firstKey, String secondKey) {
        List<Request> requests = gateway.requests();
        assertThat(requests.subList(from, requests.size()).stream().filter(request -> request.method().equals("GET")).toList())
            .satisfiesExactly(request -> assertPinnedRange(request, firstKey, gateway),
                request -> assertPinnedRange(request, secondKey, gateway));
        assertThat(requests.subList(from, requests.size())).allSatisfy(request -> {
            assertThat(request.method()).isIn("HEAD", "GET");
            assertThat(request.key()).isIn(firstKey, secondKey);
        });
    }

    private static void assertPinnedRange(Request request, String key, ManagedRewriteObjectGateway gateway) {
        var stored = gateway.stored(key);
        assertThat(request.key()).isEqualTo(key);
        assertThat(request.ifMatch()).isEqualTo(stored.eTag());
        assertThat(request.range()).isEqualTo("bytes=0-" + stored.bytes().length);
    }

    private static List<Request> puts(ManagedRewriteObjectGateway gateway) {
        return gateway.requests().stream().filter(request -> request.method().equals("PUT")).toList();
    }

    private static Cafe24ManagedImageFetchValidator validator() {
        var images = Map.of("/chart.png", PNG, "/detail.jpg", JPEG);
        return new Cafe24ManagedImageFetchValidator(Set.of(SOURCE_HOST), Set.of(PNG_SOURCE, JPEG_SOURCE),
            ignored -> List.of(InetAddress.getByAddress(HexFormat.of().parseHex("97582c0b"))),
            request -> {
                byte[] body = images.get(request.requestTarget());
                return new RawResponse(200, (long) body.length, null, new ByteArrayInputStream(body));
            });
    }

    private static S3Client stageClient(URI endpoint) {
        return S3Client.builder().endpointOverride(endpoint).region(Region.US_EAST_1)
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(ACCESS, SECRET)))
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).expectContinueEnabled(false)
                .chunkedEncodingEnabled(false).build())
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
            .httpClientBuilder(UrlConnectionHttpClient.builder().connectionTimeout(Duration.ofSeconds(2)).socketTimeout(Duration.ofSeconds(3)))
            .overrideConfiguration(config -> config.apiCallTimeout(Duration.ofSeconds(5)).retryStrategy(retry -> retry.maxAttempts(1)))
            .build();
    }

    private static ObjectStorageClient productClient(URI endpoint) {
        return ObjectStorageClients.create(new StorageProperties(true, endpoint.toString(), "us-east-1", ManagedRewriteObjectGateway.BUCKET,
            ACCESS, SECRET, MEDIA, true, Duration.ofMinutes(5), Duration.ofSeconds(2), Duration.ofSeconds(3), Duration.ofSeconds(5)));
    }

    private static String img(String src) {
        return "<img src='" + src + "'>";
    }
}
