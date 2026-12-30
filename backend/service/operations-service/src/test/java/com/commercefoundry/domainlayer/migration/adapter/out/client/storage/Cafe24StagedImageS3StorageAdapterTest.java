package com.commercefoundry.domainlayer.migration.adapter.out.client.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24LoopbackObjectStorage.Request;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

/** 비공개 준비 어댑터의 키 범위와 쓰기 조건. 요청 방식은 공개 어댑터를 그대로 쓴다({@code Cafe24ManagedImageS3StorageRoundTripTest}). */
@Timeout(30)
class Cafe24StagedImageS3StorageAdapterTest {

    private static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452");
    private static final String FILE = Cafe24LoopbackObjectStorage.sha256(PNG) + ".png";
    private static final String STAGED_KEY = "cafe24-detail-image-staging/42/" + FILE;
    private static final String PUBLISHED_KEY = "products/migrated/" + FILE;
    private static final String ETAG = "\"" + Cafe24LoopbackObjectStorage.sha256(PNG) + "\"";

    private static final Duration TTL = Duration.ofSeconds(60);

    private Cafe24LoopbackObjectStorage server;
    private Cafe24StagedImageS3StorageAdapter staged;

    @BeforeEach
    void start() throws IOException {
        server = new Cafe24LoopbackObjectStorage("staging-fixture");
        staged = new Cafe24StagedImageS3StorageAdapter(server.client(), server.presigner(), "staging-fixture");
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void stagingAdapterRefusesPublishedKeysAndPublishedAdapterRefusesStagingKeys() {
        var published = new Cafe24ManagedImageS3StorageAdapter(server.client(), "staging-fixture");

        assertThatIllegalArgumentException().isThrownBy(() -> staged.head(PUBLISHED_KEY));
        assertThatIllegalArgumentException().isThrownBy(() -> staged.putIfAbsent(PUBLISHED_KEY, PNG, "image/png"));
        assertThatIllegalArgumentException().isThrownBy(() -> staged.read(PUBLISHED_KEY, PNG.length, ETAG));
        assertThatIllegalArgumentException().isThrownBy(() -> staged.signView(PUBLISHED_KEY, "image/png", TTL));
        assertThatIllegalArgumentException().isThrownBy(() -> published.head(STAGED_KEY));
        assertThatIllegalArgumentException().isThrownBy(() -> published.putIfAbsent(STAGED_KEY, PNG, "image/png"));
        assertThatIllegalArgumentException().isThrownBy(() -> published.read(STAGED_KEY, PNG.length, ETAG));
        assertThat(server.requests()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"cafe24-detail-image-staging/", "cafe24-detail-image-staging/0/", "cafe24-detail-image-staging/042/", "cafe24-detail-image-staging/-1/",
        "cafe24-detail-image-staging/42/43/", "cafe24-detail-image-staging/../products/migrated/", "job-results/42/"})
    void refusesKeysOutsideAJobPrefix(String prefix) {
        assertThatIllegalArgumentException().isThrownBy(() -> staged.putIfAbsent(prefix + FILE, PNG, "image/png"));
        assertThatIllegalArgumentException().isThrownBy(() -> staged.signView(prefix + FILE, "image/png", TTL));
        assertThat(server.requests()).isEmpty();
    }

    @Test
    void stagingWritesAreConditionalAndNeverOverwrite() {
        byte[] other = HexFormat.of().parseHex("89504e470d0a1a0a02");
        assertThat(staged.head(STAGED_KEY)).isEmpty();
        staged.putIfAbsent(STAGED_KEY, PNG, "image/png");
        staged.putIfAbsent(STAGED_KEY, other, "image/png");

        assertThat(server.requests()).filteredOn(request -> request.method().equals("PUT")).hasSize(2).extracting(Request::ifNoneMatch).containsOnly("*");
        assertThat(server.created()).isEqualTo(List.of(STAGED_KEY));
        var version = staged.head(STAGED_KEY).orElseThrow();
        assertThat(staged.read(STAGED_KEY, PNG.length, version.eTag())).isEqualTo(PNG);
    }

    @Test
    void hidesStorageDetailsWhenAnAnswerCannotBeConfirmed() {
        server.failWhen(request -> true);

        assertThatThrownBy(() -> staged.head(STAGED_KEY)).isInstanceOf(IllegalStateException.class).hasMessage("D5 관리 객체를 확인할 수 없습니다.").hasNoCause();
        assertThatThrownBy(() -> staged.putIfAbsent(STAGED_KEY, PNG, "image/png")).hasMessage("D5 관리 객체를 확인할 수 없습니다.").hasNoCause();
    }

    @ParameterizedTest
    @CsvSource({"png, image/png, 60", "jpg, image/jpeg, 45", "webp, image/webp, 1"})
    void signedViewCarriesImageTypeAttachmentNoStoreAndExpiry(String extension, String contentType, int seconds) {
        String key = STAGED_KEY.replace(".png", "." + extension);

        var view = staged.signView(key, contentType, Duration.ofSeconds(seconds));

        URI url = URI.create(view.url());
        assertThat(url.getScheme() + "://" + url.getAuthority()).isEqualTo(server.endpoint());
        assertThat(url.getPath()).isEqualTo("/staging-fixture/" + key);
        var query = query(url);
        // host 말고 다른 헤더에 서명하면 브라우저가 주소만으로 열 수 없다.
        assertThat(query).containsEntry("response-content-type", contentType).containsEntry("response-content-disposition", "attachment")
            .containsEntry("response-cache-control", "private, no-store").containsEntry("X-Amz-Expires", Integer.toString(seconds))
            .containsEntry("X-Amz-SignedHeaders", "host").containsOnlyKeys("response-content-type", "response-content-disposition", "response-cache-control",
                "X-Amz-Algorithm", "X-Amz-Credential", "X-Amz-Date", "X-Amz-Expires", "X-Amz-SignedHeaders", "X-Amz-Signature");
        Instant signedAt = Instant.from(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC).parse(query.get("X-Amz-Date")));
        assertThat(view.expiresAt()).isEqualTo(signedAt.plusSeconds(seconds));
        assertThat(view.toString()).isEqualTo("SignedView[redacted]");
        assertThat(server.requests()).isEmpty();
    }

