package com.commercefoundry.domainlayer.notification.adapter.out.client.support;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.OperatorNotificationRecipientClient;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationErrorCode;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 운영자 수신자 한 페이지 (#224). 서킷은 auth 의 기존 인스턴스({@code auth-service})를 쓴다 — 4xx 는 서킷 실패로 세지 않는다.
 *
 * <p>응답 해석은 서킷 밖에서 한다 — 대상이 정상 응답한 비정상 본문이 서킷을 열지 않게. 모든 실패는 원인 · 원격 본문 없이
 * {@code RECIPIENTS_UNAVAILABLE} 하나다.
 */
@Component
@RequiredArgsConstructor
public class OperatorNotificationRecipientInternalResponseSupport {

    public static final int PAGE_SIZE = 100;
    static final String CIRCUIT = "auth-service";

    private final CircuitBreakerRegistry registry;

    /** {@code afterId} 보다 큰 아이디를 오름차순으로 최대 {@link #PAGE_SIZE} 개. 성공 봉투 · 정규형 양의 long 문자열 · 엄격한 증가만 받는다. */
    public List<Long> page(OperatorNotificationRecipientClient client, String authority, long afterId) {
        Response<OperatorNotificationRecipientClient.RecipientPage> response;
        try {
            response = registry.circuitBreaker(CIRCUIT).executeSupplier(() -> client.page(authority, afterId, PAGE_SIZE));
        } catch (RuntimeException exception) {
            throw new NotificationException(NotificationErrorCode.RECIPIENTS_UNAVAILABLE);
        }
        try {
            return normalize(response, afterId);
        } catch (RuntimeException exception) {
            throw new NotificationException(NotificationErrorCode.RECIPIENTS_UNAVAILABLE);
        }
    }

    private static List<Long> normalize(Response<OperatorNotificationRecipientClient.RecipientPage> response, long afterId) {
        if (response == null || response.dataHeader() == null || !response.dataHeader().success() || response.dataBody() == null
            || response.dataBody().memberIds() == null || response.dataBody().memberIds().size() > PAGE_SIZE) {
            throw new IllegalArgumentException("Invalid recipients");
        }
        long previous = afterId;
        var result = new ArrayList<Long>(response.dataBody().memberIds().size());
        for (String raw : response.dataBody().memberIds()) {
            long id = Long.parseLong(raw);
            if (id <= previous || !Long.toString(id).equals(raw)) {
                throw new IllegalArgumentException("Invalid recipients");
            }
            result.add(id);
            previous = id;
        }
        return List.copyOf(result);
    }
}
