package com.commercefoundry.domainlayer.migration.adapter.out.client.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24LoopbackObjectStorage.Request;
import java.io.IOException;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 비공개 준비 어댑터의 키 범위와 쓰기 조건. 요청 방식은 공개 어댑터를 그대로 쓴다({@code Cafe24ManagedImageS3StorageRoundTripTest}). */
@Timeout(30)
class Cafe24StagedImageS3StorageAdapterTest {

    private static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452");
    private static final String FILE = Cafe24LoopbackObjectStorage.sha256(PNG) + ".png";
    private static final String STAGED_KEY = "cafe24-detail-image-staging/42/" + FILE;
    private static final String PUBLISHED_KEY = "products/migrated/" + FILE;
    private static final String ETAG = "\"" + Cafe24LoopbackObjectStorage.sha256(PNG) + "\"";

    private Cafe24LoopbackObjectStorage server;
    private Cafe24StagedImageS3StorageAdapter staged;

    @BeforeEach
    void start() throws IOException {
        server = new Cafe24LoopbackObjectStorage("staging-fixture");
        staged = new Cafe24StagedImageS3StorageAdapter(server.client(), "staging-fixture");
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
}