    @Test
    void refusesToSignAMismatchedTypeOrALongerLifetime() {
        for (String type : new String[]{"image/jpeg", "IMAGE/PNG", "text/html", null}) {
            assertThatIllegalArgumentException().isThrownBy(() -> staged.signView(STAGED_KEY, type, TTL));
        }
        for (Duration ttl : new Duration[]{null, Duration.ZERO, Duration.ofSeconds(-1), Duration.ofMillis(1500), Duration.ofSeconds(61)}) {
            assertThatIllegalArgumentException().isThrownBy(() -> staged.signView(STAGED_KEY, "image/png", ttl));
        }
        assertThatIllegalArgumentException().isThrownBy(() -> staged.signView(null, "image/png", TTL));
    }

    @Test
    void hidesTheSigningFailure() {
        var presigner = mock(S3Presigner.class);
        given(presigner.presignGetObject(any(GetObjectPresignRequest.class))).willThrow(SdkClientException.create("synthetic-access " + STAGED_KEY));
        var failing = new Cafe24StagedImageS3StorageAdapter(server.client(), presigner, "staging-fixture");

        assertThatThrownBy(() -> failing.signView(STAGED_KEY, "image/png", TTL)).isInstanceOf(IllegalStateException.class)
            .hasMessage("D5 확인 주소를 만들 수 없습니다.").hasNoCause();
    }

    private static Map<String, String> query(URI url) {
        return Arrays.stream(url.getQuery().split("&")).map(pair -> pair.split("=", 2)).collect(Collectors.toMap(pair -> pair[0], pair -> pair[1]));
    }
}
