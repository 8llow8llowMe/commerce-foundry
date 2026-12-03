package com.commercefoundry.domainlayer.customercareguide.adapter.in.web.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.customercareguide.adapter.in.web.dto.response.CustomerCareGuideWebResponse;
import com.commercefoundry.domainlayer.customercareguide.application.exception.CustomerCareGuideValidationMessage;
import com.commercefoundry.domainlayer.customercareguide.application.port.in.CustomerCareGuideWebUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "고객 안내", description = "요청한 언어의 현재 배송 기간·교환 및 반품 안내 게시본")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/store/customer-care-guides")
public class CustomerCareGuideWebController {

    private final CustomerCareGuideWebUseCase useCase;

    @Operation(summary = "현재 게시 안내 조회", description = "등록하지 않았거나 게시하지 않은 언어는 404입니다.")
    @PreAuthorize("permitAll()")
    @GetMapping
    public ResponseEntity<Response<CustomerCareGuideWebResponse>> published(
        @Parameter(description = "언어 제어 코드", schema = @Schema(allowableValues = {"ko", "en"}))
        @RequestParam @Pattern(regexp = CustomerCareGuideValidationMessage.LOCALE_PATTERN, message = CustomerCareGuideValidationMessage.LOCALE)
        String locale
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.published(locale)));
    }
}
