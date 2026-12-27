package com.commercefoundry.domainlayer.withdrawal.application.service.processor;

import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalException;
import com.commercefoundry.domainlayer.withdrawal.application.info.WithdrawalPreviewInfo;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.MemberOrderObservationPort;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult.ClaimStatusCount;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult.OrderStatusCount;
import com.commercefoundry.domainlayer.withdrawal.domain.model.WithdrawalBlocker;
import com.commercefoundry.global.properties.WithdrawalProperties;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 탈퇴 가능 여부 판정 (#884). 미리보기(BE-3a)와 실행(BE-3b)이 함께 쓴다. order-service 의 주문 · 클레임 저장 상태를 관측하고 막는 사유를 센다.
 *
 * <p><b>트랜잭션을 걸지 않는다</b> — order-service 원격 호출이 있어 DB 커넥션을 쥔 채 기다리지 않게 한다. 회원 확인은 Facade 가 먼저 member 컨텍스트의
 * 짧은 읽기 트랜잭션으로 끝낸다.
 *
 * <p>판정은 order 의 사실만 본다(결제 원장 미연결). 관측하지 못하면 포트의 {@link WithdrawalException}(503)이 그대로 올라간다 — 0 건 · 탈퇴 가능으로 바꾸지 않는다.
 */
@Component
@RequiredArgsConstructor
public class WithdrawalPreviewProcessor {

    private final MemberOrderObservationPort memberOrderObservationPort;
    private final WithdrawalProperties withdrawalProperties;

    /**
     * @param socialProviders 회원에 연결된 간편 로그인 제공자 — member 컨텍스트가 활성 고객을 확인하며 읽은 값
     * @throws WithdrawalException {@code WITHDRAWAL_CHECK_UNAVAILABLE} — 주문 · 클레임을 관측하지 못했다
     */
    public WithdrawalPreviewInfo preview(long memberId, List<SocialProvider> socialProviders) {
        List<WithdrawalPreviewInfo.Blocker> blockers = blockersOf(memberOrderObservationPort.observe(memberId));
        List<String> providerNames = socialProviders.stream().distinct().sorted().map(provider -> provider.name().toLowerCase(Locale.ROOT)).toList();
        return new WithdrawalPreviewInfo(blockers.isEmpty(), blockers, providerNames);
    }

    /**
     * 탈퇴 실행(BE-3b)이 미리보기와 같은 기준으로 다시 판정한다.
     *
     * @throws WithdrawalException {@code WITHDRAWAL_CHECK_UNAVAILABLE} — 주문 · 클레임을 관측하지 못했다
     */
    public boolean isWithdrawable(long memberId) {
        return blockersOf(memberOrderObservationPort.observe(memberId)).isEmpty();
    }

    /**
     * 막는 사유별 건수. 0 건인 사유는 빼고 {@link WithdrawalBlocker} 선언 순서로 낸다. 주문은 주문 수, 클레임은 클레임 수다 — 같은 주문의 클레임이 따로 세어진다.
     * 어댑터가 모든 건수의 합이 {@code long} 안인 관측만 넘기므로 {@code addExact} 는 넘치지 않는다(넘치는 응답은 계약 위반 · {@code AUTH_065}).
     */
    List<WithdrawalPreviewInfo.Blocker> blockersOf(MemberOrderObservationQueryResult observation) {
        boolean blockDeliveredOrders = withdrawalProperties.blockDeliveredOrders();
        Map<WithdrawalBlocker, Long> counts = new EnumMap<>(WithdrawalBlocker.class);
        for (OrderStatusCount order : observation.orderStatusCounts()) {
            if (order.count() > 0) {
                WithdrawalBlocker.ofOrderStatus(order.status(), blockDeliveredOrders).ifPresent(blocker -> counts.merge(blocker, order.count(), Math::addExact));
            }
        }
        for (ClaimStatusCount claim : observation.claimStatusCounts()) {
            if (claim.count() > 0) {
                WithdrawalBlocker.ofClaim(claim.type(), claim.status()).ifPresent(blocker -> counts.merge(blocker, claim.count(), Math::addExact));
            }
        }
        // EnumMap 은 키를 선언 순서로 돈다 — 응답의 고정 순서다
        return counts.entrySet().stream().map(entry -> new WithdrawalPreviewInfo.Blocker(entry.getKey(), entry.getValue())).toList();
    }
}
