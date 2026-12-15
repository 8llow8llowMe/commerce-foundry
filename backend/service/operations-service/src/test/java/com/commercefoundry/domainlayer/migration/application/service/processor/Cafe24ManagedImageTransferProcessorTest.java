package com.commercefoundry.domainlayer.migration.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort.ObjectVersion;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.RawResponse;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageTransferProcessor.Failure;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageTransferProcessor.Step;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** #678 D5 취득 검증과 관리 키 준비를 한 상품의 원본 목록으로 묶는 경계. 모든 주소·바이트는 합성 값이다. */
class Cafe24ManagedImageTransferProcessorTest {

    private static final String HOST = "catalog-images.test";
    private static final URI MEDIA_BASE = URI.create("https://media.test/store");
    private static final String ETAG = "\"fixture-version\"";
    private static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a01");
    private static final byte[] JPEG = HexFormat.of().parseHex("ffd8ff01");
    private static final String PNG_KEY = "products/migrated/275f1bcbbb585c71e3b2184304eccfa0e37de92022ca3b6f4e9c10df32318d85.png";
    private static final String JPEG_KEY = "products/migrated/2501302c0464719ae433103d7f70c01350d8dceee909f52197fe284905e20a96.jpg";

    private static final String FIRST = source("/size-first.png");
    private static final String SECOND = source("/size-second.jpg");
    private static final String SAME_BYTES = source("/size-copy.png");
    private static final String REDIRECTED = source("/moved.png");
    private static final String UNAPPROVED = source("/not-approved.png");

    private final Map<String, Response> responses = new HashMap<>();
    private final List<String> requestedTargets = new ArrayList<>();
    private final MemoryStorage storage = new MemoryStorage();

    @Test
    void 중복_원본은_한_번만_취득하고_같은_바이트는_같은_관리_키로_합친다() {
        respond("/size-first.png", 200, "image/png", PNG);
        respond("/size-second.jpg", 200, "image/jpeg", JPEG);
        respond("/size-copy.png", 200, "image/png", PNG);
        var processor = processor(Set.of(FIRST, SECOND, SAME_BYTES));

        var transfer = processor.transfer(List.of(FIRST, SECOND, FIRST, SAME_BYTES));

        assertThat(transfer.failed()).isEmpty();
        assertThat(transfer.staged()).containsOnlyKeys(FIRST, SECOND, SAME_BYTES);
        assertThat(transfer.staged().keySet()).containsExactly(FIRST, SECOND, SAME_BYTES);
        assertThat(transfer.staged().get(FIRST).storageKey()).isEqualTo(PNG_KEY);
        assertThat(transfer.staged().get(FIRST).publicUrl()).isEqualTo(MEDIA_BASE + "/" + PNG_KEY);
        assertThat(transfer.staged().get(SECOND).storageKey()).isEqualTo(JPEG_KEY);
        assertThat(transfer.staged().get(SAME_BYTES)).isEqualTo(transfer.staged().get(FIRST));
        assertThat(requestedTargets).containsExactly("/size-first.png", "/size-second.jpg", "/size-copy.png");
        assertThat(storage.rows).containsOnlyKeys(PNG_KEY, JPEG_KEY);
        assertThat(storage.created.get()).isEqualTo(2);
    }

    @Test
    void 다시_실행하면_기존_관리_객체를_대조해_같은_결과를_내고_새로_만들지_않는다() {
        respond("/size-first.png", 200, "image/png", PNG);
        respond("/size-second.jpg", 200, "image/jpeg", JPEG);
        var processor = processor(Set.of(FIRST, SECOND));

        var first = processor.transfer(List.of(FIRST, SECOND));
        var retry = processor.transfer(List.of(FIRST, SECOND));

        assertThat(retry.staged()).isEqualTo(first.staged());
        assertThat(retry.failed()).isEmpty();
        assertThat(storage.created.get()).isEqualTo(2);
        assertThat(storage.attempts.get()).isEqualTo(2);
    }

    @Test
    void 취득_거절은_그_원본만_실패로_남기고_다음_원본을_계속_처리한다() {
        respond("/moved.png", 302, "image/png", PNG);
        respond("/size-second.jpg", 200, "image/jpeg", JPEG);
        var processor = processor(Set.of(REDIRECTED, SECOND));

        var transfer = processor.transfer(List.of(UNAPPROVED, REDIRECTED, SECOND));

        assertThat(transfer.failed()).containsExactly(
            Map.entry(UNAPPROVED, new Failure(Step.FETCH, "SOURCE_NOT_APPROVED")),
            Map.entry(REDIRECTED, new Failure(Step.FETCH, "REDIRECT")));
        assertThat(transfer.staged()).containsOnlyKeys(SECOND);
        assertThat(requestedTargets).containsExactly("/moved.png", "/size-second.jpg");
        assertThat(storage.rows).containsOnlyKeys(JPEG_KEY);
    }

