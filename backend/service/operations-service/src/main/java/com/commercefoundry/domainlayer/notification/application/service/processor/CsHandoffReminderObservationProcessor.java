package com.commercefoundry.domainlayer.notification.application.service.processor;

import com.commercefoundry.domainlayer.notification.application.port.out.CsHandoffReminderLockPort;
import com.commercefoundry.domainlayer.notification.application.port.out.CsHandoffWaitingObservationPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.domain.model.CsHandoffReminderPolicy;
import com.commercefoundry.domainlayer.notification.domain.model.CsHandoffWaitingPage;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 상담 장기 미수락 재알림(#471 PR-2b)의 원격 읽기 경계 — 락 · 받는 사람(auth) · support 관측 커서 순회. DB 트랜잭션을 열지 않는다.
 *
 * <p>첫 페이지는 커서 없이, 다음 페이지는 직전 페이지 마지막 item 을 커서로 {@code hasMore=false} 또는 {@code maxPages} 까지 읽는다.
 * 어느 페이지든 실패(원천 장애 · 계약 위반)는 그대로 던져 주기 전체를 버린다 — 앞서 읽은 페이지로 일부만 알리지 않는다.
 * {@code maxPages} 에서 끊겼는지(마지막 페이지 {@code hasMore=true})는 호출자가 본다.
 */
@Component
@RequiredArgsConstructor
public class CsHandoffReminderObservationProcessor {
    private final CsHandoffWaitingObservationPort observations;
    private final NotificationRecipientPort recipients;
    private final CsHandoffReminderLockPort lock;

    public void runLocked(Runnable action) {
        lock.runLocked(action);
    }

    /** 활성 대표 관리자 중 {@code CS_READ} 보유자 — 이관 알림과 같은 받는 사람이다. 원천 장애 · 0명 · 상한 초과는 예외다. */
    public List<Long> recipients() {
        return recipients.findAllActiveAdminIds(AdminPermission.CS_READ);
    }

    public List<CsHandoffWaitingPage> scan(int minWaitMinutes, int pageSize, int maxPages) {
        if (pageSize < 1 || pageSize > CsHandoffReminderPolicy.PAGE_SIZE_LIMIT || maxPages < 1 || maxPages > CsHandoffReminderPolicy.MAX_PAGES_LIMIT) {
            throw new IllegalArgumentException("Invalid CS handoff observation scan");
        }
        var pages = new ArrayList<CsHandoffWaitingPage>(maxPages);
        CsHandoffWaitingPage.Cursor cursor = null;
        for (int index = 0; index < maxPages; index++) {
            var page = Objects.requireNonNull(observations.observe(minWaitMinutes, pageSize, cursor), "page");
            pages.add(page);
            if (!page.hasMore()) {
                break;
            }
            cursor = page.nextCursor();
        }
        return List.copyOf(pages);
    }
}
