package com.commercefoundry.domainlayer.member.application.port.out;

import java.time.Instant;

/**
 * 고객 탈퇴 이벤트 (#884). 회원 행 익명화와 같은 트랜잭션에서 outbox 에 남긴다 — 탈퇴가 롤백되면 이벤트도 남지 않는다.
 * 받는 쪽은 자기 서비스의 회원 연결 데이터를 정리한다.
 */
public interface MemberWithdrawnEventPort {

    /** outbox INSERT 는 바로 나가지 않을 수 있다 — 부르는 쪽은 뒤에 flush 하는 쓰기를 둔다. */
    void withdrawn(long memberId, Instant withdrawnAt);
}
