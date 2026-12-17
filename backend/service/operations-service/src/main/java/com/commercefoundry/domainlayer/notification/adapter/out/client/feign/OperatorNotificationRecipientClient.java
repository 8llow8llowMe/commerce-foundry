package com.commercefoundry.domainlayer.notification.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** auth 의 기능 권한별 활성 운영자 수신자 (#224). 응답은 회원 아이디(문자열)뿐이다. 타임아웃은 openfeign 기본 설정(연결 2초 · 읽기 3초)이다. */
@FeignClient(name = "${feign-client.target-services.auth-service:auth-service}", contextId = "operatorNotificationRecipientClient",
    configuration = InternalFeignClientConfiguration.class)
public interface OperatorNotificationRecipientClient {

    @GetMapping("/internal/v1/operator-notification-recipients")
    Response<RecipientPage> page(@RequestParam("authority") String authority, @RequestParam("afterId") long afterId, @RequestParam("size") int size);

    record RecipientPage(List<String> memberIds) {
    }
}
