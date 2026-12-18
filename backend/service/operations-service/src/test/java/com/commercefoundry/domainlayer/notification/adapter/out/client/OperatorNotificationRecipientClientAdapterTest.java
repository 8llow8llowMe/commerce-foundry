package com.commercefoundry.domainlayer.notification.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.OperatorNotificationRecipientClient;
import com.commercefoundry.domainlayer.notification.adapter.out.client.support.OperatorNotificationRecipientInternalResponseSupport;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationErrorCode;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationException;
import com.commercefoundry.domainlayer.notification.application.port.out.OperatorNotificationRecipientQueryPort;
import com.commercefoundry.domainlayer.notification.domain.model.OperatorNotificationRecipients;
import com.commercefoundry.security.principal.AdminPermission;
import feign.Feign;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.SpringMvcContract;

/** 권한별 운영자 수신자 (#224 P1-2) — keyset 페이지 순회 · 권한 전달 · 1,000명 상한 · 실패 시 일부 반환 없음. */
class OperatorNotificationRecipientClientAdapterTest {
    private static final String AUTHORITY = "ORDER_READ";

    private final OperatorNotificationRecipientClient client = mock(OperatorNotificationRecipientClient.class);
    private final OperatorNotificationRecipientClientAdapter adapter = new OperatorNotificationRecipientClientAdapter(client,
        new OperatorNotificationRecipientInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));

    @Test
    void walksPagesWithTheLastIdAndForwardsTheSameAuthority() {
        when(client.page(AUTHORITY, 0L, 100)).thenReturn(page(LongStream.rangeClosed(1, 100)));
        when(client.page(AUTHORITY, 100L, 100)).thenReturn(page(LongStream.of(205, 300)));

        assertThat(adapter.findActiveOperatorIds(AdminPermission.ORDER_READ)).hasSize(102).startsWith(1L).endsWith(100L, 205L, 300L);

        var pages = inOrder(client);
        pages.verify(client).page(AUTHORITY, 0L, 100);
        pages.verify(client).page(AUTHORITY, 100L, 100);
        pages.verifyNoMoreInteractions();
    }

    @Test
    void noOperatorWithTheAuthorityIsAnEmptyListNotAFailure() {
        when(client.page(AUTHORITY, 0L, 100)).thenReturn(page(LongStream.empty()));

        assertThat(adapter.findActiveOperatorIds(AdminPermission.ORDER_READ)).isEmpty();
        verify(client, times(1)).page(AUTHORITY, 0L, 100);
    }

    @Test
    void exactlyTheCapNeedsOneMoreEmptyPageToConfirmTheEnd() {
        when(client.page(eq(AUTHORITY), anyLong(), eq(100))).thenAnswer(invocation -> {
            long after = invocation.getArgument(1);
            return after >= OperatorNotificationRecipients.MAX_RECIPIENTS ? page(LongStream.empty()) : page(LongStream.rangeClosed(after + 1, after + 100));
        });

        assertThat(adapter.findActiveOperatorIds(AdminPermission.ORDER_READ)).hasSize(OperatorNotificationRecipients.MAX_RECIPIENTS)
            .doesNotHaveDuplicates().isSorted();
        verify(client, times(OperatorNotificationRecipientClientAdapter.MAX_PAGES)).page(eq(AUTHORITY), anyLong(), eq(100));
    }

    @Test
    void moreThanTheCapFailsInsteadOfNotifyingOnlySomeOperators() {
        when(client.page(eq(AUTHORITY), anyLong(), eq(100))).thenAnswer(invocation -> {
            long after = invocation.getArgument(1);
            return page(LongStream.rangeClosed(after + 1, after + 100));
        });

        assertThatThrownBy(() -> adapter.findActiveOperatorIds(AdminPermission.ORDER_READ)).isInstanceOf(NotificationException.class)
            .extracting(error -> ((NotificationException) error).getErrorCode()).isEqualTo(NotificationErrorCode.RECIPIENTS_UNAVAILABLE);
        verify(client, times(11)).page(eq(AUTHORITY), anyLong(), eq(100));
        reset(client);

        // 1,000명 뒤 끝 페이지에 한 명만 더 있어도 실패다 — 절삭하지 않는다.
        when(client.page(eq(AUTHORITY), anyLong(), eq(100))).thenAnswer(invocation -> {
            long after = invocation.getArgument(1);
            return after >= OperatorNotificationRecipients.MAX_RECIPIENTS ? page(LongStream.of(after + 1)) : page(LongStream.rangeClosed(after + 1, after + 100));
        });
        assertThatThrownBy(() -> adapter.findActiveOperatorIds(AdminPermission.ORDER_READ)).isInstanceOf(NotificationException.class);
        verify(client, times(11)).page(eq(AUTHORITY), anyLong(), eq(100));
    }

    @Test
    void malformedUnorderedNoncanonicalAndOversizedPagesFailClosedWithoutTheRemoteBody() {
        var oversized = LongStream.rangeClosed(1, 101).mapToObj(Long::toString).toList();
        for (List<String> values : List.of(List.of("0"), List.of("-3"), List.of("01"), List.of("+7"), List.of("2", "1"), List.of("1", "1"),
            List.of("9223372036854775808"), List.of("secret-body"), oversized)) {
            when(client.page(AUTHORITY, 0L, 100)).thenReturn(Response.success(new OperatorNotificationRecipientClient.RecipientPage(values)));
            assertThatThrownBy(() -> adapter.findActiveOperatorIds(AdminPermission.ORDER_READ)).isInstanceOf(NotificationException.class)
                .hasNoCause().hasMessageNotContaining("secret-body");
        }
        when(client.page(AUTHORITY, 0L, 100)).thenReturn(Response.success(new OperatorNotificationRecipientClient.RecipientPage(null)));
        assertThatThrownBy(() -> adapter.findActiveOperatorIds(AdminPermission.ORDER_READ)).isInstanceOf(NotificationException.class).hasNoCause();
        when(client.page(AUTHORITY, 0L, 100)).thenReturn(null);
        assertThatThrownBy(() -> adapter.findActiveOperatorIds(AdminPermission.ORDER_READ)).isInstanceOf(NotificationException.class).hasNoCause();
    }

    @Test
    void laterPageMustStayAboveTheKeysetCursor() {
        when(client.page(AUTHORITY, 0L, 100)).thenReturn(page(LongStream.rangeClosed(1, 100)));
        when(client.page(AUTHORITY, 100L, 100)).thenReturn(page(LongStream.of(100, 101)));

        assertThatThrownBy(() -> adapter.findActiveOperatorIds(AdminPermission.ORDER_READ)).isInstanceOf(NotificationException.class);
    }

    @Test
    void laterPageTransportFailureReturnsNothingAndHidesTheCause() {
        when(client.page(AUTHORITY, 0L, 100)).thenReturn(page(LongStream.rangeClosed(1, 100)));
        when(client.page(AUTHORITY, 100L, 100)).thenThrow(new IllegalStateException("private-response"));

        assertThatThrownBy(() -> adapter.findActiveOperatorIds(AdminPermission.ORDER_READ)).isInstanceOf(NotificationException.class)
            .hasNoCause().hasMessageNotContaining("private-response");
    }

    @Test
    void openCircuitFailsWithoutCallingAuth() {
        var registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("auth-service").transitionToOpenState();
        var openAdapter = new OperatorNotificationRecipientClientAdapter(client, new OperatorNotificationRecipientInternalResponseSupport(registry));

        assertThatThrownBy(() -> openAdapter.findActiveOperatorIds(AdminPermission.ORDER_READ)).isInstanceOf(NotificationException.class).hasNoCause();
        verify(client, never()).page(eq(AUTHORITY), anyLong(), eq(100));
    }

    @Test
    void missingOrUnsupportedAuthorityIsAProgrammingErrorBeforeAnyCall() {
        assertThatThrownBy(() -> adapter.findActiveOperatorIds(null)).isInstanceOf(NullPointerException.class);
        for (var authority : AdminPermission.values()) {
            if (!OperatorNotificationRecipientQueryPort.SUPPORTED_AUTHORITIES.contains(authority)) {
                assertThatThrownBy(() -> adapter.findActiveOperatorIds(authority)).isInstanceOf(IllegalArgumentException.class);
            }
        }
        verifyNoInteractions(client);
        assertThat(OperatorNotificationRecipientQueryPort.SUPPORTED_AUTHORITIES).containsExactlyInAnyOrder(AdminPermission.FULFILLMENT_READ,
            AdminPermission.ORDER_READ, AdminPermission.CS_READ, AdminPermission.INVENTORY_READ, AdminPermission.CATALOG_READ, AdminPermission.REPORT_READ);
    }

    @Test
    void everySupportedAuthorityIsSentByItsName() {
        for (var authority : OperatorNotificationRecipientQueryPort.SUPPORTED_AUTHORITIES) {
            when(client.page(authority.name(), 0L, 100)).thenReturn(page(LongStream.of(7)));
            assertThat(adapter.findActiveOperatorIds(authority)).containsExactly(7L);
        }
    }

    @Test
    void feignSendsAuthorityCursorAndPageSizeOnTheInternalPath() {
        var requests = new ArrayList<URI>();
        var feignClient = Feign.builder().contract(new SpringMvcContract())
            .client((request, options) -> {
                requests.add(URI.create(request.url()));
                return feign.Response.builder().status(200).request(request).build();
            })
            .decoder((response, type) -> page(LongStream.of(7)))
            .target(OperatorNotificationRecipientClient.class, "http://auth-service");
        var transportAdapter = new OperatorNotificationRecipientClientAdapter(feignClient,
            new OperatorNotificationRecipientInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));

        assertThat(transportAdapter.findActiveOperatorIds(AdminPermission.ORDER_READ)).containsExactly(7L);

        assertThat(requests).hasSize(1);
        assertThat(requests.getFirst().getPath()).isEqualTo("/internal/v1/operator-notification-recipients");
        assertThat(requests.getFirst().getRawQuery()).contains("authority=ORDER_READ", "afterId=0", "size=100");
    }

    private static Response<OperatorNotificationRecipientClient.RecipientPage> page(LongStream ids) {
        return Response.success(new OperatorNotificationRecipientClient.RecipientPage(ids.mapToObj(Long::toString).toList()));
    }
}
