package com.commercefoundry.domainlayer.pagedocument.adapter.out.storage;

import com.commercefoundry.domainlayer.pagedocument.application.port.out.PageImageStoragePort;
import com.commercefoundry.domainlayer.pagedocument.application.port.out.query.PageImageQueryResult;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageFormat;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageUploadKey;
import com.commercefoundry.storage.client.ObjectStorageClient;
import com.commercefoundry.storage.client.StorageException;
import com.commercefoundry.storage.client.StoredObject;
import com.commercefoundry.storage.image.ImageFormat;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 페이지 이미지 업로드 서명 · 검증 · 비공개 복사 (#75). 확정은 HEAD 크기 · MIME · strong ETag 검증, ETag 조건부 range 의 시그니처 판별,
 * 같은 ETag 조건의 copy 를 한 번에 묶는다. 복사본은 공개 prefix 밖({@code page-media/})에 두고 브라우저 · 중간 캐시가 저장하지 않게 한다.
 */
@Component
@RequiredArgsConstructor
public class PageImageStorageAdapter implements PageImageStoragePort {
    public static final String CACHE_CONTROL = "private, no-store";
    private static final String TARGET_PREFIX = "page-media/";

    private final ObjectStorageClient storage;

    @Override
    public PageImageQueryResult.Ticket issue(long pageId, long actorId, PageImageUploadKey key, long contentLength) {
        try {
            var ticket = storage.presignPut(key.sourceKey(pageId, actorId), key.format().contentType(), contentLength);
            return new PageImageQueryResult.Ticket(ticket.uploadUrl(), ticket.method(), ticket.headers(), ticket.expiresAt());
        } catch (StorageException exception) {
            throw translate(exception);
        }
    }

    @Override
    public PageImageQueryResult.Stored copyToPage(long pageId, long actorId, PageImageUploadKey key) {
        PageImageFormat format = key.format();
        String sourceKey = key.sourceKey(pageId, actorId);
        try {
            // 다른 페이지 · 다른 운영자의 키는 이 namespace 에 없으므로 없는 업로드와 같은 404 다
            StoredObject source = storage.head(sourceKey).orElseThrow(() -> new PageDocumentException(Reason.UPLOAD_NOT_FOUND));
            if (!PageImageFormat.allowsSize(source.contentLength())) {
                throw new PageDocumentException(Reason.IMAGE_SIZE);
            }
            String eTag = source.eTag();
            if (!isStrongETag(eTag)) {
                throw new PageDocumentException(Reason.IMAGE_STORAGE);
            }
            if (ImageFormat.ofContentType(source.contentType()).filter(declared -> declared.contentType().equals(format.contentType())).isEmpty()) {
                throw new PageDocumentException(Reason.IMAGE_FORMAT);
            }
            byte[] signature = storage.readRange(sourceKey, ImageFormat.DETECTION_LENGTH, eTag);
            if (ImageFormat.detect(signature).filter(detected -> detected.contentType().equals(format.contentType())).isEmpty()) {
                throw new PageDocumentException(Reason.IMAGE_FORMAT);
            }
            String targetKey = targetKey(pageId, actorId, key, eTag);
            storage.copy(sourceKey, targetKey, format.contentType(), CACHE_CONTROL, eTag);
            // 원본은 지우지 않는다 — 복사 응답을 잃어도 같은 키로 다시 확정한다. 만료는 외부 uploads/ 수명 주기가 맡는다
            return new PageImageQueryResult.Stored(targetKey, source.contentLength());
        } catch (StorageException exception) {
            throw translate(exception);
        }
    }

    @Override
    public Optional<byte[]> read(String objectKey, long contentLength) {
        try {
            var stored = storage.head(objectKey);
            if (stored.isEmpty() || stored.get().contentLength() != contentLength) {
                return Optional.empty();
            }
            return Optional.of(storage.read(objectKey, (int) contentLength, stored.get().eTag()));
        } catch (StorageException exception) {
            if (exception.reason() == StorageException.Reason.NOT_FOUND) {
                return Optional.empty();
            }
            throw new PageDocumentException(Reason.IMAGE_STORAGE);
        }
    }

    /**
     * 같은 운영자 · 업로드 · ETag 의 재시도는 같은 키로 복사한다. 확정 뒤 서버가 새로 만드는 자산 아이디와 무관하고, 해시라 업로드 키도 드러나지 않는다.
     */
    static String targetKey(long pageId, long actorId, PageImageUploadKey key, String eTag) {
        return TARGET_PREFIX + pageId + "/" + sha256Hex(actorId + ":" + key.id() + ":" + eTag) + "." + key.format().extension();
    }

    /** RFC 9110 strong entity-tag — 따옴표로 감싼 비어 있지 않은 opaque 값. weak({@code W/}) · 빈 값이면 조건부 읽기 · 복사로 묶을 수 없다. */
    private static boolean isStrongETag(String value) {
        if (value == null || value.length() < 3 || value.charAt(0) != '"' || value.charAt(value.length() - 1) != '"') {
            return false;
        }
        return value.substring(1, value.length() - 1).chars()
            .allMatch(character -> character == 0x21 || character >= 0x23 && character <= 0x7e || character >= 0x80 && character <= 0xff);
    }

    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private static PageDocumentException translate(StorageException exception) {
        // SDK 원인은 싣지 않는다 — URL · 자격 증명 · 객체 키가 들어 있을 수 있다
        return new PageDocumentException(switch (exception.reason()) {
            case NOT_FOUND -> Reason.UPLOAD_NOT_FOUND;
            case CHANGED -> Reason.UPLOAD_CHANGED;
            default -> Reason.IMAGE_STORAGE;
        });
    }
}
