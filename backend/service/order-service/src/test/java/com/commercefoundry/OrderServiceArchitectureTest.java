package com.commercefoundry;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.equivalentTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.simpleNameEndingWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.commercefoundry.common.support.HexagonalArchitectureRules;
import com.commercefoundry.domainlayer.order.application.port.out.ManualRefundCandidatePort;
import com.commercefoundry.domainlayer.order.application.port.out.PaymentCancelPort;
import com.commercefoundry.domainlayer.order.application.port.out.PaymentQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.StockReservationPort;
import com.commercefoundry.domainlayer.order.application.port.out.StockRestorationPort;
import com.commercefoundry.domainlayer.order.application.service.ClaimAdminFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimCancellationVoidProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimManualNoRefundProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimOrderSettlementProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimRefundConfirmationPaymentProcessor;
import com.commercefoundry.security.support.ControllerAuthorizationArchTestSupport;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 컨트롤러 인가 선언 · 전역 Feign 설정 · 헥사고날 계층 의존 정적 규칙 — 이 서비스의 main 클래스만 본다.
 * 규칙과 위반 시 고치는 법은 {@link ControllerAuthorizationArchTestSupport}(인가 R0~R7) · {@link HexagonalArchitectureRules}(계층 H1~H9).
 * {@code applicationClass()} 는 인터페이스 메서드도 구현하므로 public 이다. 이 서비스 전용 규칙은 아래 {@code @Test} 로 둔다.
 */
class OrderServiceArchitectureTest extends ControllerAuthorizationArchTestSupport implements HexagonalArchitectureRules {

    @Override
    public Class<?> applicationClass() {
        return OrderServiceApplication.class;
    }

    @Test
    @DisplayName("payment 무환불 판정(PaymentCancelPort#confirmNoRefund)을 부르는 main 클래스는 ClaimCancellationVoidProcessor 하나다 — 상세 조회 · 스케줄러 · 고객 요청은 부르지 않는다 (#17 A4)")
    void onlyCancellationVoidProcessorCallsConfirmNoRefund() {
        // 이름 · 소유자로 맞춘다 — 포트 시그니처가 바뀌어도 규칙이 빈 조건으로 통과하지 않는다
        DescribedPredicate<JavaMethodCall> confirmNoRefund = new DescribedPredicate<>("call PaymentCancelPort.confirmNoRefund") {
            @Override
            public boolean test(JavaMethodCall call) {
                return "confirmNoRefund".equals(call.getTarget().getName()) && call.getTargetOwner().isAssignableTo(PaymentCancelPort.class);
            }
        };
        noClasses().that().doNotHaveFullyQualifiedName(ClaimCancellationVoidProcessor.class.getName())
            .should().callMethodWhere(confirmNoRefund)
            .because("payment 무환불 판정은 어드민 취소 거절 동작 1회당 1회만 부른다 — 자동 재시도 · 조회 경로에 붙이지 않는다(payment-guide.md §8-1)")
            .check(hexagonalTargetClasses());
    }

    @Test
    @DisplayName("payment 외부 확인 환불 기록(PaymentCancelPort#recordExternalRefund)을 부르는 main 클래스는 ClaimRefundConfirmationPaymentProcessor 하나다 — "
        + "상세 조회 · 스케줄러 · 고객 요청은 부르지 않는다 (#693)")
    void onlyRefundConfirmationPaymentProcessorCallsRecordExternalRefund() {
        // 이름 · 소유자로 맞춘다 — 포트 시그니처가 바뀌어도 규칙이 빈 조건으로 통과하지 않는다
        DescribedPredicate<JavaMethodCall> recordExternalRefund = new DescribedPredicate<>("call PaymentCancelPort.recordExternalRefund") {
            @Override
            public boolean test(JavaMethodCall call) {
                return "recordExternalRefund".equals(call.getTarget().getName()) && call.getTargetOwner().isAssignableTo(PaymentCancelPort.class);
            }
        };
        noClasses().that().doNotHaveFullyQualifiedName(ClaimRefundConfirmationPaymentProcessor.class.getName())
            .should().callMethodWhere(recordExternalRefund)
            .because("payment 외부 확인 환불 기록은 어드민 수동 환불 확정 동작 1회당 1회, 자격 확인(tx1)을 통과한 뒤에만 부른다 — 자동 재시도 · 조회 경로에 붙이지 않는다"
                + "(payment-guide.md §8)")
            .check(hexagonalTargetClasses());
    }

