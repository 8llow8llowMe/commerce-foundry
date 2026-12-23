package com.commercefoundry.domainlayer.product.application.port.out;

import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageException;
import java.util.Optional;

/** 대상 저장소의 D5 관리 객체만 읽는다. 전체 바이트와 버전이 확인되면 저장소가 정한 공개 주소를 돌려준다. */
public interface ProductDetailImageStoragePort {

    /**
     * @return 확인된 객체의 공개 주소. 비어 있으면 관리 키가 아니거나, 객체가 없거나, 내용이 키와 다르다고 <b>확정</b>한 것이다
     * @throws ProductDetailImageException {@code STORAGE_UNDETERMINED} — 지금은 판정할 수 없다(저장소 장애 · 거절, 읽는 도중 객체가 바뀜, 공개 주소 설정 문제).
     *     부재로 보지 않는다
     */
    Optional<String> confirm(String approvedKey);
}
