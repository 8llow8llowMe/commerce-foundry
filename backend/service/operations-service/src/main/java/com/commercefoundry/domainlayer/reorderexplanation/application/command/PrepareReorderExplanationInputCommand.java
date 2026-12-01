package com.commercefoundry.domainlayer.reorderexplanation.application.command;

import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput;
import java.util.List;
import java.util.Objects;

/** 서버가 정한 레시피와 상품 스냅숏에서 조회한 사실만 받는 애플리케이션 입력. */
public record PrepareReorderExplanationInputCommand(ReorderExplanationInput.Key key, long requestedByMemberId, Facts facts) {

    public PrepareReorderExplanationInputCommand {
        Objects.requireNonNull(key);
        Objects.requireNonNull(facts);
        if (requestedByMemberId <= 0) {
            throw new IllegalArgumentException("설명 요청자는 양수여야 합니다.");
        }
    }

    public record Facts(
        String productName, int salesWindowDays, int effectiveDays, long netSoldQuantity, long recentSoldQuantity, long previousSoldQuantity,
        long availableQuantity, Integer leadTimeDays, Long incomingQuantity, List<Uncertainty> uncertainties
    ) {

        public Facts {
            if (salesWindowDays < 14 || salesWindowDays > 365 || effectiveDays < 1 || effectiveDays > salesWindowDays
                || netSoldQuantity < 0 || recentSoldQuantity < 0 || previousSoldQuantity < 0 || availableQuantity < 0
                || (leadTimeDays != null && (leadTimeDays < 1 || leadTimeDays > 365)) || (incomingQuantity != null && incomingQuantity < 0)) {
                throw new IllegalArgumentException("재주문 설명의 스냅숏 수치가 올바르지 않습니다.");
            }
            uncertainties = List.copyOf(uncertainties);
        }
    }

    public enum Uncertainty {
        LEAD_TIME_DEFAULTED, INCOMING_UNKNOWN, INCOMING_POSSIBLY_STALE, SHORT_HISTORY, LOW_SAMPLE, STOCKOUT_NOW
    }
}
