package com.commercefoundry.domainlayer.member.adapter.in.web.presenter;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SocialAccountsResponse;
import com.commercefoundry.domainlayer.member.application.info.SocialAccountsInfo;
import java.util.Locale;
import org.springframework.stereotype.Component;

@Component
public class SocialAccountWebPresenter {
    public SocialAccountsResponse toResponse(SocialAccountsInfo info) {
        return new SocialAccountsResponse(info.passwordEnabled(), info.providers().stream().map(provider -> provider.name().toLowerCase(Locale.ROOT)).toList());
    }
}
