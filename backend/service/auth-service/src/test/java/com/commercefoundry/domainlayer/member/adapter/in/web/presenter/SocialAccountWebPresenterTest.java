package com.commercefoundry.domainlayer.member.adapter.in.web.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SocialAccountDisconnectionResponse;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SocialAccountsResponse;
import com.commercefoundry.domainlayer.member.application.info.SocialAccountDisconnectionInfo;
import com.commercefoundry.domainlayer.member.application.info.SocialAccountsInfo;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SocialAccountWebPresenterTest {

    private final SocialAccountWebPresenter presenter = new SocialAccountWebPresenter();

    @Test
    @DisplayName("해제 응답은 남은 제공자를 목록 조회와 같은 소문자 코드로 내고, 세션을 끊었는지를 그대로 옮긴다")
    void disconnectionKeepsListShapeAndAddsSessionsRevoked() {
        var remaining = new SocialAccountsInfo(true, List.of(SocialProvider.KAKAO, SocialProvider.NAVER));

        assertThat(presenter.toResponse(remaining)).isEqualTo(new SocialAccountsResponse(true, List.of("kakao", "naver")));
        assertThat(presenter.toResponse(new SocialAccountDisconnectionInfo(remaining, false)))
            .isEqualTo(new SocialAccountDisconnectionResponse(true, List.of("kakao", "naver"), false));
        assertThat(presenter.toResponse(new SocialAccountDisconnectionInfo(new SocialAccountsInfo(true, List.of()), true)))
            .isEqualTo(new SocialAccountDisconnectionResponse(true, List.of(), true));
    }
}
