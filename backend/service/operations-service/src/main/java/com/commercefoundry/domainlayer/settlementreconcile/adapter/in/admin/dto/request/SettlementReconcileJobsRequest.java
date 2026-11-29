package com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.settlementreconcile.application.exception.SettlementReconcileValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;

public record SettlementReconcileJobsRequest(
    @Schema(type = "string", format = "date", description = "다시 대사할 첫 PG 매출일 (KST, 포함). 오늘로부터 90일 전까지", example = "2026-09-01")
    @NotNull(message = SettlementReconcileValidationMessage.FROM_REQUIRED)
    LocalDate from,

    @Schema(type = "string", format = "date", description = "다시 대사할 마지막 PG 매출일 (KST, 포함). 어제까지", example = "2026-11-29")
    @NotNull(message = SettlementReconcileValidationMessage.TO_REQUIRED)
    LocalDate to
) {
}
