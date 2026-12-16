package com.commercefoundry.domainlayer.pagedocument.adapter.out.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageFormat;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageUploadKey;
import com.commercefoundry.storage.client.ObjectStorageClient;
import com.commercefoundry.storage.client.PresignedUpload;
import com.commercefoundry.storage.client.StorageException;
import com.commercefoundry.storage.client.StoredObject;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

/** 페이지 이미지 원본 검증 · 비공개 복사 · 확정 객체 읽기 (#75). ObjectStorageClient 를 대체해 스토리지 호출과 번역만 본다. */
class PageImageStorageAdapterTest {
    private static final long PAGE = 9007199254741201L;
    private static final long ACTOR = 7L;
    private static final String ETAG = "\"version-1\"";
    private static final PageImageUploadKey KEY = new PageImageUploadKey(UUID.fromString("0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64"), PageImageFormat.PNG);
    private static final String SOURCE = "uploads/page-media/" + PAGE + "/" + ACTOR + "/" + KEY.id() + ".png";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13};
    private static final byte[] JPEG = {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0, 0, 0, 0, 0, 0, 0, 0, 0};

    private final ObjectStorageClient storage = mock(ObjectStorageClient.class);
    private final PageImageStorageAdapter adapter = new PageImageStorageAdapter(storage);

    @BeforeEach
    void uploaded() {
        uploaded(8, "image/png", ETAG);
        when(storage.readRange(eq(SOURCE), eq(12), anyString())).thenReturn(PNG);
    }

    private void uploaded(long size, String contentType, String eTag) {
        when(storage.head(SOURCE)).thenReturn(Optional.of(new StoredObject(size, contentType, eTag)));
    }

    @Test
    void signsTheSourceInThePageAndActorNamespaceWithTheNormalizedMime() {
        when(storage.presignPut(anyString(), anyString(), eq(1024L))).thenReturn(
            new PresignedUpload("https://storage.example.com/private?signature=secret", "PUT", Map.of("Content-Type", "image/png"), Instant.EPOCH));

        var ticket = adapter.issue(PAGE, ACTOR, KEY, 1024);

        verify(storage).presignPut(SOURCE, "image/png", 1024);
        assertThat(ticket.method()).isEqualTo("PUT");
        assertThat(ticket.headers()).containsEntry("Content-Type", "image/png");
        assertThat(ticket.toString()).doesNotContain("signature", KEY.id().toString());
        when(storage.presignPut(anyString(), anyString(), eq(2048L))).thenThrow(new StorageException(StorageException.Reason.DISABLED,
            StorageException.Operation.PRESIGN_PUT));
        fails(() -> adapter.issue(PAGE, ACTOR, KEY, 2048), Reason.IMAGE_STORAGE);
    }

    @Test
    void copiesTheVerifiedSourceToADeterministicPrivateKeyAndKeepsTheSource() {
        var stored = adapter.copyToPage(PAGE, ACTOR, KEY);

        assertThat(stored.objectKey()).matches("page-media/" + PAGE + "/[0-9a-f]{64}\\.png").doesNotContain(KEY.id().toString());
        assertThat(stored.contentLength()).isEqualTo(8);
        assertThat(stored.toString()).doesNotContain(stored.objectKey());
        verify(storage).readRange(SOURCE, 12, ETAG);
        verify(storage).copy(SOURCE, stored.objectKey(), "image/png", "private, no-store", ETAG);
        // 같은 운영자 · 업로드 · ETag 의 재시도는 같은 객체 키로 복사한다
        assertThat(adapter.copyToPage(PAGE, ACTOR, KEY).objectKey()).isEqualTo(stored.objectKey());
        uploaded(8, "image/png", "\"version-2\"");
        assertThat(adapter.copyToPage(PAGE, ACTOR, KEY).objectKey()).isNotEqualTo(stored.objectKey());
        assertThat(PageImageStorageAdapter.targetKey(PAGE, ACTOR + 1, KEY, ETAG)).isNotEqualTo(stored.objectKey());
        verify(storage, never()).delete(anyString());
    }

    @Test
    void neverPassesTheUploadKeyOrSourceIntoTheTargetMetadata() {
        var target = ArgumentCaptor.forClass(String.class);
        adapter.copyToPage(PAGE, ACTOR, KEY);
        verify(storage).copy(eq(SOURCE), target.capture(), eq("image/png"), eq(PageImageStorageAdapter.CACHE_CONTROL), eq(ETAG));
        assertThat(target.getValue()).startsWith("page-media/" + PAGE + "/").doesNotContain("uploads/", KEY.value());
    }

    @Test
    void anotherPageOrActorNamespaceIsTheSameAsAMissingUpload() {
        fails(() -> adapter.copyToPage(PAGE + 1, ACTOR, KEY), Reason.UPLOAD_NOT_FOUND);
        fails(() -> adapter.copyToPage(PAGE, ACTOR + 1, KEY), Reason.UPLOAD_NOT_FOUND);
        verify(storage).head("uploads/page-media/" + (PAGE + 1) + "/" + ACTOR + "/" + KEY.value());
        verify(storage).head("uploads/page-media/" + PAGE + "/" + (ACTOR + 1) + "/" + KEY.value());
        assertNoCopy();
    }

    @ParameterizedTest
    @ValueSource(longs = {0, PageImageFormat.MAX_CONTENT_LENGTH + 1})
    void rejectsEmptyOrOversizedSources(long size) {
        uploaded(size, "image/png", ETAG);
        fails(() -> adapter.copyToPage(PAGE, ACTOR, KEY), Reason.IMAGE_SIZE);
        verify(storage, never()).readRange(anyString(), anyInt(), anyString());
        assertNoCopy();
    }

    @Test
    void acceptsTheTenMebibyteBoundary() {
        uploaded(PageImageFormat.MAX_CONTENT_LENGTH, "image/png", ETAG);
        assertThat(adapter.copyToPage(PAGE, ACTOR, KEY).contentLength()).isEqualTo(PageImageFormat.MAX_CONTENT_LENGTH);
    }

    @ParameterizedTest
    @ValueSource(strings = {"W/\"version-1\"", "\"\"", "version-1", "\"version 1\""})
    void requiresAStrongQuotedETagBeforeReadingOrCopying(String eTag) {
        uploaded(8, "image/png", eTag);
        fails(() -> adapter.copyToPage(PAGE, ACTOR, KEY), Reason.IMAGE_STORAGE);
        verify(storage, never()).readRange(anyString(), anyInt(), anyString());
        assertNoCopy();
    }

    @ParameterizedTest
    @ValueSource(strings = {"image/jpeg", "image/png; charset=binary", "text/html", ""})
    void rejectsAHeadMimeDifferentFromTheKeyFormat(String contentType) {
        uploaded(8, contentType, ETAG);
        fails(() -> adapter.copyToPage(PAGE, ACTOR, KEY), Reason.IMAGE_FORMAT);
        assertNoCopy();
    }

    @Test
    void normalizesTheHeadMimeAndRejectsAMismatchedSignature() {
        uploaded(8, " IMAGE/PNG ", ETAG);
        assertThat(adapter.copyToPage(PAGE, ACTOR, KEY).contentLength()).isEqualTo(8);

        when(storage.readRange(eq(SOURCE), eq(12), anyString())).thenReturn(JPEG);
        fails(() -> adapter.copyToPage(PAGE, ACTOR, KEY), Reason.IMAGE_FORMAT);
        when(storage.readRange(eq(SOURCE), eq(12), anyString())).thenReturn(new byte[0]);
        fails(() -> adapter.copyToPage(PAGE, ACTOR, KEY), Reason.IMAGE_FORMAT);
        verify(storage).copy(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void translatesChangedMissingAndUnavailableStorageWithoutKeepingTheCause() {
        when(storage.readRange(eq(SOURCE), eq(12), anyString())).thenThrow(storageFailure(StorageException.Reason.CHANGED, StorageException.Operation.READ_RANGE));
        fails(() -> adapter.copyToPage(PAGE, ACTOR, KEY), Reason.UPLOAD_CHANGED);
        assertNoCopy();

        doReturn(PNG).when(storage).readRange(eq(SOURCE), eq(12), anyString());
        doThrow(storageFailure(StorageException.Reason.CHANGED, StorageException.Operation.COPY))
            .when(storage).copy(anyString(), anyString(), anyString(), anyString(), anyString());
        fails(() -> adapter.copyToPage(PAGE, ACTOR, KEY), Reason.UPLOAD_CHANGED);
        doThrow(storageFailure(StorageException.Reason.NOT_FOUND, StorageException.Operation.COPY))
            .when(storage).copy(anyString(), anyString(), anyString(), anyString(), anyString());
        fails(() -> adapter.copyToPage(PAGE, ACTOR, KEY), Reason.UPLOAD_NOT_FOUND);
    }

    @ParameterizedTest
    @EnumSource(value = StorageException.Reason.class, names = {"DISABLED", "UNAVAILABLE", "ACCESS_DENIED", "REJECTED"})
    void unavailableStorageIsAServiceFailure(StorageException.Reason reason) {
        when(storage.head(SOURCE)).thenThrow(storageFailure(reason, StorageException.Operation.HEAD));
        fails(() -> adapter.copyToPage(PAGE, ACTOR, KEY), Reason.IMAGE_STORAGE);
    }

    @Test
    void readsTheWholeConfirmedObjectWithTheHeadETag() {
        String objectKey = "page-media/" + PAGE + "/" + "a".repeat(64) + ".png";
        when(storage.head(objectKey)).thenReturn(Optional.of(new StoredObject(12, "image/png", "\"copy-1\"")));
        when(storage.read(objectKey, 12, "\"copy-1\"")).thenReturn(PNG);

        assertThat(adapter.read(objectKey, 12)).hasValue(PNG);
        // 원장 크기와 다른 객체 · 없는 객체는 비어 있다. 호출한 쪽이 503 으로 답하고 기록한다
        assertThat(adapter.read(objectKey, 11)).isEmpty();
        assertThat(adapter.read("page-media/missing.png", 12)).isEmpty();
        when(storage.read(objectKey, 12, "\"copy-1\"")).thenThrow(storageFailure(StorageException.Reason.NOT_FOUND, StorageException.Operation.READ_RANGE));
        assertThat(adapter.read(objectKey, 12)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = StorageException.Reason.class, names = {"DISABLED", "UNAVAILABLE", "CHANGED", "TOO_LARGE"})
    void failingReadsAreServiceFailures(StorageException.Reason reason) {
        String objectKey = "page-media/" + PAGE + "/" + "b".repeat(64) + ".png";
        when(storage.head(objectKey)).thenReturn(Optional.of(new StoredObject(12, "image/png", "\"copy-1\"")));
        when(storage.read(objectKey, 12, "\"copy-1\"")).thenThrow(storageFailure(reason, StorageException.Operation.READ_RANGE));
        fails(() -> adapter.read(objectKey, 12), Reason.IMAGE_STORAGE);
    }

    private void assertNoCopy() {
        verify(storage, never()).copy(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    /** SDK 원인 메시지에 서명 URL · 키가 들어 있다고 가정한다. */
    private static StorageException storageFailure(StorageException.Reason reason, StorageException.Operation operation) {
        return new StorageException(reason, operation, new IllegalStateException("https://storage.example.com/" + SOURCE + "?signature=secret"));
    }

    private static void fails(Runnable action, Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PageDocumentException.class, exception -> {
            assertThat(exception.reason()).isEqualTo(reason);
            assertThat(exception.getCause()).isNull();
            assertThat(exception.getMessage()).isEqualTo(reason.name());
        });
    }
}
