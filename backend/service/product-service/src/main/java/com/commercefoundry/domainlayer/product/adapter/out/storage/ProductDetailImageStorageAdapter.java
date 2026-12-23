package com.commercefoundry.domainlayer.product.adapter.out.storage;

import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageException;
import com.commercefoundry.domainlayer.product.application.port.out.ProductDetailImageStoragePort;
import com.commercefoundry.storage.client.ObjectStorageClient;
import com.commercefoundry.storage.client.StorageException;
import com.commercefoundry.storage.client.StorageException.Operation;
import com.commercefoundry.storage.client.StorageException.Reason;
import com.commercefoundry.storage.client.StoredObject;
import com.commercefoundry.storage.image.ImageFormat;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * #1379에서 적재한 D5 관리 키의 읽기 전용 대조. 호출자가 승인한 대상 저장소에서만 읽는다.
 *
 * <p>비어 있으면 확정된 부재·불일치(HEAD 부재, 읽을 수 없는 메타데이터, 전체 바이트의 해시·형식 불일치)다. 판정 불가는 {@code STORAGE_UNDETERMINED}다 —
 * 저장소 장애·거절, 읽는 도중 객체가 바뀜, 공개 주소가 https가 아닌 설정 문제가 여기에 든다. 객체 자체는 멀쩡할 수 있어 부재로 알리지 않는다.
 * 로그에는 이유·동작만 남긴다. {@link StorageException}이 아닌 실패는 코드 결함이라 바꾸지 않고 그대로 던진다.
 */
@Slf4j
@Component
public final class ProductDetailImageStorageAdapter implements ProductDetailImageStoragePort {

    private static final Pattern MANAGED_KEY = Pattern.compile("products/migrated/([0-9a-f]{64})\\.(jpg|png|webp)");
    private static final Pattern STRONG_ETAG = Pattern.compile("\"[\\x21\\x23-\\x7e]{1,126}\"");
    private static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024;

    private final ObjectStorageClient client;

    public ProductDetailImageStorageAdapter(ObjectStorageClient client) {
        this.client = client;
    }

    @Override
    public Optional<String> confirm(String approvedKey) {
        if (approvedKey == null) {
            return Optional.empty();
        }
        var key = MANAGED_KEY.matcher(approvedKey);
        if (!key.matches()) {
            return Optional.empty();
        }
        try {
            return confirmObject(approvedKey, key.group(1), key.group(2));
        } catch (StorageException undetermined) {
            log.warn("product detail image storage undetermined. reason={}, operation={}", undetermined.reason(), undetermined.operation());
            throw new ProductDetailImageException(ProductDetailImageErrorCode.STORAGE_UNDETERMINED);
        }
    }

    private Optional<String> confirmObject(String approvedKey, String sha256, String extension) {
        Optional<StoredObject> metadata = client.head(approvedKey).filter(ProductDetailImageStorageAdapter::isReadable);
        if (metadata.isEmpty()) {
            return Optional.empty();
        }
        StoredObject observed = metadata.get();
        byte[] bytes = client.read(approvedKey, (int) observed.contentLength(), observed.eTag());
        if (bytes.length != observed.contentLength()) {
            throw new StorageException(Reason.CHANGED, Operation.READ_RANGE);
        }
        if (!matchesFormat(bytes, extension, observed.contentType()) || !sha256.equals(sha256(bytes))) {
            return Optional.empty();
        }
        if (client.head(approvedKey).filter(observed::equals).isEmpty()) {
            throw new StorageException(Reason.CHANGED, Operation.HEAD);
        }
        String publicUrl = client.publicUrlOf(approvedKey);
        if (publicUrl == null || !publicUrl.regionMatches(true, 0, "https://", 0, 8)) {
            throw new StorageException(Reason.REJECTED, Operation.PUBLIC_URL);
        }
        return Optional.of(publicUrl);
    }

    private static boolean isReadable(StoredObject metadata) {
        return metadata.contentLength() > 0 && metadata.contentLength() <= MAX_IMAGE_BYTES
            && metadata.eTag() != null && STRONG_ETAG.matcher(metadata.eTag()).matches();
    }

    private static boolean matchesFormat(byte[] bytes, String extension, String contentType) {
        return ImageFormat.detect(bytes)
            .filter(format -> format.extension().equals(extension) && format.contentType().equals(contentType)).isPresent();
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", failure);
        }
    }
}
