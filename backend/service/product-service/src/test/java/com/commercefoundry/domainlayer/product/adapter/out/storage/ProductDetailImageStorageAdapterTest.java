package com.commercefoundry.domainlayer.product.adapter.out.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageException;
import com.commercefoundry.storage.client.ObjectStorageClient;
import com.commercefoundry.storage.client.StorageException;
import com.commercefoundry.storage.client.StorageException.Operation;
import com.commercefoundry.storage.client.StorageException.Reason;
import com.commercefoundry.storage.client.StoredObject;
import java.util.HexFormat;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** empty 는 확정된 부재 · 불일치, {@code STORAGE_UNDETERMINED} 는 판정 불가다 (#678). */
@ExtendWith(OutputCaptureExtension.class)
class ProductDetailImageStorageAdapterTest {

    private static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452");
    private static final String HASH = "02a3e298f1533f62558c58e4c70edcab9af5a50d62d925fd5390942020fb0fb8";
    private static final String KEY = "products/migrated/" + HASH + ".png";
    private static final String ETAG = "\"storage-1\"";
    private static final StoredObject OBJECT = new StoredObject(PNG.length, "image/png", ETAG);
    private static final String URL = "https://media.example.test/" + KEY;

    private final ObjectStorageClient objects = mock(ObjectStorageClient.class);
    private final ProductDetailImageStorageAdapter adapter = new ProductDetailImageStorageAdapter(objects);

    @Test
    @DisplayName("전체 바이트와 앞뒤 메타데이터가 맞으면 공개 주소다")
    void confirmed() {
        stored(OBJECT, PNG);
        assertThat(adapter.confirm(KEY)).contains(URL);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"products/media/1/x.png", "https://media.example.test/" + KEY, "products/migrated/" + HASH + ".gif"})
    @DisplayName("관리 키가 아니면 저장소를 읽지 않고 비어 있다")
    void notManagedKey(String key) {
        assertThat(adapter.confirm(key)).isEmpty();
        verifyNoInteractions(objects);
    }

    @Test
    @DisplayName("부재 · 읽을 수 없는 메타데이터 · 해시 · 형식 불일치는 확정이라 비어 있다")
    void definitelyAbsentOrDifferent() {
        given(objects.head(KEY)).willReturn(Optional.empty());
        assertThat(adapter.confirm(KEY)).isEmpty();

        given(objects.head(KEY)).willReturn(Optional.of(new StoredObject(10L * 1024 * 1024 + 1, "image/png", ETAG)));
        assertThat(adapter.confirm(KEY)).isEmpty();

        byte[] different = PNG.clone();
        different[different.length - 1] ^= 1;
        stored(OBJECT, different);
        assertThat(adapter.confirm(KEY)).isEmpty();

        stored(new StoredObject(PNG.length, "image/jpeg", ETAG), PNG);
        assertThat(adapter.confirm(KEY)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(Reason.class)
    @DisplayName("저장소 실패는 원인과 무관하게 판정 불가다 — 조건 읽기 412(CHANGED) · 읽는 사이 사라짐(NOT_FOUND) 포함. 로그에 키가 없다")
    void storageFailureIsUndetermined(Reason reason, CapturedOutput output) {
        given(objects.head(KEY)).willReturn(Optional.of(OBJECT));
        given(objects.read(anyString(), anyInt(), anyString())).willThrow(new StorageException(reason, Operation.READ_RANGE));
        undetermined(reason, Operation.READ_RANGE, output);

        given(objects.head(KEY)).willThrow(new StorageException(reason, Operation.HEAD));
        undetermined(reason, Operation.HEAD, output);
    }

    @Test
    @DisplayName("저장소 클라이언트의 IllegalArgumentException 은 코드 결함이라 판정 불가로 바꾸지 않는다")
    void defectIsNotTranslated() {
        given(objects.head(KEY)).willThrow(new IllegalArgumentException("defect"));
        assertThatThrownBy(() -> adapter.confirm(KEY)).isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("읽은 뒤 메타데이터가 바뀌었거나 읽은 길이가 HEAD 와 다르면 판정 불가다")
    void changedWhileReadingIsUndetermined(CapturedOutput output) {
        stored(OBJECT, PNG);
        given(objects.head(KEY)).willReturn(Optional.of(OBJECT), Optional.of(new StoredObject(PNG.length, "image/png", "\"storage-2\"")));
        undetermined(Reason.CHANGED, Operation.HEAD, output);

        given(objects.head(KEY)).willReturn(Optional.of(OBJECT), Optional.empty());
        undetermined(Reason.CHANGED, Operation.HEAD, output);

        stored(OBJECT, new byte[] {PNG[0]});
        undetermined(Reason.CHANGED, Operation.READ_RANGE, output);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "http://localhost:9000/bucket/key.png")
    @DisplayName("공개 주소가 없거나 https 가 아니면 객체가 아니라 설정 문제라 판정 불가다")
    void insecurePublicAddressIsUndetermined(String url, CapturedOutput output) {
        stored(OBJECT, PNG);
        given(objects.publicUrlOf(KEY)).willReturn(url);
        undetermined(Reason.REJECTED, Operation.PUBLIC_URL, output);
    }

    private void stored(StoredObject metadata, byte[] bytes) {
        given(objects.head(KEY)).willReturn(Optional.of(metadata));
        given(objects.read(KEY, PNG.length, ETAG)).willReturn(bytes);
        given(objects.publicUrlOf(KEY)).willReturn(URL);
    }

    /** 서비스 예외에는 원인을 싣지 않고, 이유 · 동작은 로그에만 남는다. */
    private void undetermined(Reason reason, Operation operation, CapturedOutput output) {
        assertThatThrownBy(() -> adapter.confirm(KEY)).isInstanceOfSatisfying(ProductDetailImageException.class, failure -> {
            assertThat(failure.getErrorCode()).isEqualTo(ProductDetailImageErrorCode.STORAGE_UNDETERMINED);
            assertThat(failure).hasNoCause();
        });
        assertThat(output.getAll()).contains("reason=" + reason + ", operation=" + operation).doesNotContain(HASH);
    }
}
