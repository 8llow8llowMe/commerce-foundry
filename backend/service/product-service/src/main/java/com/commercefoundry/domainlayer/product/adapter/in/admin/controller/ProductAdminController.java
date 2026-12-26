package com.commercefoundry.domainlayer.product.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.item.ProductListAdminItem;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request.ProductCreateRequest;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request.ProductPricingUpdateRequest;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request.ProductCategoryUpdateRequest;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request.ProductHeaderUpdateRequest;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductHeaderUpdateAdminResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request.ProductImageUploadRequest;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductCreateAdminResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductDetailAdminResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductImageUploadAdminResponse;
import com.commercefoundry.domainlayer.product.application.command.ProductAdminSearchCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductValidationMessage;
import com.commercefoundry.domainlayer.product.application.model.ProductAdminSortType;
import com.commercefoundry.domainlayer.product.application.model.ProductAvailabilityFilter;
import com.commercefoundry.domainlayer.product.application.model.ProductSaleStatusFilter;
import com.commercefoundry.domainlayer.product.application.port.in.ProductAdminUseCase;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 어드민 상품 관리. {@code /api/v1/admin/**} 은 URL 규칙이 운영자 역할을 먼저 요구하고, 메서드의 {@code AdminAuthority.CATALOG_*} 이 기능 권한으로 다시 막는다
 * ({@code security-guide.md} §5-1). 고객 상품 조회({@code ProductWebController})와 DTO 를 공유하지 않는다.
 *
 * <p>파라미터 검증은 Spring MVC 의 메서드 검증이 한다 — 클래스에 {@code @Validated} 를 달지 않는다 ({@code coding-conventions.md} §8-2).
 * 판매 상태 · 판매 가능 상태 조건은 domain enum 이 아니라 application/model 의 입력 enum 으로 받는다 — 컨트롤러는 domain 을 쓰지 않는다 (H1).
 */
@Tag(name = "[어드민] 상품 관리", description = "숨김 포함 상품 목록 · 상세 · 등록 · 이미지 업로드 발급")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/products")
public class ProductAdminController {

    private static final int MAX_KEYWORD_LENGTH = 100;
    private static final int MAX_PAGE_SIZE = 100;

    private final ProductAdminUseCase productAdminUseCase;

    @Operation(summary = "기존 상품 옵션 이름·순서 수정", description = "은퇴 행을 포함한 기존 그룹·값 전체 아이디를 보내고 한국어·영문 이름과 배열 순서를 편집한다. "
        + "nameEn 미지정/null은 기존 번역 유지, 빈 값은 삭제한다. "
        + "추가·누락·그룹 이동·중복 이름은 400 PRODUCT_013이다. 동일 값은 버전을 유지하며 오래된 버전은 409 PRODUCT_010이다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PRODUCT_OPTIONS_REPLACE")
    @PutMapping("/{productId}/options")
    public ResponseEntity<Response<ProductDetailAdminResponse>> updateOptions(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "상품 아이디") @PathVariable @Positive(message = ProductValidationMessage.ID_POSITIVE) long productId,
        @RequestBody @Valid com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request.ProductOptionsUpdateRequest request
    ) {
        return ResponseEntity.ok(Response.success(productAdminUseCase.updateOptions(request.toCommand(productId, member.memberId()))));
    }

    @Operation(summary = "상품 맞춤 제작 설정 전체 교체", description = "맞춤 제작 사용 여부 · 안내 문구 · 소요일과 고객 입력 항목(치수 등)을 한 번에 바꾼다. "
        + "항목은 키(fieldKey)로 구분한다 — 같은 키는 같은 항목으로 고치고, 빠진 키는 지우고, 새 키는 더한다. 이미 받은 주문의 입력값은 그대로이고, "
        + "장바구니에 담긴 입력은 주문할 때 바뀐 항목으로 다시 확인한다. 맞춤 제작을 꺼도 항목은 남는다. "
        + "키 중복 · 숫자 범위 · 증분 · 글자 수 설정 오류는 400 PRODUCT_011, 오래된 버전은 409 PRODUCT_010, 바뀐 것이 없으면 버전을 유지한다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PRODUCT_CUSTOM_ORDER_REPLACE")
    @PutMapping("/{productId}/custom-order")
    public ResponseEntity<Response<ProductDetailAdminResponse>> updateCustomOrder(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "상품 아이디") @PathVariable @Positive(message = ProductValidationMessage.ID_POSITIVE) long productId,
        @RequestBody @Valid com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request.ProductCustomOrderUpdateRequest request
    ) {
        return ResponseEntity.ok(Response.success(productAdminUseCase.updateCustomOrder(request.toCommand(productId, member.memberId()))));
    }

    @Operation(summary = "상품 정지 이미지 전체 교체", description = "기존 imageId 또는 신규 uploadKey로 최대 8장(대표 한 장)을 교체한다. "
        + "빈 배열은 정지 이미지 연결 삭제, VIDEO는 보존한다. 동일 요청도 버전이 증가하며 오래된 버전과 잠금 시간 초과 · 교착은 409 PRODUCT_010이다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PRODUCT_IMAGES_REPLACE")
    @PutMapping("/{productId}/images")
    public ResponseEntity<Response<ProductDetailAdminResponse>> updateImages(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "상품 아이디") @PathVariable @Positive(message = ProductValidationMessage.ID_POSITIVE) long productId,
        @RequestBody @Valid com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request.ProductImagesUpdateRequest request
    ) {
        return ResponseEntity.ok(Response.success(productAdminUseCase.updateImages(request.toCommand(productId, member.memberId()))));
    }

    @Operation(summary = "상품 가격 수정", description = "기본 판매가 · 정가를 전체 교체하고 편집용 상세를 반환한다. 정가 생략/null은 삭제다. "
        + "현재 상품 통화를 유지하며 SKU 추가금과 판매중 최저가 규칙을 검사한다(400 PRODUCT_016). 동일 값은 버전을 유지한다. "
        + "오래된 버전은 동일 값이어도 409 PRODUCT_010, 삭제 상품은 404 PRODUCT_001이다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PRODUCT_PRICING_REPLACE")
    @PutMapping("/{productId}/pricing")
    public ResponseEntity<Response<ProductDetailAdminResponse>> updatePricing(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "상품 아이디") @PathVariable @Positive(message = ProductValidationMessage.ID_POSITIVE) long productId,
        @RequestBody @Valid ProductPricingUpdateRequest request
    ) {
        return ResponseEntity.ok(Response.success(productAdminUseCase.updatePricing(request.toCommand(productId, member.memberId()))));
    }

    @Operation(summary = "상품 카테고리 수정", description = "대표 · 진열 카테고리를 전체 교체하고 편집용 상세를 반환한다. 대표는 진열 목록에 자동 포함한다. "
        + "동일 요청도 버전이 증가한다. 오래된 버전은 409 PRODUCT_010, 삭제 상품은 404 PRODUCT_001, 없는 카테고리는 400 PRODUCT_012, 잠금 충돌은 409 PRODUCT_045다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PRODUCT_CATEGORIES_REPLACE")
    @PutMapping("/{productId}/categories")
    public ResponseEntity<Response<ProductDetailAdminResponse>> updateCategories(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "상품 아이디") @PathVariable @Positive(message = ProductValidationMessage.ID_POSITIVE) long productId,
        @RequestBody @Valid ProductCategoryUpdateRequest request
    ) {
        return ResponseEntity.ok(Response.success(productAdminUseCase.updateCategories(request.toCommand(productId, member.memberId()))));
    }

    @Operation(summary = "상품 기본 정보 수정", description = "상품명·요약·상세 HTML·판매 상태·노출 여부와 version을 전체 교체한다. "
        + "카테고리·가격·옵션·SKU·이미지는 바꾸지 않는다. 오래된 version은 409 PRODUCT_010, 삭제된 상품은 404 PRODUCT_001이다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PRODUCT_UPDATE")
    @PutMapping("/{productId}/header")
    public ResponseEntity<Response<ProductHeaderUpdateAdminResponse>> updateHeader(
        @AuthenticationPrincipal MemberPrincipal member,
        @PathVariable @Positive(message = ProductValidationMessage.ID_POSITIVE) long productId,
        @RequestBody @Valid ProductHeaderUpdateRequest request
    ) {
        return ResponseEntity.ok(Response.success(productAdminUseCase.updateHeader(request.toCommand(productId, member.memberId()))));
    }

    @Operation(summary = "상품 삭제", description = "숨김 · 판매 종료로 바꾸고 삭제 시각을 기록한다. 자식 데이터와 기존 재고 선점은 유지한다. "
        + "재삭제도 200(dataBody=null), 없으면 404 PRODUCT_001. 버전 파라미터는 없으며 동시 변경은 409 PRODUCT_010. 다시 조회한 뒤 재시도한다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @AdminAudited(action = "PRODUCT_DELETE")
    @DeleteMapping("/{productId}")
    public ResponseEntity<Response<Void>> delete(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "상품 아이디") @PathVariable @Positive(message = ProductValidationMessage.ID_POSITIVE) long productId
    ) {
        productAdminUseCase.delete(productId, member.memberId());
        return ResponseEntity.ok(Response.success(null));
    }

    @Operation(
        summary = "상품 등록",
        description = "상품을 만들고 201 과 저장된 상세(편집용 상세 조회와 같은 모양)를 돌려준다. 등록한 어드민은 토큰의 memberId 다. "
            + "customOrder 는 선택이며 생략하면 맞춤 제작 꺼짐이다(항목 규칙은 PUT /custom-order 와 같고 설정 오류는 400 PRODUCT_011). "
            + "images 는 선택이며 본인에게 발급된 uploadKey 와 THUMBNAIL/GALLERY 유형으로 최대 8장(대표 한 장)을 첨부한다. 생략하면 이미지 없이 등록한다. "
            + "상세 HTML 은 허용 목록으로 정제해 저장하고 빠진 것이 있으면 descriptionHtmlSanitized=true 다. "
            + "SKU 는 그룹 순서대로 고른 옵션 값 이름으로 조합을 가리킨다 — 옵션 없는 상품은 SKU 한 개. initialStock 을 준 SKU 는 재고 행과 입고 이력이 함께 생기고, "
            + "주지 않은 SKU 는 품절로 생긴다. 없는 카테고리는 400(PRODUCT_012), 옵션 · SKU 구성은 400(PRODUCT_013), 같은 조합 SKU 는 400(PRODUCT_014), "
            + "가격 규칙(통화 · 판매중 SKU 중 추가금 0 필수)은 400(PRODUCT_016), 카테고리 변경과 겹쳐 잠금을 얻지 못하면 409(PRODUCT_045)다. "
            + "같은 본문을 두 번 보내면 상품이 두 개 생긴다(Idempotency-Key 없음 — 지우면 된다)."
    )
    @AdminAudited(action = "PRODUCT_CREATE")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @PostMapping
    public ResponseEntity<Response<ProductCreateAdminResponse>> create(
        @AuthenticationPrincipal MemberPrincipal member,
        @RequestBody @Valid ProductCreateRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(Response.success(productAdminUseCase.create(request.toCommand(member.memberId()))));
    }

    @Operation(
        summary = "상품 이미지 업로드 발급",
        description = "브라우저가 스토리지에 직접 올릴 임시 자리(서명 주소)를 준다(201). 받은 uploadUrl 에 method · headers 그대로 파일을 보내고, "
            + "상품 저장 때 uploadKey 를 넣는다. 키는 발급한 어드민만 쓸 수 있고, 저장하지 않은 업로드는 하루 뒤 지워진다. "
            + "형식은 JPEG · PNG · WebP(아니면 400 PRODUCT_033), 크기는 1B~10MB(아니면 400 PRODUCT_034)다. "
            + "스토리지 장애는 503(PRODUCT_035), 스토리지 설정이 꺼져 있으면 503(PRODUCT_036)이다 — 이미지 없는 등록은 된다."
    )
    @AdminAudited(action = "PRODUCT_IMAGE_UPLOAD_ISSUE")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @PostMapping("/image-uploads")
    public ResponseEntity<Response<ProductImageUploadAdminResponse>> issueImageUpload(
        @AuthenticationPrincipal MemberPrincipal member,
        @RequestBody ProductImageUploadRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(Response.success(
            productAdminUseCase.issueImageUpload(member.memberId(), request.contentType(), request.contentLength())
        ));
    }

    @Operation(summary = "상품 상세 조회 (편집용)", description = "숨김 상품과 은퇴 옵션 · 판매 종료 SKU 를 포함한 저장 설정이다. 삭제 상품은 404 다. 재고 · 원가는 별도 API 로 조회한다.")
    @PreAuthorize(AdminAuthority.CATALOG_READ)
    @GetMapping("/{productId}")
    public ResponseEntity<Response<ProductDetailAdminResponse>> getProduct(
        @Parameter(description = "상품 아이디") @PathVariable @Positive(message = ProductValidationMessage.ID_POSITIVE) long productId
    ) {
        return ResponseEntity.ok(Response.success(productAdminUseCase.getProduct(productId)));
    }


    @Operation(
        summary = "상품 목록 조회 (숨김 포함)",
        description = "어드민 표용 페이지 목록이다(전체 건수 포함). 조건을 주지 않으면 숨김 · 판매 종료 상품까지 전체다. "
            + "keyword 는 상품명 부분 일치(대소문자 무시, 앞뒤 공백은 빼고 비면 조건 없음)이고, categoryId 는 하위 카테고리를 포함하며 없는 카테고리면 빈 목록이다. "
            + "availability 는 재고를 반영한 판매 가능 상태로 고객 화면 뱃지와 같은 규칙이다(재고 미등록 SKU 는 품절, 판매중 SKU 가 없으면 판매 종료). "
            + "가격은 저장된 기본 판매가 · 정가 그대로다."
    )
    @PreAuthorize(AdminAuthority.CATALOG_READ)
    @GetMapping
    public ResponseEntity<Response<PageResponse<ProductListAdminItem>>> searchProducts(
        @Parameter(description = "상품명 검색어 — 부분 일치, 대소문자 무시 (100자 이하)") @RequestParam(required = false)
        @Size(max = MAX_KEYWORD_LENGTH, message = ProductValidationMessage.PRODUCT_KEYWORD_SIZE_MAX) String keyword,
        @Parameter(description = "진열 카테고리 아이디 — 하위 카테고리 포함. 없으면 전체") @RequestParam(required = false)
        @Positive(message = ProductValidationMessage.CATEGORY_ID_POSITIVE) Long categoryId,
        @Parameter(description = "저장된 판매 상태 — ON_SALE(판매중) · STOP_SELLING(판매 종료). 없으면 전체") @RequestParam(required = false)
        ProductSaleStatusFilter saleStatus,
        @Parameter(description = "스토어프론트 노출 여부. 없으면 숨김 포함 전체") @RequestParam(required = false) Boolean visible,
        @Parameter(description = "재고를 반영한 판매 가능 상태 — ON_SALE(판매중) · SOLD_OUT(품절) · STOP_SELLING(판매 종료). 없으면 전체")
        @RequestParam(required = false) ProductAvailabilityFilter availability,
        @Parameter(description = "정렬 — NEWEST(최신순, 기본) · NAME_ASC(상품명순). 같은 값끼리는 최신순")
        @RequestParam(defaultValue = "NEWEST") ProductAdminSortType sortType,
        @Parameter(description = "페이지 (0부터)") @RequestParam(defaultValue = "0") @PositiveOrZero(message = ProductValidationMessage.PAGE_MIN) int page,
        @Parameter(description = "페이지 크기 (1~100)") @RequestParam(defaultValue = "20")
        @Min(value = 1, message = ProductValidationMessage.SIZE_RANGE) @Max(value = MAX_PAGE_SIZE, message = ProductValidationMessage.SIZE_RANGE) int size
    ) {
        ProductAdminSearchCommand command = ProductAdminSearchCommand.builder()
            .keyword(keyword)
            .categoryId(categoryId)
            .saleStatus(saleStatus)
            .visible(visible)
            .availability(availability)
            .sortType(sortType)
            .page(page)
            .size(size)
            .build();
        return ResponseEntity.ok().body(Response.success(productAdminUseCase.searchProducts(command)));
    }
}
