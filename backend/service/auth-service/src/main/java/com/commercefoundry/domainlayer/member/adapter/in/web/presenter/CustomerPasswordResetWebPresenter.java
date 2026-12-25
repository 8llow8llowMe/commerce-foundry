package com.commercefoundry.domainlayer.member.adapter.in.web.presenter;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.CustomerPasswordResetResponse;
import com.commercefoundry.domainlayer.member.application.info.CustomerPasswordResetInfo;
import org.springframework.stereotype.Component;

/** 고객 비밀번호 재설정 응답 (#1894). 회원 정보는 싣지 않는다 — 로그인하지 않은 호출자에게 나간다. */
@Component
public class CustomerPasswordResetWebPresenter {

    public CustomerPasswordResetResponse toResponse(CustomerPasswordResetInfo info) {
        return new CustomerPasswordResetResponse(info.socialAccountsUnlinked());
    }
}
