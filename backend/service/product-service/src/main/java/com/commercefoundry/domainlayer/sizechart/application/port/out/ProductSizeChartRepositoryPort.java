package com.commercefoundry.domainlayer.sizechart.application.port.out;

import com.commercefoundry.domainlayer.sizechart.domain.model.ProductSizeCell;
import com.commercefoundry.domainlayer.sizechart.domain.model.ProductSizeChart;
import com.commercefoundry.domainlayer.sizechart.domain.model.ProductSizeRow;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** 상품 사이즈표 저장. 칸은 행 아이디 in 절 한 번으로만 읽는다. */
public interface ProductSizeChartRepositoryPort {

    Optional<ProductSizeChart> findByProductId(long productId);

    /** 이 템플릿으로 표를 만든 상품 아이디. 표는 삭제한 상품에도 남으므로 삭제 여부는 상품 컨텍스트가 본다. */
    List<Long> findProductIdsByTemplateId(long templateId);

    /** 노출 순서 → 아이디 오름차순. */
    List<ProductSizeRow> findRowsByChartId(long sizeChartId);

    /** 빈 컬렉션이면 쿼리 없이 빈 목록이다. */
    List<ProductSizeCell> findCellsByRowIds(Collection<Long> rowIds);

    /**
     * 상품의 표를 통째로 바꾼다. 없으면 만들고, 있으면 머리만 고친 뒤 행 · 칸을 한 문장으로 지우고 다시 넣는다.
     * 새 표의 업무 리비전은 0이고, 기존 표는 칸만 바뀌거나 같은 내용이어도 저장된 리비전을 1 올린다. 입력 리비전은 쓰지 않는다.
     * 호출 전에 템플릿 행을 같은 트랜잭션에서 잠가 둔다 — 이 메서드는 그다음 상품 표 행을 잠근다.
     */
    void replace(ProductSizeChart chart, List<ProductSizeRow> rows, List<ProductSizeCell> cells);

    /** Template is already locked. Compare the locked chart baseline BEFORE deleting any children; null means captured absence. */
    ProductSizeChart replaceIfUnchanged(ProductSizeChart chart, List<ProductSizeRow> rows, List<ProductSizeCell> cells,
        Long expectedChartId, Long expectedRevision);

    /**
     * 이 템플릿을 쓰는 표를 칸 · 행까지 지우고 지운 표 수를 돌려준다. 호출 전에 템플릿 행을 같은 트랜잭션에서 잠가 둔다 — 새 표가 붙지 못한다.
     * 표 행도 잠근 뒤 지운다. 다른 템플릿으로 옮기는 저장은 그 템플릿만 잠그므로, 잠그지 않으면 옮겨 간 표의 칸을 지울 수 있다.
     */
    int deleteByTemplateId(long templateId);

}
