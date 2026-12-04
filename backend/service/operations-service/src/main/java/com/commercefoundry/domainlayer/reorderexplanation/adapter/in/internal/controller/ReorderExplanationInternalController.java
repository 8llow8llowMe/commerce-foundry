package com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.request.ReorderExplanationRegistrationRequest;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.response.ReorderExplanationRegistrationResponse;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.in.ReorderExplanationRegistrationUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/reorder-explanations")
@PreAuthorize("hasAuthority('SERVICE_product-service')")
public class ReorderExplanationInternalController {

    private final ReorderExplanationRegistrationUseCase useCase;

    @PostMapping
    public ResponseEntity<Response<ReorderExplanationRegistrationResponse>> register(@RequestBody ReorderExplanationRegistrationRequest request) {
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(Response.success(useCase.register(request.toCommand())));
    }
}
