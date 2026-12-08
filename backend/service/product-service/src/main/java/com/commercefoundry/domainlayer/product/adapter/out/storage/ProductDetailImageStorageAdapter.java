package com.commercefoundry.domainlayer.product.adapter.out.storage;

import com.commercefoundry.domainlayer.product.application.port.out.ProductDetailImageStoragePort;
import com.commercefoundry.storage.client.ObjectStorageClient;
import com.commercefoundry.storage.client.StorageException;
import com.commercefoundry.storage.client.StoredObject;
import com.commercefoundry.storage.image.ImageFormat;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

/** #1379에서 적재한 D5 관리 키의 읽기 전용 대조. 호출자가 승인한 대상 저장소에서만 읽는다. */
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
            Optional<StoredObject> metadata = client.head(approvedKey).filter(ProductDetailImageStorageAdapter::isReadable);
            if (metadata.isEmpty()) {
                return Optional.empty();
            }
            StoredObject observed = metadata.get();
            byte[] bytes = client.read(approvedKey, (int) observed.contentLength(), observed.eTag());
            if (bytes.length != observed.contentLength() || !matchesFormat(bytes, key.group(2), observed.contentType())
                || !key.group(1).equals(sha256(bytes)) || client.head(approvedKey).filter(observed::equals).isEmpty()) {
                return Optional.empty();
            }
            return Optional.ofNullable(client.publicUrlOf(approvedKey)).filter(url -> url.regionMatches(true, 0, "https://", 0, 8));
        } catch (StorageException failure) {
            return Optional.empty();
        }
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
