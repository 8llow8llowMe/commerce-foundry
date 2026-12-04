package com.commercefoundry.domainlayer.reorderexplanation.application.port.out;

import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Uncertainty;
import java.util.List;

public interface ReorderExplanationProviderPort {

    /**
     * 한 번만 전송하여 설명 한 필드의 JSON을 얻는다.
     * 물리 요청이 없었음이 확실할 때만 NotSent를 던진다. SDK 재시도와 대체 호출을 포함하지 않는다.
     * 사용량 한도가 소진되면 BudgetExceeded를 던진다.
     */
    String generate(Facts facts);

    /** 모델이 볼 수 있는 필드의 허용 목록. 자유 문구와 식별자는 전달하지 않는다. */
    record Facts(
        int salesWindowDays, int effectiveDays, long netSoldQuantity, long recentSoldQuantity, long previousSoldQuantity,
        long availableQuantity, Integer leadTimeDays, Long incomingQuantity, List<Uncertainty> uncertainties
    ) {

        public Facts {
            uncertainties = List.copyOf(uncertainties);
        }
    }

    final class NotSent extends RuntimeException {
    }

    final class BudgetExceeded extends RuntimeException {
    }
}
