package com.commercefoundry.domainlayer.member.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.SupportAssignmentEligibilityInternalResponse;
import com.commercefoundry.domainlayer.member.application.exception.MemberValidationMessage;
import com.commercefoundry.domainlayer.member.application.port.in.SupportAssignmentEligibilityInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/support-assignment-eligibility")
public class SupportAssignmentEligibilityInternalController {

    private final SupportAssignmentEligibilityInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_support-service')")
    @GetMapping("/{memberId}")
    public ResponseEntity<Response<SupportAssignmentEligibilityInternalResponse>> lookup(
        @PathVariable @Positive(message = MemberValidationMessage.ADMIN_ACCOUNT_ID_POSITIVE) long memberId
    ) {
        return ResponseEntity.ok(Response.success(useCase.lookup(memberId)));
    }
}
