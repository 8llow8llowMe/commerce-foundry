package com.commercefoundry.domainlayer.migration.adapter.out.client.support;

import static com.commercefoundry.domainlayer.migration.adapter.out.client.support.Cafe24DetailImageInternalResponses.PRODUCT_DISABLED_CODE;
import static com.commercefoundry.domainlayer.migration.adapter.out.client.support.Cafe24DetailImageInternalResponses.PRODUCT_NOT_FOUND_CODE;
import static com.commercefoundry.domainlayer.migration.adapter.out.client.support.Cafe24DetailImageInternalResponses.isCount;
import static com.commercefoundry.domainlayer.migration.adapter.out.client.support.Cafe24DetailImageInternalResponses.isProduct;

import com.commercefoundry.domainlayer.migration.adapter.out.client.feign.Cafe24DetailImageReplacementClient;
import com.commercefoundry.domainlayer.migration.adapter.out.client.feign.Cafe24DetailImageReplacementClient.ApprovedImage;
import com.commercefoundry.domainlayer.migration.adapter.out.client.feign.Cafe24DetailImageReplacementClient.ReplacementRequest;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageReplacementPort.Approval;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageReplacementPort.Replaced;
import com.commercefoundry.global.support.RemoteResultCodes;
import feign.FeignException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 상세 이미지 교체의 서킷 · 예외 변환과 응답 대조.
 *
 * <ul>
 *   <li>버전부터 다시 읽으면 풀릴 수 있다(재시도) — 409 {@code PRODUCT_010}(그 사이 상품 수정), 408 · 429 · 5xx({@code PRODUCT_DETAIL_IMAGE_002} 포함),
 *       타임아웃 · 응답 유실, 서킷 열림.</li>
 *   <li>다시 보내도 같다(재시도 없음) — product 쪽 꺼짐, 상품 없음, 본문 교체 거절 {@code 003} · 길이 초과 {@code 004}, 그 밖의 4xx.</li>
 *   <li>2xx 인데 계약과 다르다(재시도 없음) — 본문이 이미 바뀌었을 수 있어 따로 알린다.</li>
 * </ul>
 * 원격 본문 · 관리 키 · 원인은 예외와 로그에 싣지 않는다.
 */
@Slf4j
@Component
public class Cafe24DetailImageReplacementInternalResponseSupport {

    static final String CIRCUIT = "product-detail-image-replacement";

    private final CircuitBreaker circuitBreaker;

    public Cafe24DetailImageReplacementInternalResponseSupport(CircuitBreakerRegistry registry) {
        this.circuitBreaker = registry.circuitBreaker(CIRCUIT);
    }

    public Replaced replace(Cafe24DetailImageReplacementClient client, long productId, long version, List<Approval> approvals) {
        var request = new ReplacementRequest(version, approvals.stream()
            .map(approval -> new ApprovedImage(approval.sourceSha256(), approval.storageKey())).toList());
        ResponseEntity<byte[]> response;
        try {
            response = circuitBreaker.executeSupplier(() -> client.replace(productId, request));
        } catch (FeignException.FeignClientException rejection) {
            throw new MigrationException(classify(rejection));
        } catch (RuntimeException failure) {
            // Feign · 서킷 · 서비스 토큰 오류의 원문과 cause 를 경계 밖에 전달하지 않는다. 원인 구분은 예외 이름으로만 남긴다.
            log.warn("cafe24 detail image replacement failed. causeType={}", failure.getClass().getSimpleName());
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE);
        }
        if (response == null || response.getStatusCode().value() != HttpStatus.OK.value()) {
            throw unverified();
        }
        return replacedOf(Cafe24DetailImageInternalResponses.dataBody(response.getBody())
            .orElseThrow(Cafe24DetailImageReplacementInternalResponseSupport::unverified), productId, version, approvals.size());
    }

    private static MigrationErrorCode classify(FeignException.FeignClientException rejection) {
        String resultCode = Cafe24DetailImageInternalResponses.resultCode(rejection);
        log.warn("cafe24 detail image replacement rejected. status={}, resultCode={}", rejection.status(), RemoteResultCodes.loggable(resultCode));
        HttpStatus status = HttpStatus.resolve(rejection.status());
        if (status == HttpStatus.REQUEST_TIMEOUT || status == HttpStatus.TOO_MANY_REQUESTS) {
            return MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE;
        }
        if (status == HttpStatus.NOT_FOUND && PRODUCT_NOT_FOUND_CODE.equals(resultCode)) {
            return MigrationErrorCode.DETAIL_IMAGE_PRODUCT_NOT_FOUND;
        }
        if (status != HttpStatus.CONFLICT || resultCode == null) {
            return MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_REJECTED;
        }
        return switch (resultCode) {
            case PRODUCT_DISABLED_CODE -> MigrationErrorCode.DETAIL_IMAGE_PRODUCT_DISABLED;
            case "PRODUCT_010" -> MigrationErrorCode.DETAIL_IMAGE_PRODUCT_CHANGED;
            case "PRODUCT_DETAIL_IMAGE_003" -> MigrationErrorCode.DETAIL_IMAGE_BODY_REFUSED;
            case "PRODUCT_DETAIL_IMAGE_004" -> MigrationErrorCode.DETAIL_IMAGE_BODY_TOO_LONG;
            default -> MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_REJECTED;
        };
    }

    private static Replaced replacedOf(JsonNode data, long productId, long requestedVersion, int approvals) {
        var version = data.path("version");
        var replaced = data.path("replacedReferences");
        var unresolved = data.path("unresolvedReferences");
        var unconfirmed = data.path("unconfirmedReferences");
        var sanitized = data.path("sanitized");
        if (!isProduct(data, productId) || !isCount(version) || !isCount(replaced) || !isCount(unresolved) || !isCount(unconfirmed) || !sanitized.isBoolean()
            || unconfirmed.longValue() > unresolved.longValue()) {
            throw unverified();
        }
        // 교체가 0건이면 저장하지 않아 버전이 그대로이고, 저장했으면 반드시 오른다.
        boolean versionMatches = replaced.longValue() == 0 ? version.longValue() == requestedVersion : version.longValue() > requestedVersion;
        if (!versionMatches) {
            throw unverified();
        }
        return new Replaced(version.longValue(), replaced.longValue(), replacedImagesOf(data.path("replacedImages"), replaced.longValue(), approvals),
            unresolved.longValue(), unconfirmed.longValue(), sanitized.booleanValue());
    }

    /** 칸이 없으면 이 값을 모르는 구버전 product-service 다. 본문은 정상으로 바뀌었으므로 실패로 만들지 않고 null(모름)로 둔다. */
    private static Long replacedImagesOf(JsonNode images, long replaced, int approvals) {
        if (images.isMissingNode()) {
            return null;
        }
        if (!isCount(images) || (images.longValue() == 0) != (replaced == 0) || images.longValue() > replaced || images.longValue() > approvals) {
            throw unverified();
        }
        return images.longValue();
    }

    private static MigrationException unverified() {
        log.warn("cafe24 detail image replacement response does not match the contract.");
        return new MigrationException(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNVERIFIED);
    }
}
