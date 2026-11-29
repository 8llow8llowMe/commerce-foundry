package com.commercefoundry.domainlayer.product.application.port.out;

import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlock;
import java.util.Collection;
import java.util.List;

/** 상품 상세 콘텐츠 블록 저장소 (#810). 블록과 블록 이미지 참조를 함께 다룬다. */
public interface ProductContentBlockRepositoryPort {

    /**
     * 상품의 블록을 노출 순서대로, 블록 이미지 아이디를 채워 돌려준다. 블록 한 번 · 블록 이미지 한 번(in 절) — 블록 수와 무관하게 쿼리 최대 2회다.
     * 블록이 없으면 빈 목록이다.
     */
    List<ProductContentBlock> findAllByProductId(long productId);

    /**
     * 상품의 블록 전체를 바꾼다 — 기존 블록 · 블록 이미지 참조를 지우고 새로 넣는다. 호출자 트랜잭션 안에서 상품 버전 CAS 뒤에 부른다.
     *
     * @param blocks 새 블록(새 아이디). 모두 {@code productId} 의 블록이어야 한다. 빈 목록이면 지우기만 한다
     */
    void replaceAll(long productId, List<ProductContentBlock> blocks);

    /**
     * 갤러리에서 빠진 이미지(삭제 · 대표로 전환)를 가리키는 블록 이미지 참조를 지운다 — 블록은 남는다. 정지 이미지 교체가 같은 트랜잭션에서 부른다.
     * 빈 컬렉션이면 쿼리 없이 끝난다.
     */
    void deleteImageReferences(long productId, Collection<Long> imageIds);
}
