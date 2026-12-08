package com.commercefoundry.domainlayer.product.application.port.out;

import java.util.Optional;

/** 대상 저장소의 D5 관리 객체만 읽는다. 전체 바이트와 버전이 확인되면 저장소가 정한 공개 주소를 돌려준다. */
public interface ProductDetailImageStoragePort {

    Optional<String> confirm(String approvedKey);
}
