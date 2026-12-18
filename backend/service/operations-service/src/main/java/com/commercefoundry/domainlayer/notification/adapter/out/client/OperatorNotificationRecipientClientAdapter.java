package com.commercefoundry.domainlayer.notification.adapter.out.client;

import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.OperatorNotificationRecipientClient;
import com.commercefoundry.domainlayer.notification.adapter.out.client.support.OperatorNotificationRecipientInternalResponseSupport;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationErrorCode;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationException;
import com.commercefoundry.domainlayer.notification.application.port.out.OperatorNotificationRecipientQueryPort;
import com.commercefoundry.domainlayer.notification.domain.model.OperatorNotificationRecipients;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 기능 권한별 활성 운영자 전체를 keyset 으로 끝까지 읽는다 (#224). 페이지는 100명, 1,000명이면 끝 확인을 포함해 최대 11번 부른다.
 * 한 페이지라도 실패하면 앞서 읽은 페이지로 일부만 돌려주지 않는다. 페이지 조회는 auth DB 전체를 묶은 스냅숏이 아니다.
 */
@Component
@RequiredArgsConstructor
public class OperatorNotificationRecipientClientAdapter implements OperatorNotificationRecipientQueryPort {

    private static final int MAX_RECIPIENTS = OperatorNotificationRecipients.MAX_RECIPIENTS;
    static final int MAX_PAGES = MAX_RECIPIENTS / OperatorNotificationRecipientInternalResponseSupport.PAGE_SIZE + 1;

    private final OperatorNotificationRecipientClient client;
    private final OperatorNotificationRecipientInternalResponseSupport support;

    @Override
    public List<Long> findActiveOperatorIds(AdminPermission authority) {
        // Processor 가 이미 검증한다. 여기서 다시 막는 것은 auth internal 계약(허용 목록 밖은 400) 보호다 — 포트 주석.
        if (!SUPPORTED_AUTHORITIES.contains(Objects.requireNonNull(authority, "authority"))) {
            throw new IllegalArgumentException("Unsupported operator notification authority");
        }
        String authorityName = authority.name();
        var all = new ArrayList<Long>();
        long afterId = 0;
        for (int page = 0; page < MAX_PAGES; page++) {
            var ids = support.page(client, authorityName, afterId);
            all.addAll(ids);
            if (all.size() > MAX_RECIPIENTS) {
                break;
            }
            if (ids.size() < OperatorNotificationRecipientInternalResponseSupport.PAGE_SIZE) {
                return List.copyOf(all);
            }
            afterId = ids.getLast();
        }
        // 상한을 넘었다 — 절삭해 일부에게만 알리지 않는다.
        throw new NotificationException(NotificationErrorCode.RECIPIENTS_UNAVAILABLE);
    }
}
