package com.commercefoundry.domainlayer.product.adapter.in.web.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.CategoryAvailabilityResponse;
import com.commercefoundry.domainlayer.product.application.port.in.CategoryAvailabilityUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "카테고리", description = "스토어프론트 카테고리 메뉴")
@RestController
@RequiredArgsConstructor
public class CategoryAvailabilityController {

    private final CategoryAvailabilityUseCase categoryAvailabilityUseCase;

    @Operation(
        summary = "공개 카테고리 시장별 판매 가능 여부 조회",
        description = "market=KR을 지원한다. 표시 언어는 판정에 영향을 주지 않는다. 공개 트리의 각 ID에 기존 SHOP 검색 범위 내 판매 가능 상품의 존재 여부를 반환한다."
    )
    @PreAuthorize("permitAll()")
    @GetMapping("/api/v1/categories/availability")
    public ResponseEntity<Response<List<CategoryAvailabilityResponse>>> getAvailability(@RequestParam String market) {
        return ResponseEntity.ok(Response.success(categoryAvailabilityUseCase.getAvailability(market)));
    }
}
