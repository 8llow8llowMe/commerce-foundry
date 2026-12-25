package com.commercefoundry.domainlayer.order.application.info;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import java.util.Objects;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 수동 환불 확정 전 payment 외부 확인 환불 기록의 결과 (#693) — payment 가 확정을 허락한 두 결과만 담는다(그 밖은 확정 전에 예외로 막힌다).
 * 어드민 확정 응답({@code refundConfirmation})에만 싣고 상세 조회는 싣지 않는다 — 저장하지 않는 값이다(DDL 없음).
 *
 * @param outcome payment 기록 결과
 * @param channel 결제 원장에 기록된 환불 경로 — {@link Outcome#RECORDED} 에만 있고 정본이다(신고한 경로와 다를 수 있다). {@link Outcome#ALREADY_REFUNDED} 는 null
 * @param pgReconciled 결제사 잔액으로 대조한 기록인가 (#879) — false 는 운영자 근거만으로 남긴 결제사 밖 환불, null 은 모름이다({@link Outcome#ALREADY_REFUNDED} 는 늘 null)
 */
public record ClaimRefundConfirmationInfo(Outcome outcome, ManualRefundChannel channel, Boolean pgReconciled) {

    public ClaimRefundConfirmationInfo {
        Objects.requireNonNull(outcome, "outcome");
        if ((outcome == Outcome.RECORDED) != (channel != null)) {
            throw new IllegalArgumentException("channel is present only for RECORDED: " + outcome);
        }
        if (pgReconciled != null && outcome != Outcome.RECORDED) {
            throw new IllegalArgumentException("pgReconciled is present only for RECORDED: " + outcome);
        }
    }

    public static ClaimRefundConfirmationInfo recorded(ManualRefundChannel channel, Boolean pgReconciled) {
        return new ClaimRefundConfirmationInfo(Outcome.RECORDED, Objects.requireNonNull(channel, "channel"), pgReconciled);
    }

    public static ClaimRefundConfirmationInfo alreadyRefunded() {
        return new ClaimRefundConfirmationInfo(Outcome.ALREADY_REFUNDED, null, null);
    }

    @Getter
    @RequiredArgsConstructor
    public enum Outcome implements CodeNameDescribable {
        /** 결제 기록에 이 환불이 결제사 밖 확인 환불로 있다 — 이번에 남겼거나 이미 남겨져 있었다. 경로는 결제 기록의 값이다. */
        RECORDED("결제 기록에 환불 남김", "결제 기록에 이 환불을 남겼습니다. 이미 남겨져 있었으면 그 기록의 환불 방법을 따릅니다."),
        /** 이 클레임의 결제사 취소가 이미 성공해 있었다 — 결제 기록은 따로 남기지 않았다. 따로 송금했다면 이중 환불이다. */
        ALREADY_REFUNDED("결제사 환불 이미 완료", "결제사에서 이 환불이 이미 처리돼 있었습니다. 계좌 송금 등으로 따로 돌려줬다면 이중 환불인지 확인해 주세요.");

        private final String displayName;
        private final String description;
    }
}
