package com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.request.ReorderExplanationResultRequest;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.response.ReorderExplanationResultResponse;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.in.ReorderExplanationResultInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
@RequiredArgsConstructor
@PreAuthorize("hasAuthority('SERVICE_product-service')")
public class ReorderExplanationResultInternalController {

    private final ReorderExplanationResultInternalUseCase useCase;

    @PostMapping("/internal/v1/reorder-explanations/results")
    @PreAuthorize("hasAuthority('SERVICE_product-service')")
    public ResponseEntity<Response<ReorderExplanationResultResponse>> find(@RequestBody ReorderExplanationResultRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.find(request.toQuery())));
    }
}