    @Test
    void 저장_확인_실패는_준비_단계_실패로_남기고_관리_URL을_내지_않는다() {
        respond("/size-first.png", 200, "image/png", PNG);
        respond("/size-second.jpg", 200, "image/jpeg", JPEG);
        storage.failingKey = PNG_KEY;
        var processor = processor(Set.of(FIRST, SECOND));

        var transfer = processor.transfer(List.of(FIRST, SECOND));

        assertThat(transfer.failed()).containsExactly(Map.entry(FIRST, new Failure(Step.STAGE, "STORAGE_UNCONFIRMED")));
        assertThat(transfer.staged()).containsOnlyKeys(SECOND);
        assertThat(transfer.staged().get(SECOND).storageKey()).isEqualTo(JPEG_KEY);
    }

    @Test
    void 빈_목록은_아무것도_취득하지_않고_null_원본은_거절한다() {
        var processor = processor(Set.of(FIRST));

        var empty = processor.transfer(List.of());

        assertThat(empty.staged()).isEmpty();
        assertThat(empty.failed()).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> processor.transfer(null));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.transfer(Arrays.asList(FIRST, null)));
        assertThat(requestedTargets).isEmpty();
    }

    @Test
    void 결과는_변경할_수_없고_문자열에_주소나_키를_싣지_않는다() {
        respond("/size-first.png", 200, "image/png", PNG);
        var transfer = processor(Set.of(FIRST)).transfer(List.of(FIRST, UNAPPROVED));

        assertThat(transfer.toString()).isEqualTo("Transfer[staged=1, failed=1]");
        assertThat(transfer.staged().get(FIRST).toString()).doesNotContain("media.test", PNG_KEY);
        assertThatThrownBy(() -> transfer.staged().clear())
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> transfer.failed().clear())
            .isInstanceOf(UnsupportedOperationException.class);
    }

    private Cafe24ManagedImageTransferProcessor processor(Set<String> approvedSources) {
        var fetcher = new Cafe24ManagedImageFetchValidator(Set.of(HOST), approvedSources,
            host -> List.of(InetAddress.getByAddress(HexFormat.of().parseHex("97582c0b"))),
            request -> {
                requestedTargets.add(request.requestTarget());
                var response = responses.get(request.requestTarget());
                return new RawResponse(response.status(), (long) response.body().length, response.contentType(),
                    new ByteArrayInputStream(response.body()));
            });
        return new Cafe24ManagedImageTransferProcessor(fetcher, new Cafe24ManagedImageStageProcessor(storage, MEDIA_BASE));
    }

    private void respond(String target, int status, String contentType, byte[] body) {
        responses.put(target, new Response(status, contentType, body));
    }

    private static String source(String path) {
        return "https://" + HOST + path;
    }

    private record Response(int status, String contentType, byte[] body) {
    }

    private static final class MemoryStorage implements Cafe24ManagedImageStoragePort {

        final Map<String, Entry> rows = new HashMap<>();
        final AtomicInteger attempts = new AtomicInteger();
        final AtomicInteger created = new AtomicInteger();
        String failingKey;

        @Override
        public Optional<ObjectVersion> head(String key) {
            if (key.equals(failingKey)) {
                throw new UncheckedIOException(new IOException("synthetic storage failure"));
            }
            return Optional.ofNullable(rows.get(key)).map(Entry::metadata);
        }

        @Override
        public void putIfAbsent(String key, byte[] body, String contentType) {
            attempts.incrementAndGet();
            if (rows.putIfAbsent(key, new Entry(new ObjectVersion(body.length, contentType, ETAG), body.clone())) == null) {
                created.incrementAndGet();
            }
        }

        @Override
        public byte[] read(String key, int maxBytes, String expectedETag) {
            Entry stored = rows.get(key);
            assertThat(stored.metadata().eTag()).isEqualTo(expectedETag);
            return stored.body().clone();
        }
    }

    private record Entry(ObjectVersion metadata, byte[] body) {
    }
}