    @Test
    @DisplayName("payment '환불 없음' 수동 봉인(PaymentCancelPort#confirmNoRefundManually)을 부르는 main 클래스는 ClaimManualNoRefundProcessor 하나이고 그 Processor 는 실제로 부른다 — "
        + "상세 조회 · 스케줄러 · 고객 요청 · 일반 취소 거절은 부르지 않는다 (#795)")
    void onlyManualNoRefundProcessorCallsConfirmNoRefundManually() {
        // 이름 · 소유자로 맞춘다 — 인자 목록이 바뀌어도 맞는다. 메서드 이름만 바뀌면 금지 규칙은 아무 호출도 못 찾아 빈 조건으로 통과하므로,
        // 그 Processor 가 실제로 부른다는 규칙을 함께 걸어 이름 변경이 이 시험을 실패시키게 한다
        DescribedPredicate<JavaMethodCall> confirmNoRefundManually = new DescribedPredicate<>("call PaymentCancelPort.confirmNoRefundManually") {
            @Override
            public boolean test(JavaMethodCall call) {
                return "confirmNoRefundManually".equals(call.getTarget().getName()) && call.getTargetOwner().isAssignableTo(PaymentCancelPort.class);
            }
        };
        classes().that().haveFullyQualifiedName(ClaimManualNoRefundProcessor.class.getName())
            .should().callMethodWhere(confirmNoRefundManually)
            .because("금지 규칙이 이름 변경으로 빈 조건이 되지 않게 한다 — 수동 봉인을 부르는 곳은 이 Processor 다(order-flow-guide.md §5)")
            .check(hexagonalTargetClasses());
        noClasses().that().doNotHaveFullyQualifiedName(ClaimManualNoRefundProcessor.class.getName())
            .should().callMethodWhere(confirmNoRefundManually)
            .because("payment 수동 봉인은 되돌릴 수 없다 — 대표의 수동 확정 동작 1회당 1회, 플래그 · 자격 확인(tx1)을 통과한 뒤에만 부른다(order-flow-guide.md §5)")
            .check(hexagonalTargetClasses());
    }

    @Test
    @DisplayName("ClaimManualNoRefundProcessor 를 쓰는 main 클래스는 ClaimAdminFacade 하나다 — 수동 봉인이 대표의 수동 확정 흐름 밖으로 새지 않는다 (#795)")
    void onlyClaimAdminFacadeUsesManualNoRefundProcessor() {
        noClasses().that().doNotHaveFullyQualifiedName(ClaimAdminFacade.class.getName())
            .and().doNotHaveFullyQualifiedName(ClaimManualNoRefundProcessor.class.getName())
            .should().dependOnClassesThat(equivalentTo(ClaimManualNoRefundProcessor.class))
            .because("수동 봉인은 ClaimAdminFacade#confirmNoRefundManually 가 플래그 확인 → 자격 확인(tx1) → 봉인 → 거절 기록(tx2) 순으로만 부른다")
            .check(hexagonalTargetClasses());
    }

    @Test
    @DisplayName("주문 정리 Processor 는 결제 취소 · 결제 조회 · 재고 선점 · 재고 복원 포트, 원격 client, 같은 패키지의 다른 Processor 에 의존하지 않는다 — "
        + "새 환불 · 복원을 직접도 다른 Processor 를 거쳐서도 부르지 않는다 (#695)")
    void orderSettlementProcessorCallsNoRemote() {
        Class<ClaimOrderSettlementProcessor> settlement = ClaimOrderSettlementProcessor.class;
        DescribedPredicate<JavaClass> otherProcessor = resideInAPackage(settlement.getPackageName()).and(simpleNameEndingWith("Processor"))
            .and(not(equivalentTo(settlement)));
        DescribedPredicate<JavaClass> remote = assignableTo(PaymentCancelPort.class).or(assignableTo(PaymentQueryPort.class))
            .or(assignableTo(StockRestorationPort.class)).or(assignableTo(StockReservationPort.class)).or(assignableTo(ManualRefundCandidatePort.class))
            .or(resideInAPackage("..adapter.out.client..")).or(otherProcessor);
        noClasses().that().haveFullyQualifiedName(settlement.getName())
            .should().dependOnClassesThat(remote)
            .because("주문 정리는 이미 기록된 환불을 정리만 한다 — 결제사 · 재고를 부르는 Processor 를 거치는 길도 막는다. 재고 복원은 커밋 뒤 부르는 쪽이 "
                + "REFUNDED 일 때만 기존 파이프라인으로 잇는다(order-flow-guide.md §5 \"주문 정리\")")
            .check(hexagonalTargetClasses());
    }
}
