package com.commercefoundry.domainlayer.notification.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.NotificationRecipientClient;
import com.commercefoundry.domainlayer.notification.adapter.out.client.support.NotificationRecipientInternalResponseSupport;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationException;
import com.commercefoundry.security.principal.AdminPermission;
import feign.Feign;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.SpringMvcContract;

class NotificationRecipientAdapterTest {
    private final NotificationRecipientClient client = mock(NotificationRecipientClient.class);
    private final NotificationRecipientAdapter adapter = new NotificationRecipientAdapter(client,
        new NotificationRecipientInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));

    @Test
    void completesAllPagesBeforeReturning() {
        when(client.page(null, 100, null)).thenReturn(page(LongStream.rangeClosed(1, 100).mapToObj(Long::toString).toList()));
        when(client.page(100L, 100, null)).thenReturn(page(List.of("101")));
        assertThat(adapter.findAllActiveAdminIds()).hasSize(101).endsWith(100L, 101L);
    }

    @Test
    void forwardsTheSameAuthorityOnEveryPage() {
        when(client.page(null, 100, "CS_READ")).thenReturn(page(LongStream.rangeClosed(1, 100).mapToObj(Long::toString).toList()));
        when(client.page(100L, 100, "CS_READ")).thenReturn(page(List.of("101")));

        assertThat(adapter.findAllActiveAdminIds(AdminPermission.CS_READ)).hasSize(101).endsWith(100L, 101L);
        var pages = inOrder(client);
        pages.verify(client).page(null, 100, "CS_READ");
        pages.verify(client).page(100L, 100, "CS_READ");
        pages.verifyNoMoreInteractions();
    }

    @Test
    void feignOmitsAbsentAuthorityAndSendsPresentAuthority() {
        var queries = new ArrayList<String>();
        var feignClient = Feign.builder().contract(new SpringMvcContract())
            .client((request, options) -> {
                queries.add(URI.create(request.url()).getRawQuery());
                return feign.Response.builder().status(200).request(request).build();
            })
            .decoder((response, type) -> page(List.of("7")))
            .target(NotificationRecipientClient.class, "http://auth-service");
        var transportAdapter = new NotificationRecipientAdapter(feignClient,
            new NotificationRecipientInternalResponseSupport(CircuitBreakerRegistry.ofDefaults()));

        assertThat(transportAdapter.findAllActiveAdminIds()).containsExactly(7L);
        assertThat(transportAdapter.findAllActiveAdminIds(AdminPermission.CS_READ)).containsExactly(7L);

        assertThat(queries).hasSize(2);
        assertThat(queries.getFirst()).isEqualTo("size=100");
        assertThat(queries.getLast()).contains("size=100", "authority=CS_READ").doesNotContain("afterId");
    }

    @Test
    void malformedEmptyUnorderedAndNoncanonicalPagesFailClosed() {
        for (List<String> values : List.of(List.<String>of(), List.of("0"), List.of("01"), List.of("2", "1"), List.of("1", "1"),
            List.of("9223372036854775808"), List.of("secret-body"))) {
            when(client.page(null, 100, null)).thenReturn(page(values));
            assertThatThrownBy(adapter::findAllActiveAdminIds).isInstanceOf(NotificationException.class).hasNoCause()
                .hasMessageNotContaining("secret-body");
        }
    }

    @Test
    void laterPageFailureAndRecipientCapFailClosed() {
        when(client.page(null, 100, null)).thenReturn(page(LongStream.rangeClosed(1, 100).mapToObj(Long::toString).toList()));
        when(client.page(100L, 100, null)).thenThrow(new IllegalStateException("private-response"));
        assertThatThrownBy(adapter::findAllActiveAdminIds).isInstanceOf(NotificationException.class).hasNoCause();
        reset(client);
        when(client.page(any(), eq(100), isNull())).thenAnswer(invocation -> {
            Long after = invocation.getArgument(0);
            long first = after == null ? 1 : after + 1;
            return page(LongStream.range(first, first + 100).mapToObj(Long::toString).toList());
        });
        assertThatThrownBy(adapter::findAllActiveAdminIds).isInstanceOf(NotificationException.class);
        verify(client, times(11)).page(any(), eq(100), isNull());
    }

    private Response<NotificationRecipientClient.RecipientPage> page(List<String> ids) {
        return Response.success(new NotificationRecipientClient.RecipientPage(ids));
    }
}
