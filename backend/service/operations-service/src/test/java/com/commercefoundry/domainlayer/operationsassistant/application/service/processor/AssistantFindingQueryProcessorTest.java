package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.HIGH_VALUE_ORDER;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.PAYMENT_FAILURE_SPIKE;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.PAYMENT_UNKNOWN_STUCK;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.REPEATED_CANCELLATION;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.SHARED_SHIPPING_ADDRESS;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.UNRESOLVED_RETURN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;

import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantFindingSearchCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingValidationMessage;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingSummaryInfo;
import com.commercefoundry.domainlayer.operationsassistant.application.model.AssistantFindingStatusFilter;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingQueryPort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenCounts;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;

/** 어드민 탐지 결과 목록의 보이는 종류(역할 권한 ∩ OPEN 이면 켜진 종류) · 종류 조건 · 페이지 범위 · 응답 칸 (#224 P3-1). 값은 모두 가짜다. */
class AssistantFindingQueryProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");

    private final RecordingPort port = new RecordingPort();

    private static AssistantFindingProperties properties(
        boolean scan, boolean overdue, boolean unresolvedReturn, boolean paymentUnknown, boolean repeatedCancellation, boolean highValueOrder,
        boolean sharedShippingAddress, boolean paymentFailureSpike
    ) {
        return new AssistantFindingProperties(new AssistantFindingProperties.Scan(scan, null, null, null),
            new AssistantFindingProperties.OverdueFulfillment(overdue, null, null, null, null, null),
            new AssistantFindingProperties.UnresolvedReturn(unresolvedReturn, null, null, null, null, null, null),
            new AssistantFindingProperties.PaymentUnknownStuck(paymentUnknown, null, null),
            new AssistantFindingProperties.RepeatedCancellation(repeatedCancellation, null, null, null),
            new AssistantFindingProperties.HighValueOrder(highValueOrder, null, null, null, null),
            new AssistantFindingProperties.SharedShippingAddress(sharedShippingAddress, null, null, null),
            new AssistantFindingProperties.PaymentFailureSpike(paymentFailureSpike, null, null, null, null));
    }

    /** 결제 결과 미확정 · 반복 취소 회원 · 고액 주문 · 같은 배송지 여러 계정 · 결제 실패 급증 탐지는 꺼 둔다 — 그 종류의 경우는 4 · 5 · 6 · 7 · 8인자 판을 쓴다. */
    private AssistantFindingQueryProcessor processor(boolean scan, boolean overdue, boolean unresolvedReturn) {
        return processor(scan, overdue, unresolvedReturn, false);
    }

    private AssistantFindingQueryProcessor processor(boolean scan, boolean overdue, boolean unresolvedReturn, boolean paymentUnknown) {
        return processor(scan, overdue, unresolvedReturn, paymentUnknown, false);
    }

    private AssistantFindingQueryProcessor processor(
        boolean scan, boolean overdue, boolean unresolvedReturn, boolean paymentUnknown, boolean repeatedCancellation
    ) {
        return processor(scan, overdue, unresolvedReturn, paymentUnknown, repeatedCancellation, false);
    }

    private AssistantFindingQueryProcessor processor(
        boolean scan, boolean overdue, boolean unresolvedReturn, boolean paymentUnknown, boolean repeatedCancellation, boolean highValueOrder
    ) {
        return processor(scan, overdue, unresolvedReturn, paymentUnknown, repeatedCancellation, highValueOrder, false);
    }

    private AssistantFindingQueryProcessor processor(
        boolean scan, boolean overdue, boolean unresolvedReturn, boolean paymentUnknown, boolean repeatedCancellation, boolean highValueOrder,
        boolean sharedShippingAddress
    ) {
        return processor(scan, overdue, unresolvedReturn, paymentUnknown, repeatedCancellation, highValueOrder, sharedShippingAddress, false);
    }

    private AssistantFindingQueryProcessor processor(
        boolean scan, boolean overdue, boolean unresolvedReturn, boolean paymentUnknown, boolean repeatedCancellation, boolean highValueOrder,
        boolean sharedShippingAddress, boolean paymentFailureSpike
    ) {
        return new AssistantFindingQueryProcessor(port, new AssistantFindingTypePolicy(
            properties(scan, overdue, unresolvedReturn, paymentUnknown, repeatedCancellation, highValueOrder, sharedShippingAddress, paymentFailureSpike)));
    }

    private static AssistantFindingSearchCommand command(String type) {
        return new AssistantFindingSearchCommand(AssistantFindingStatusFilter.OPEN, type, 0, 20);
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER", "STAFF"})
    @DisplayName("운영자 역할은 지금 두 종류의 조회 권한을 모두 가져 켜진 두 종류를 한 질의로 읽는다")
    void operatorRolesSeeBothEnabledTypes(MemberRole role) {
        processor(true, true, true).search(command(null), AdminPermission.grantedTo(role));

        assertThat(port.calls).singleElement().satisfies(call -> {
            assertThat(call.status()).isEqualTo(AssistantFinding.Status.OPEN);
            assertThat(call.types()).containsExactlyInAnyOrder(OVERDUE_FULFILLMENT, UNRESOLVED_RETURN);
            assertThat(call.page()).isZero();
            assertThat(call.size()).isEqualTo(20);
        });
    }

    @Test
    @DisplayName("종류별 조회 권한으로 거른다 — 출고 지연은 FULFILLMENT_READ, 미처리 반품은 ORDER_READ")
    void filtersTypesByTheirReadPermission() {
        var processor = processor(true, true, true);

        processor.search(command(null), Set.of(AdminPermission.FULFILLMENT_READ));
        processor.search(command(null), Set.of(AdminPermission.ORDER_READ));

        assertThat(port.calls).extracting(Call::types).containsExactly(EnumSet.of(OVERDUE_FULFILLMENT), EnumSet.of(UNRESOLVED_RETURN));
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER"})
    @DisplayName("결제 결과 미확정은 SETTLEMENT_READ(ADMIN · OWNER)만 보고, 켜져 있으면 세 종류를 한 질의로 읽는다")
    void settlementReadersAlsoSeeStuckPayments(MemberRole role) {
        processor(true, true, true, true).search(command(null), AdminPermission.grantedTo(role));
        processor(true, true, true, true).search(command(null), Set.of(AdminPermission.SETTLEMENT_READ));

        assertThat(port.calls).extracting(Call::types).containsExactly(EnumSet.of(OVERDUE_FULFILLMENT, UNRESOLVED_RETURN, PAYMENT_UNKNOWN_STUCK),
            EnumSet.of(PAYMENT_UNKNOWN_STUCK));
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER", "STAFF"})
    @DisplayName("반복 취소 회원은 ORDER_READ 로 본다 — 운영자 역할 모두 보고, 켜져 있을 때만 OPEN 에 보이며 FULFILLMENT_READ 만으로는 보이지 않는다")
    void orderReadersSeeRepeatedCancellations(MemberRole role) {
        processor(true, true, true, false, true).search(command(null), AdminPermission.grantedTo(role));
        processor(true, true, true, false, true).search(command("REPEATED_CANCELLATION"), Set.of(AdminPermission.ORDER_READ));
        var withoutOrderRead = processor(true, true, true, false, true).search(command("REPEATED_CANCELLATION"), Set.of(AdminPermission.FULFILLMENT_READ));
        var disabled = processor(true, true, true, false, false).search(command("REPEATED_CANCELLATION"), AdminPermission.grantedTo(role));

        assertThat(port.calls).extracting(Call::types).containsExactly(EnumSet.of(OVERDUE_FULFILLMENT, UNRESOLVED_RETURN, REPEATED_CANCELLATION),
            EnumSet.of(REPEATED_CANCELLATION));
        assertThat(withoutOrderRead.getContent()).isEmpty();
        assertThat(disabled.getContent()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER", "STAFF"})
    @DisplayName("고액 주문은 ORDER_READ 로 본다 — 켜져 있을 때만 OPEN 에 보이고 FULFILLMENT_READ 만으로는 보이지 않는다")
    void orderReadersSeeHighValueOrders(MemberRole role) {
        processor(true, false, false, false, false, true).search(command(null), AdminPermission.grantedTo(role));
        var withoutOrderRead = processor(true, false, false, false, false, true).search(command("HIGH_VALUE_ORDER"), Set.of(AdminPermission.FULFILLMENT_READ));
        var disabled = processor(true, true, true, true, true, false).search(command("HIGH_VALUE_ORDER"), AdminPermission.grantedTo(role));

        assertThat(port.calls).extracting(Call::types).containsExactly(EnumSet.of(HIGH_VALUE_ORDER));
        assertThat(withoutOrderRead.getContent()).isEmpty();
        assertThat(disabled.getContent()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER", "STAFF"})
    @DisplayName("같은 배송지 여러 계정은 ORDER_READ 로 본다 — 켜져 있을 때만 OPEN 에 보이고 FULFILLMENT_READ 만으로는 보이지 않는다")
    void orderReadersSeeSharedShippingAddresses(MemberRole role) {
        processor(true, false, false, false, false, false, true).search(command(null), AdminPermission.grantedTo(role));
        var withoutOrderRead = processor(true, false, false, false, false, false, true)
            .search(command("SHARED_SHIPPING_ADDRESS"), Set.of(AdminPermission.FULFILLMENT_READ));
        var disabled = processor(true, true, true, true, true, true, false).search(command("SHARED_SHIPPING_ADDRESS"), AdminPermission.grantedTo(role));

        assertThat(port.calls).extracting(Call::types).containsExactly(EnumSet.of(SHARED_SHIPPING_ADDRESS));
        assertThat(withoutOrderRead.getContent()).isEmpty();
        assertThat(disabled.getContent()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER", "STAFF"})
    @DisplayName("결제 실패 급증은 SETTLEMENT_READ 가 있는 ADMIN · OWNER 만 본다 — 결제 결과 미확정과 플래그가 따로이고 켜져 있을 때만 OPEN 에 보인다")
    void onlySettlementReadersSeePaymentFailureSpikes(MemberRole role) {
        var visible = processor(true, false, false, false, false, false, false, true).search(command(null), AdminPermission.grantedTo(role));
        var disabled = processor(true, true, true, true, true, true, true, false).search(command("PAYMENT_FAILURE_SPIKE"), AdminPermission.grantedTo(role));

        if (role == MemberRole.ADMIN || role == MemberRole.OWNER) {
            assertThat(port.calls).extracting(Call::types).containsExactly(EnumSet.of(PAYMENT_FAILURE_SPIKE));
        } else {
            assertThat(port.calls).isEmpty();
            assertThat(visible.getContent()).isEmpty();
        }
        assertThat(disabled.getContent()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF"})
    @DisplayName("SETTLEMENT_READ 가 없는 MANAGER · STAFF 는 결제 결과 미확정을 보지 못한다 — 그 종류만 고르면 DB 를 읽지 않는 빈 페이지다")
    void managersAndStaffDoNotSeeStuckPayments(MemberRole role) {
        processor(true, true, true, true).search(command(null), AdminPermission.grantedTo(role));
        var onlyPayments = processor(true, true, true, true).search(command("PAYMENT_UNKNOWN_STUCK"), AdminPermission.grantedTo(role));

        assertThat(port.calls).singleElement().satisfies(call -> assertThat(call.types()).containsExactlyInAnyOrder(OVERDUE_FULFILLMENT, UNRESOLVED_RETURN));
        assertThat(onlyPayments.getContent()).isEmpty();
    }

    @Test
    @DisplayName("볼 수 있는 종류가 없으면(권한 없음 · CUSTOMER) DB 를 읽지 않고 요청한 페이지 크기의 빈 페이지다")
    void noVisibleTypeReturnsAnEmptyPageWithoutReading() {
        var page = processor(true, true, true).search(new AssistantFindingSearchCommand(AssistantFindingStatusFilter.OPEN, null, 3, 50),
            AdminPermission.grantedTo(MemberRole.CUSTOMER));

        assertThat(port.calls).isEmpty();
        assertThat(page.getContent()).isEmpty();
        assertThat(page.getTotalElements()).isZero();
        assertThat(page.getNumber()).isEqualTo(3);
        assertThat(page.getSize()).isEqualTo(50);
    }

    @Test
    @DisplayName("OPEN 은 꺼진 종류를 숨긴다 — 종류 플래그가 꺼졌거나 공통 스캔 플래그가 꺼지면 그 종류의 OPEN 이 남아 있어도 보이지 않는다")
    void disabledTypesAreHidden() {
        processor(true, true, false).search(command(null), AdminPermission.grantedTo(MemberRole.OWNER));
        processor(true, false, true).search(command(null), AdminPermission.grantedTo(MemberRole.OWNER));
        processor(false, true, true).search(command(null), AdminPermission.grantedTo(MemberRole.OWNER));
        processor(true, false, true).search(command("OVERDUE_FULFILLMENT"), AdminPermission.grantedTo(MemberRole.OWNER));

        assertThat(port.calls).extracting(Call::types).containsExactly(EnumSet.of(OVERDUE_FULFILLMENT), EnumSet.of(UNRESOLVED_RETURN));
    }

    @ParameterizedTest
    @EnumSource(value = AssistantFindingStatusFilter.class, names = {"RESOLVED", "EXPIRED"})
    @DisplayName("닫힌 이력(RESOLVED · EXPIRED)은 꺼진 종류도 권한만 맞으면 보인다 — 숨김 근거가 닫히지 않고 남는 OPEN 이라서다")
    void closedHistoryIgnoresTheFlags(AssistantFindingStatusFilter status) {
        processor(false, false, false).search(new AssistantFindingSearchCommand(status, null, 0, 20), AdminPermission.grantedTo(MemberRole.OWNER));
        processor(true, false, true).search(new AssistantFindingSearchCommand(status, "OVERDUE_FULFILLMENT", 0, 20), Set.of(AdminPermission.FULFILLMENT_READ));
        var outside = processor(false, false, false).search(new AssistantFindingSearchCommand(status, "OVERDUE_FULFILLMENT", 0, 20),
            Set.of(AdminPermission.ORDER_READ));

        assertThat(port.calls).extracting(Call::types).containsExactly(EnumSet.allOf(AssistantFindingType.class), EnumSet.of(OVERDUE_FULFILLMENT));
        assertThat(outside.getContent()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t "})
    @DisplayName("빈 문자열 · 공백뿐인 종류 조건은 필터 없음(null)이다 — 보이는 종류 전체를 읽는다")
    void blankTypeMeansNoFilter(String type) {
        assertThat(command(type).type()).isNull();

        processor(true, true, true).search(command(type), AdminPermission.grantedTo(MemberRole.STAFF));

        assertThat(port.calls).singleElement().satisfies(call -> assertThat(call.types()).containsExactlyInAnyOrder(OVERDUE_FULFILLMENT, UNRESOLVED_RETURN));
    }

    @Test
    @DisplayName("page × size 가 int 를 넘으면 조건을 만들 때 400 ASSISTANT_FINDING_101 로 거절해 DB 를 읽지 않는다 — 경계값은 받는다")
    void pageOffsetBeyondIntIsRejected() {
        assertThatThrownBy(() -> new AssistantFindingSearchCommand(AssistantFindingStatusFilter.OPEN, null, Integer.MAX_VALUE / 100 + 1, 100))
            .isInstanceOfSatisfying(AssistantFindingException.class, exception -> {
                assertThat(exception.getErrorCode()).isEqualTo(AssistantFindingErrorCode.PAGE_OUT_OF_RANGE);
                assertThat(exception.getErrorCode().getCode()).isEqualTo("ASSISTANT_FINDING_101");
                assertThat(exception.getErrorCode().getHttpStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
            });
        assertThatThrownBy(() -> new AssistantFindingSearchCommand(AssistantFindingStatusFilter.OPEN, null, Integer.MAX_VALUE, 2))
            .isInstanceOf(AssistantFindingException.class);
        assertThat(AssistantFindingErrorCode.PAGE_OUT_OF_RANGE.getCode() + ":" + AssistantFindingErrorCode.PAGE_OUT_OF_RANGE.getMessage())
            .as("page 하한 검증과 같은 코드 · 문구").isEqualTo(AssistantFindingValidationMessage.PAGE_RANGE);

        processor(true, true, true).search(new AssistantFindingSearchCommand(AssistantFindingStatusFilter.OPEN, null, Integer.MAX_VALUE, 1),
            AdminPermission.grantedTo(MemberRole.OWNER));
        assertThat(port.calls).singleElement().satisfies(call -> assertThat(call.page()).isEqualTo(Integer.MAX_VALUE));
    }

    @Test
    @DisplayName("종류 조건은 보이는 종류 중 그 하나만 읽는다")
    void typeConditionNarrowsToThatType() {
        processor(true, true, true).search(command("UNRESOLVED_RETURN"), AdminPermission.grantedTo(MemberRole.STAFF));

        assertThat(port.calls).singleElement().satisfies(call -> assertThat(call.types()).containsExactly(UNRESOLVED_RETURN));
    }

    @ParameterizedTest
    @ValueSource(strings = {"LOW_STOCK", "OVERDUE", "UNKNOWN"})
    @DisplayName("모르는 종류는 403 · 400 이 아니라 빈 페이지다")
    void unknownTypeIsAnEmptyPage(String type) {
        var page = processor(true, true, true).search(command(type), AdminPermission.grantedTo(MemberRole.ADMIN));

        assertThat(port.calls).isEmpty();
        assertThat(page.getContent()).isEmpty();
    }

    @Test
    @DisplayName("권한 밖 종류를 골라도 빈 페이지다")
    void typeOutsideThePermissionIsAnEmptyPage() {
        var page = processor(true, true, true).search(command("OVERDUE_FULFILLMENT"), Set.of(AdminPermission.ORDER_READ));

        assertThat(port.calls).isEmpty();
        assertThat(page.getContent()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(AssistantFindingStatusFilter.class)
    @DisplayName("상태 조건은 같은 이름의 도메인 상태로 넘긴다")
    void statusFilterMapsToTheDomainStatus(AssistantFindingStatusFilter status) {
        processor(true, true, true).search(new AssistantFindingSearchCommand(status, null, 0, 20), AdminPermission.grantedTo(MemberRole.OWNER));

        assertThat(port.calls).singleElement().satisfies(call -> assertThat(call.status().name()).isEqualTo(status.name()));
    }

    @Test
    @DisplayName("결과는 운영자 칸과 원천 상세 콘솔 경로(주문 · 클레임 상세)로 바뀌고, 총건수는 포트가 센 그대로다")
    void mapsFindingsToSummaryInfoWithTheSourceLink() {
        port.result = List.of(
            finding(902L, OVERDUE_FULFILLMENT, 7001L, AssistantFinding.Severity.WARNING),
            finding(901L, UNRESOLVED_RETURN, 8001L, AssistantFinding.Severity.CRITICAL).resolve(NOW.plusSeconds(60)),
            finding(900L, PAYMENT_UNKNOWN_STUCK, 9001L, AssistantFinding.Severity.CRITICAL),
            finding(899L, REPEATED_CANCELLATION, 9_007_199_254_740_993L, AssistantFinding.Severity.WARNING),
            finding(898L, HIGH_VALUE_ORDER, 7002L, AssistantFinding.Severity.WARNING),
            finding(897L, SHARED_SHIPPING_ADDRESS, 7003L, AssistantFinding.Severity.WARNING),
            finding(896L, PAYMENT_FAILURE_SPIKE, 1L, AssistantFinding.Severity.WARNING));
        port.total = 42;

        Page<AssistantFindingSummaryInfo> page = processor(true, true, true, true, true, true, true, true)
            .search(command(null), AdminPermission.grantedTo(MemberRole.OWNER));

        assertThat(page.getTotalElements()).isEqualTo(42);
        // 결제 결과 미확정은 결제 상세 화면이 없어 결제 목록의 결과 미확정 필터로 고정 — 결제 아이디(PG 주문번호와 같은 값)를 경로에 넣지 않는다.
        // 반복 취소 회원은 회원 필터 화면이 없어 취소 클레임 목록으로 고정 — 회원 아이디를 경로에 넣지 않는다.
        assertThat(page.getContent()).extracting(AssistantFindingSummaryInfo::findingId, AssistantFindingSummaryInfo::linkPath)
            .containsExactly(tuple(902L, "/admin/orders/7001"), tuple(901L, "/admin/claims/8001"), tuple(900L, "/admin/payments?status=UNKNOWN"),
                tuple(899L, "/admin/claims?type=CANCELLATION"), tuple(898L, "/admin/orders/7002"), tuple(897L, "/admin/orders/7003"),
                tuple(896L, "/admin/payments?status=FAILED"));
        assertThat(page.getContent().get(2).sourceId()).isEqualTo(9001L);
        assertThat(page.getContent().get(3).sourceId()).isEqualTo(9_007_199_254_740_993L);
        assertThat(page.getContent().get(1)).satisfies(info -> {
            assertThat(info.type()).isEqualTo(UNRESOLVED_RETURN);
            assertThat(info.status()).isEqualTo(AssistantFinding.Status.RESOLVED);
            assertThat(info.severity()).isEqualTo(AssistantFinding.Severity.CRITICAL);
            assertThat(info.sourceId()).isEqualTo(8001L);
            assertThat(info.occurredAt()).isEqualTo(NOW.minusSeconds(3600));
            assertThat(info.firstDetectedAt()).isEqualTo(NOW);
            assertThat(info.lastSeenAt()).isEqualTo(NOW);
            assertThat(info.resolvedAt()).isEqualTo(NOW.plusSeconds(60));
        });
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER", "STAFF"})
    @DisplayName("설명할 수 있는 종류는 OPEN 목록에 보이는 종류와 같다 — 꺼진 종류 · 권한 밖 · 모르는 종류는 비어 있다")
    void explainableTypesMatchTheOpenList(MemberRole role) {
        var permissions = AdminPermission.grantedTo(role);
        var processor = processor(true, true, false, true, true, true, false, true);

        processor.search(command(null), permissions);

        var explainable = EnumSet.allOf(AssistantFindingType.class);
        explainable.removeIf(type -> processor.visibleOpenType(type.name(), permissions).isEmpty());
        assertThat(port.calls).singleElement().satisfies(call -> assertThat(call.types()).isEqualTo(explainable));
        assertThat(processor.visibleOpenType("OVERDUE_FULFILLMENT", permissions)).contains(OVERDUE_FULFILLMENT);
        assertThat(processor.visibleOpenType("FUTURE_KIND", permissions)).isEmpty();
        assertThat(processor(false, true, true).visibleOpenType("OVERDUE_FULFILLMENT", permissions)).isEmpty();
    }

    private static AssistantFinding finding(long id, AssistantFindingType type, long sourceId, AssistantFinding.Severity severity) {
        var item = new AssistantFindingObservation.Item(sourceId, NOW.minusSeconds(3600), severity == AssistantFinding.Severity.CRITICAL ? 3 : 1, severity);
        return AssistantFinding.open(id, type, item, NOW);
    }

    private record Call(AssistantFinding.Status status, Set<AssistantFindingType> types, int page, int size) {
    }

    private static final class RecordingPort implements AssistantFindingQueryPort {

        final List<Call> calls = new ArrayList<>();
        List<AssistantFinding> result = List.of();
        long total;

        @Override
        public Page<AssistantFinding> findPage(AssistantFinding.Status status, Set<AssistantFindingType> types, int page, int size) {
            calls.add(new Call(status, EnumSet.copyOf(types), page, size));
            return new PageImpl<>(result, PageRequest.of(page, size), Math.max(total, result.size()));
        }

        @Override
        public AssistantFindingOpenCounts countOpen(AssistantFindingType type) {
            throw new AssertionError("목록은 건수를 세지 않는다");
        }

        @Override
        public Optional<AssistantFindingScan> findScan(AssistantFindingType type) {
            throw new AssertionError("목록은 스캔 상태를 읽지 않는다");
        }
    }
}
