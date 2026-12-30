package com.commercefoundry.domainlayer.migration.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.RawResponse;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.ValidatedImage;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort.ObjectVersion;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24StagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageStageProcessor.Reason;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageStageProcessor.Rejected;
import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.URI;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class Cafe24ManagedImageStageProcessorTest {

    private static final URI MEDIA_BASE = URI.create("https://media.test/store/");
    private static final String PNG_HEX = "89504e470d0a1a0a01";
    private static final String PNG_KEY = "products/migrated/275f1bcbbb585c71e3b2184304eccfa0e37de92022ca3b6f4e9c10df32318d85.png";
    private static final String PNG_TYPE = "image/png";
    private static final String ETAG = "\"fixture-version\"";
    private static final ObjectVersion PNG_VERSION = new ObjectVersion(bytes(PNG_HEX).length, PNG_TYPE, ETAG);

    @ParameterizedTest
    @MethodSource("expectedKeys")
    void keysDependOnVerifiedBytesAndFormatRatherThanRemoteUrl(String hex, String expectedKey, String contentType) {
        var storage = new MemoryStorage();
        var processor = processor(storage);

        var result = processor.stage(image(hex, "first"));
        var retry = processor.stage(image(hex, "second"));

        assertThat(result.storageKey()).isEqualTo(expectedKey);
        assertThat(result.publicUrl()).isEqualTo(MEDIA_BASE + expectedKey);
        assertThat(retry).isEqualTo(result);
        assertThat(result.toString()).doesNotContain("media.test", expectedKey);
        assertThat(storage.rows).containsOnlyKeys(expectedKey);
        assertThat(storage.rows.get(expectedKey).body()).containsExactly(bytes(hex));
        assertThat(storage.rows.get(expectedKey).metadata().contentType()).isEqualTo(contentType);
        assertThat(storage.attempts.get()).isOne();
        assertThat(storage.reads.get()).isEqualTo(2);
    }

    private static Stream<Arguments> expectedKeys() {
        return Stream.of(
            Arguments.of("ffd8ff01", "products/migrated/2501302c0464719ae433103d7f70c01350d8dceee909f52197fe284905e20a96.jpg", "image/jpeg"),
            Arguments.of(PNG_HEX, PNG_KEY, PNG_TYPE),
            Arguments.of("524946460400000057454250",
                "products/migrated/3fe79651a92ea3850c3fc3dd9519a67c7f70b598fa238a3fd92042f6446e6452.webp", "image/webp")
        );
    }

    @Test
    void concurrentMissesReuseTheSameConditionallyCreatedObject() throws Exception {
        var firstHeads = new CyclicBarrier(2);
        var observed = new AtomicInteger();
        var storage = new MemoryStorage() {
            @Override
            public Optional<ObjectVersion> head(String key) {
                var snapshot = super.head(key);
                if (observed.incrementAndGet() <= 2) {
                    try {
                        firstHeads.await(5, TimeUnit.SECONDS);
                    } catch (Exception failure) {
                        throw new AssertionError(failure);
                    }
                }
                return snapshot;
            }
        };
        var processor = processor(storage);
        var image = image(PNG_HEX, "race");

        try (var tasks = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = tasks.submit(() -> processor.stage(image));
            var right = tasks.submit(() -> processor.stage(image));
            assertThat(left.get(8, TimeUnit.SECONDS)).isEqualTo(right.get(8, TimeUnit.SECONDS));
        }

        assertThat(storage.attempts.get()).isEqualTo(2);
        assertThat(storage.created.get()).isOne();
        assertThat(storage.rows).containsOnlyKeys(PNG_KEY);
    }

    @Test
    void competingObjectWithTheSameLengthAndMimeIsNeverOverwrittenOrReturned() {
        byte[] differentImage = bytes("89504e470d0a1a0a02");
        var storage = new MemoryStorage() {
            @Override
            public void putIfAbsent(String key, byte[] body, String contentType) {
                rows.putIfAbsent(key, new Entry(PNG_VERSION, differentImage));
                super.putIfAbsent(key, body, contentType);
            }
        };

        rejected(() -> processor(storage).stage(image(PNG_HEX, "conflict")), Reason.CONTENT_MISMATCH);

        assertThat(storage.attempts.get()).isOne();
        assertThat(storage.created.get()).isZero();
        assertThat(storage.rows.get(PNG_KEY).body()).containsExactly(differentImage);
    }

    @Test
    void existingObjectWithDifferentBytesIsRejectedWithoutAWrite() {
        var storage = mock(Cafe24ManagedImageStoragePort.class);
        when(storage.head(PNG_KEY)).thenReturn(Optional.of(PNG_VERSION));
        when(storage.read(PNG_KEY, bytes(PNG_HEX).length, ETAG)).thenReturn(bytes("89504e470d0a1a0a02"));

        rejected(() -> processor(storage).stage(image(PNG_HEX, "existing")), Reason.CONTENT_MISMATCH);

        verify(storage, never()).putIfAbsent(anyString(), any(byte[].class), anyString());
    }

    @Test
    void missingObjectAfterPutDoesNotProduceAManagedUrl() {
        var storage = mock(Cafe24ManagedImageStoragePort.class);
        when(storage.head(PNG_KEY)).thenReturn(Optional.empty());

        rejected(() -> processor(storage).stage(image(PNG_HEX, "missing")), Reason.STORAGE_UNCONFIRMED);

        verify(storage).putIfAbsent(PNG_KEY, bytes(PNG_HEX), PNG_TYPE);
        verify(storage, never()).read(anyString(), anyInt(), anyString());
    }

    @Test
    void mismatchedStoredMimeFailsBeforeReading() {
        var storage = mock(Cafe24ManagedImageStoragePort.class);
        when(storage.head(PNG_KEY)).thenReturn(Optional.of(new ObjectVersion(PNG_VERSION.contentLength(), "text/plain", ETAG)));

        rejected(() -> processor(storage).stage(image(PNG_HEX, "mime")), Reason.CONTENT_MISMATCH);

        verify(storage, never()).read(anyString(), anyInt(), anyString());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "*", "W/\"weak\"", "\"first\", \"second\"", "\"invalid space\""})
    void refusesAnEtagThatDoesNotSelectASingleVersion(String eTag) {
        var storage = mock(Cafe24ManagedImageStoragePort.class);
        when(storage.head(PNG_KEY)).thenReturn(Optional.of(new ObjectVersion(PNG_VERSION.contentLength(), PNG_TYPE, eTag)));

        rejected(() -> processor(storage).stage(image(PNG_HEX, "etag")), Reason.STORAGE_UNCONFIRMED);

        verify(storage, never()).putIfAbsent(anyString(), any(byte[].class), anyString());
        verify(storage, never()).read(anyString(), anyInt(), anyString());
    }

    @Test
    void versionChangedAfterReadingDoesNotProduceAManagedUrl() {
        var storage = mock(Cafe24ManagedImageStoragePort.class);
        var changed = new ObjectVersion(PNG_VERSION.contentLength(), PNG_TYPE, "\"new-version\"");
        when(storage.head(PNG_KEY)).thenReturn(Optional.of(PNG_VERSION)).thenReturn(Optional.of(changed));
        when(storage.read(PNG_KEY, bytes(PNG_HEX).length, ETAG)).thenReturn(bytes(PNG_HEX));

        rejected(() -> processor(storage).stage(image(PNG_HEX, "changed")), Reason.STORAGE_UNCONFIRMED);

        verify(storage, never()).putIfAbsent(anyString(), any(byte[].class), anyString());
    }

    @Test
    void failedReadbackDoesNotReturnAUrlAndTheNextAttemptReusesTheObject() {
        var readbacks = new AtomicInteger();
        var storage = new MemoryStorage() {
            @Override
            public byte[] read(String key, int maxBytes, String eTag) {
                if (readbacks.incrementAndGet() == 1) {
                    throw new IllegalStateException("synthetic storage diagnostic containing object data");
                }
                return super.read(key, maxBytes, eTag);
            }
        };
        var processor = processor(storage);
        var image = image(PNG_HEX, "read-retry");

        rejected(() -> processor.stage(image), Reason.STORAGE_UNCONFIRMED);
        assertThat(processor.stage(image).publicUrl()).isEqualTo(MEDIA_BASE + PNG_KEY);
        assertThat(storage.attempts.get()).isOne();
        assertThat(storage.rows).containsOnlyKeys(PNG_KEY);
    }

    @Test
    void failedHeadDoesNotAllowCreation() {
        var storage = mock(Cafe24ManagedImageStoragePort.class);
        when(storage.head(PNG_KEY)).thenThrow(new IllegalStateException("synthetic storage authorization detail"));

        rejected(() -> processor(storage).stage(image(PNG_HEX, "denied")), Reason.STORAGE_UNCONFIRMED);

        verify(storage, never()).putIfAbsent(anyString(), any(byte[].class), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://media.test/store", "https://media.test/store?key=fixture",
        "https://media.test/store#fixture", "https://user@media.test/store", "https://media.test/store/../other",
        "https://media.test/%73tore", "https://media.test/../store", "https://media.test:65536/store",
        "https://media.test:0/store", "https://media.test:/store"})
    void rejectsAnIncompatibleTargetMediaBase(String base) {
        var storage = mock(Cafe24ManagedImageStoragePort.class);

        assertThatIllegalArgumentException().isThrownBy(() -> new Cafe24ManagedImageStageProcessor(storage, URI.create(base)))
            .withMessage("D5 미디어 기준 주소는 정규 HTTPS 주소여야 합니다.");

        verifyNoInteractions(storage);
    }

    @Test
    void stagingKeysCarryTheTransferJobAndNeverAPublishedPrefix() {
        var storage = new MemoryStorage();

        Cafe24ManagedImageStageProcessor.staging(staged(storage), 42).stage(image(PNG_HEX, "first"));
        Cafe24ManagedImageStageProcessor.staging(staged(storage), 43).stage(image(PNG_HEX, "second"));

        String file = PNG_KEY.substring("products/migrated/".length());
        assertThat(storage.rows).containsOnlyKeys("cafe24-detail-image-staging/42/" + file, "cafe24-detail-image-staging/43/" + file);
        assertThatIllegalArgumentException().isThrownBy(() -> Cafe24ManagedImageStageProcessor.staging(staged(storage), 0));
    }

    @Test
    void stagingReturnsThePublishedKeyNameWithoutAPublicUrl() {
        var storage = new MemoryStorage();
        var staging = Cafe24ManagedImageStageProcessor.staging(staged(storage), 42);

        var result = staging.stage(image(PNG_HEX, "first"));

        assertThat(result.storageKey()).isEqualTo(PNG_KEY);
        assertThat(result.publicUrl()).isNull();
        assertThat(staging.exists(PNG_KEY)).isTrue();
        assertThat(staging.readVerified(PNG_KEY)).hasValueSatisfying(object -> {
            assertThat(object.body()).isEqualTo(bytes(PNG_HEX));
            assertThat(object.format().contentType()).isEqualTo(PNG_TYPE);
            assertThat(object.toString()).isEqualTo("VerifiedObject[redacted]");
        });
        assertThat(Cafe24ManagedImageStageProcessor.staging(staged(storage), 43).exists(PNG_KEY)).isFalse();
        // 공개 관리 키의 이름이 아니면 저장소를 읽지 않는다.
        rejected(() -> staging.exists("products/original/" + PNG_KEY), Reason.STORAGE_UNCONFIRMED);
    }

    @Test
    void readVerifiedRejectsBytesThatDoNotMatchTheKeyHashOrFormat() {
        var storage = new MemoryStorage();
        var processor = processor(storage);
        byte[] png = bytes(PNG_HEX);

        storage.rows.put(PNG_KEY, new Entry(PNG_VERSION, bytes("89504e470d0a1a0a02")));
        rejected(() -> processor.readVerified(PNG_KEY), Reason.CONTENT_MISMATCH);
        for (String contentType : new String[]{"image/jpeg", "text/plain", null}) {
            storage.rows.put(PNG_KEY, new Entry(new ObjectVersion(png.length, contentType, ETAG), png));
            rejected(() -> processor.readVerified(PNG_KEY), Reason.CONTENT_MISMATCH);
        }
        for (long length : new long[]{0, Cafe24ManagedImageStoragePort.MAX_IMAGE_BYTES + 1L}) {
            storage.rows.put(PNG_KEY, new Entry(new ObjectVersion(length, PNG_TYPE, ETAG), png));
            rejected(() -> processor.readVerified(PNG_KEY), Reason.CONTENT_MISMATCH);
        }

        // 해시와 확장자가 맞아도 바이트가 그 형식이 아니면 이미지로 돌려주지 않는다.
        String disguised = PNG_KEY.replace(".png", ".jpg");
        storage.rows.put(disguised, new Entry(new ObjectVersion(png.length, "image/jpeg", ETAG), png));
        rejected(() -> processor.readVerified(disguised), Reason.CONTENT_MISMATCH);
    }

    @Test
    void readVerifiedIsEmptyOnlyForAConfirmedAbsence() {
        var storage = mock(Cafe24ManagedImageStoragePort.class);
        var processor = processor(storage);
        when(storage.head(PNG_KEY)).thenReturn(Optional.empty());
        assertThat(processor.readVerified(PNG_KEY)).isEmpty();
        assertThat(processor.exists(PNG_KEY)).isFalse();

        when(storage.head(PNG_KEY)).thenThrow(new IllegalStateException("synthetic storage authorization detail"));
        rejected(() -> processor.readVerified(PNG_KEY), Reason.STORAGE_UNCONFIRMED);
        rejected(() -> processor.exists(PNG_KEY), Reason.STORAGE_UNCONFIRMED);
    }

    @Test
    void readVerifiedRefusesAnObjectThatChangesWhileReading() {
        var storage = mock(Cafe24ManagedImageStoragePort.class);
        when(storage.head(PNG_KEY)).thenReturn(Optional.of(PNG_VERSION)).thenReturn(Optional.empty());
        when(storage.read(PNG_KEY, bytes(PNG_HEX).length, ETAG)).thenReturn(bytes(PNG_HEX));

        rejected(() -> processor(storage).readVerified(PNG_KEY), Reason.STORAGE_UNCONFIRMED);
    }

    private static void rejected(Runnable work, Reason reason) {
        assertThatThrownBy(work::run).isInstanceOfSatisfying(Rejected.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            assertThat(failure.getMessage()).isEqualTo(reason.name());
            assertThat(failure.getCause()).isNull();
        });
    }

    private static Cafe24ManagedImageStageProcessor processor(Cafe24ManagedImageStoragePort storage) {
        return new Cafe24ManagedImageStageProcessor(storage, MEDIA_BASE);
    }

    /** 메모리 저장소를 비공개 포트로 보여 준다. 받은 키를 그대로 저장한다. */
    private static Cafe24StagedImageStoragePort staged(MemoryStorage storage) {
        return new Cafe24StagedImageStoragePort() {
            @Override
            public Optional<ObjectVersion> head(String key) {
                return storage.head(key);
            }

            @Override
            public void putIfAbsent(String key, byte[] body, String contentType) {
                storage.putIfAbsent(key, body, contentType);
            }

            @Override
            public byte[] read(String key, int maxBytes, String expectedETag) {
                return storage.read(key, maxBytes, expectedETag);
            }

            @Override
            public SignedView signView(String key, String contentType, Duration ttl) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private static ValidatedImage image(String hex, String version) {
        String source = "https://catalog-images.test/chart?rev=" + version;
        var data = bytes(hex);
        var validator = new Cafe24ManagedImageFetchValidator(Set.of("catalog-images.test"), Set.of(source),
            host -> List.of(InetAddress.getByAddress(bytes("97582c0b"))),
            request -> new RawResponse(200, (long) data.length, null, new ByteArrayInputStream(data)));
        return validator.fetch(source);
    }

    private static byte[] bytes(String hex) {
        return HexFormat.of().parseHex(hex);
    }

    private static class MemoryStorage implements Cafe24ManagedImageStoragePort {

        final ConcurrentHashMap<String, Entry> rows = new ConcurrentHashMap<>();
        final AtomicInteger attempts = new AtomicInteger();
        final AtomicInteger created = new AtomicInteger();
        final AtomicInteger reads = new AtomicInteger();

        @Override
        public Optional<ObjectVersion> head(String key) {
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
            reads.incrementAndGet();
            Entry stored = rows.get(key);
            assertThat(stored.metadata().eTag()).isEqualTo(expectedETag);
            assertThat(stored.body().length).isLessThanOrEqualTo(maxBytes);
            return stored.body().clone();
        }
    }

    private record Entry(ObjectVersion metadata, byte[] body) {
    }
}
