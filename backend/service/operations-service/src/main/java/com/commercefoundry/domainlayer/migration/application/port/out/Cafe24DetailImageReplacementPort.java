package com.commercefoundry.domainlayer.migration.application.port.out;

import java.util.List;
import java.util.regex.Pattern;

/** 등록된 상품의 현재 본문에서 승인한 외부 이미지를 관리 이미지로 바꾸는 경계. */
public interface Cafe24DetailImageReplacementPort {

    /**
     * 계약과 대조한 응답만 반환한다. 실패는 재시도 여부가 정해진 오류 코드의 예외로 전달한다. 응답을 받지 못한 실패에서는 본문이 이미 바뀌었을 수 있다.
     *
     * @param version 방금 읽은 상품 버전. 그 사이 상품이 수정됐으면 바꾸지 않는다
     */
    Replaced replace(long productId, long version, List<Approval> approvals);

    /**
     * 사람이 승인한 (원본 해시, 관리 키). 형식은 product-service 의 교체 요청 검증과 같고, 어긋나면 만들 수 없다.
     */
    record Approval(String sourceSha256, String storageKey) {

        private static final Pattern SOURCE_SHA256 = Pattern.compile("[0-9a-f]{64}");
        private static final Pattern STORAGE_KEY = Pattern.compile("products/migrated/[0-9a-f]{64}\\.(?:jpg|png|webp)");

        public Approval {
            if (sourceSha256 == null || !SOURCE_SHA256.matcher(sourceSha256).matches() || storageKey == null || !STORAGE_KEY.matcher(storageKey).matches()) {
                throw new IllegalArgumentException("승인의 원본 해시 또는 관리 키 형식이 올바르지 않습니다.");
            }
        }

        @Override
        public String toString() {
            return "Approval[redacted]";
        }
    }

    /**
     * 개수는 {@code replacedImages} 를 빼면 국문 · 영문 본문의 참조 수다.
     *
     * @param version 교체 뒤 상품 버전. 교체가 0건이면 요청한 버전 그대로다
     * @param replacedImages 참조가 하나 이상 바뀐 승인의 수. 이 칸이 없는 구버전 product-service 의 응답이면 null(모름)이다
     * @param unresolved 결과 본문에 남은, 관리 이미지가 아닌 참조
     * @param unconfirmed 승인은 있지만 관리 객체를 확인하지 못해 원문으로 둔 참조. {@code unresolved} 에 포함된다
     * @param sanitized 저장 전 정제에서 허용 목록 밖의 내용이 빠졌다
     */
    record Replaced(long version, long replaced, Long replacedImages, long unresolved, long unconfirmed, boolean sanitized) {
    }
}
