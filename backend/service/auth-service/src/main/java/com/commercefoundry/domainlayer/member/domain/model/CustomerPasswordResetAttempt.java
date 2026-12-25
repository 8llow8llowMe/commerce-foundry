package com.commercefoundry.domainlayer.member.domain.model;

import java.time.Duration;

/**
 * 고객 비밀번호 재설정의 시도 제한 차원과 한도 (#1879). 모두 고정 창이고 회원 조회 전에 센다 — 한도를 넘었다는 사실이 가입 여부와 무관하게.
 * 링크 요청의 세 차원은 모두 남았을 때만 함께 센다 — 한 차원에 걸려 받지 못한 요청이 다른 차원을 쓰지 않는다.
 * 한도의 근거는 {@code service/auth-service/docs/customer-password-reset.md} "횟수 제한" 에 있다.
 */
public enum CustomerPasswordResetAttempt {

    /**
     * 링크 요청 — 클라이언트({@code X-Client-Subject}) 단위. 회원가입 IP 차원과 같은 값이다. 전체 한도보다 훨씬 작아 한 클라이언트가 전체 창을 채우지 못한다.
     */
    REQUEST_CLIENT(30, Duration.ofMinutes(10)),

    /**
     * 링크 요청 — 이메일 단위. 메일 폭탄을 막는다. 창이 링크 유효 시간({@code token-ttl}, 15분 이상)을 넘지 않아, 남이 한도를 채워도
     * 그 이메일의 주인은 이미 받은 메일의 링크를 쓸 수 있다.
     */
    REQUEST_EMAIL(3, Duration.ofMinutes(15)),

    /**
     * 링크 요청 — 전체. 메일 발송량의 상한이다. 모두가 같이 쓰는 창이라 짧게(1분) 두고, 한도를 전용 실행기가 처리할 수 있는 양에 맞춘다 —
     * 채우려면 그 속도로 계속 보내야 하고, 멈추면 1분 안에 풀린다.
     */
    REQUEST_GLOBAL(300, Duration.ofMinutes(1)),

    /** 링크 사용 — 클라이언트 단위. 전체 창은 두지 않는다 — 한 호출자가 모두의 재설정을 막지 못하게. */
    USE_CLIENT(30, Duration.ofMinutes(1));

    private final int maxAttempts;
    private final Duration window;

    CustomerPasswordResetAttempt(int maxAttempts, Duration window) {
        this.maxAttempts = maxAttempts;
        this.window = window;
    }

    public int maxAttempts() {
        return maxAttempts;
    }

    public Duration window() {
        return window;
    }
}
