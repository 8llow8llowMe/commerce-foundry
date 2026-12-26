package com.commercefoundry.domainlayer.member.adapter.in.web.presenter;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SocialAccountDisconnectionResponse;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SocialAccountsResponse;
import com.commercefoundry.domainlayer.member.application.info.SocialAccountDisconnectionInfo;
import com.commercefoundry.domainlayer.member.application.info.SocialAccountsInfo;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

@Component
public class SocialAccountWebPresenter {
    public SocialAccountsResponse toResponse(SocialAccountsInfo info) {
        return new SocialAccountsResponse(info.passwordEnabled(), providerCodes(info));
    }

    public SocialAccountDisconnectionResponse toResponse(SocialAccountDisconnectionInfo info) {
        return new SocialAccountDisconnectionResponse(info.accounts().passwordEnabled(), providerCodes(info.accounts()), info.sessionsRevoked());
    }

    private static List<String> providerCodes(SocialAccountsInfo info) {
        return info.providers().stream().map(provider -> provider.name().toLowerCase(Locale.ROOT)).toList();
    }
}
