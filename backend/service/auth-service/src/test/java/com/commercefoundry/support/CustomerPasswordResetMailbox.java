package com.commercefoundry.support;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetMailPort;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** 컨텍스트 흐름 테스트용 고객 재설정 메일함 (#1879). 외부로 보내지 않고 받는 사람과 링크만 쌓는다. 소셜 전용 계정의 안내 메일(#1894)은 따로 쌓는다. */
public class CustomerPasswordResetMailbox implements CustomerPasswordResetMailPort {

    public record Mail(String recipient, String link) {

        public String token() {
            return link.substring(link.indexOf("#token=") + "#token=".length());
        }
    }

    public record Notice(String recipient, List<SocialProvider> providers) {
    }

    private final List<Mail> mails = new CopyOnWriteArrayList<>();
    private final List<Notice> notices = new CopyOnWriteArrayList<>();
    private final AtomicInteger attempts = new AtomicInteger();

    public volatile boolean unavailable;

    @Override
    public void send(String recipient, String resetLink, Duration validFor) {
        attempt();
        mails.add(new Mail(recipient, resetLink));
    }

    @Override
    public void sendSocialLoginNotice(String recipient, List<SocialProvider> providers) {
        attempt();
        notices.add(new Notice(recipient, providers));
    }

    private void attempt() {
        attempts.incrementAndGet();
        if (unavailable) {
            throw new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE);
        }
    }

    public List<Mail> mails() {
        return List.copyOf(mails);
    }

    public List<Notice> notices() {
        return List.copyOf(notices);
    }

    public Mail latest() {
        return mails.getLast();
    }

    public int attempts() {
        return attempts.get();
    }

    public void clear() {
        mails.clear();
        notices.clear();
        attempts.set(0);
        unavailable = false;
    }
}
