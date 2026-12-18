package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.UNRESOLVED_RETURN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantFindingSearchCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingSummaryInfo;
import com.commercefoundry.domainlayer.operationsassistant.application.model.AssistantFindingStatusFilter;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingQueryPort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

/** 어드민 탐지 결과 목록의 보이는 종류(역할 권한 ∩ 켜진 종류) · 종류 조건 · 응답 칸 (#224 P3-1). 값은 모두 가짜다. */
class AssistantFindingQueryProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");

    private final RecordingPort port = new RecordingPort();

    private static AssistantFindingProperties properties(boolean scan, boolean overdue, boolean unresolvedReturn) {
        return new AssistantFindingProperties(new AssistantFindingProperties.Scan(scan, null, null, null),
            new AssistantFindingProperties.OverdueFulfillment(overdue, null, null, null, null, null),
            new AssistantFindingProperties.UnresolvedReturn(unresolvedReturn, null, null, null, null, null, null));
    }

    private AssistantFindingQueryProcessor processor(boolean scan, boolean overdue, boolean unresolvedReturn) {
        return new AssistantFindingQueryProcessor(port, properties(scan, overdue, unresolvedReturn));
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
    @DisplayName("꺼진 종류는 숨긴다 — 종류 플래그가 꺼졌거나 공통 스캔 플래그가 꺼지면 그 종류의 OPEN 이 남아 있어도 보이지 않는다")
    void disabledTypesAreHidden() {
        processor(true, true, false).search(command(null), AdminPermission.grantedTo(MemberRole.OWNER));
        processor(true, false, true).search(command(null), AdminPermission.grantedTo(MemberRole.OWNER));
        processor(false, true, true).search(command(null), AdminPermission.grantedTo(MemberRole.OWNER));
        processor(true, false, true).search(command("OVERDUE_FULFILLMENT"), AdminPermission.grantedTo(MemberRole.OWNER));

        assertThat(port.calls).extracting(Call::types).containsExactly(EnumSet.of(OVERDUE_FULFILLMENT), EnumSet.of(UNRESOLVED_RETURN));
    }

    @Test
    @DisplayName("종류 조건은 보이는 종류 중 그 하나만 읽는다")
    void typeConditionNarrowsToThatType() {
        processor(true, true, true).search(command("UNRESOLVED_RETURN"), AdminPermission.grantedTo(MemberRole.STAFF));

        assertThat(port.calls).singleElement().satisfies(call -> assertThat(call.types()).containsExactly(UNRESOLVED_RETURN));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PAYMENT_UNKNOWN_STUCK", "OVERDUE", "UNKNOWN"})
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
            finding(901L, UNRESOLVED_RETURN, 8001L, AssistantFinding.Severity.CRITICAL).resolve(NOW.plusSeconds(60)));
        port.total = 42;

        Page<AssistantFindingSummaryInfo> page = processor(true, true, true).search(command(null), AdminPermission.grantedTo(MemberRole.OWNER));

        assertThat(page.getTotalElements()).isEqualTo(42);
        assertThat(page.getContent()).extracting(AssistantFindingSummaryInfo::findingId, AssistantFindingSummaryInfo::linkPath)
            .containsExactly(tuple(902L, "/admin/orders/7001"), tuple(901L, "/admin/claims/8001"));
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

    @Test
    @DisplayName("모든 종류가 조회 권한 · 콘솔 경로를 가진다 — 종류를 더하면 switch 가 컴파일로 요구한다")
    void everyTypeHasAReadPermissionAndALink() {
        for (AssistantFindingType type : AssistantFindingType.values()) {
            assertThat(AssistantFindingQueryProcessor.readPermission(type)).isNotNull();
            assertThat(AssistantFindingQueryProcessor.linkPath(type, 1L)).startsWith("/admin/").endsWith("/1");
        }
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
    }
}
