package com.commercefoundry.domainlayer.notification.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 알림 입력의 링크 검증 — 같은 출처 화면 경로만 받고 다른 사이트로 나가는 형태는 거절한다. */
class NotificationRequestTest {

    private static NotificationRequest request(String linkPath) {
        return new NotificationRequest(NotificationKind.ANOMALY, NotificationSeverity.WARNING, "출고 지연 주문 3건", linkPath, 7L, "ASSISTANT_FINDING", 11L);
    }

    @Test
    void screenPathsAndNoLinkAreAccepted() {
        for (String linkPath : List.of("/admin/payments", "/admin/jobs/4611686018427387904", "/orders?fulfillment=OVERDUE", "/")) {
            assertThat(request(linkPath).linkPath()).isEqualTo(linkPath);
        }
        assertThat(request(null).linkPath()).isNull();
    }

    @Test
    void linksThatLeaveTheSiteAreRejected() {
        // 프로토콜 상대 URL(//host) 과 브라우저가 //host 로 읽는 /\host 는 / 로 시작해도 다른 사이트다.
        for (String linkPath : List.of("//evil.example", "//evil.example/admin", "/\\evil.example", "/\\/evil.example", "https://evil.example/admin",
            "admin/payments", "", " ", "/admin payments", "/admin\n/payments", "/" + "a".repeat(NotificationRequest.LINK_MAX_LENGTH))) {
            assertThatThrownBy(() -> request(linkPath)).as(linkPath).isInstanceOf(IllegalArgumentException.class).hasMessage("linkPath");
        }
    }
}
