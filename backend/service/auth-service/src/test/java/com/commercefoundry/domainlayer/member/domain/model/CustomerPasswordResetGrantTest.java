package com.commercefoundry.domainlayer.member.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.security.principal.MemberRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class CustomerPasswordResetGrantTest {

    private static final String HASH = "$2a$10$grant-fixture-hash";

    private final CustomerPasswordResetGrant grant = CustomerPasswordResetGrant.of(member(7L, HASH, "홍길동", 3L));

    @Test
    @DisplayName("이름 · 버전이 바뀌어도 같은 비밀번호면 맞고, 비밀번호나 회원이 다르면 맞지 않는다")
    void bindsToPasswordOnly() {
        assertThat(grant.matches(member(7L, HASH, "다른 이름", 9L))).isTrue();
        assertThat(grant.matches(member(7L, HASH + "2", "홍길동", 3L))).isFalse();
        assertThat(grant.matches(member(8L, HASH, "홍길동", 3L))).isFalse();
    }

    @Test
    @DisplayName("비밀번호 해시 원문을 담지 않는다 — SHA-256 base64url 43자다")
    void keepsNoHash() {
        assertThat(grant.passwordFingerprint()).matches("[A-Za-z0-9_-]{43}");
        assertThat(grant.toString()).doesNotContain(HASH);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"3", "not-a-fingerprint"})
    @DisplayName("지문 모양이 아니면 만들지 않는다")
    void rejectsMalformedFingerprint(String fingerprint) {
        assertThatThrownBy(() -> new CustomerPasswordResetGrant(7L, fingerprint)).isInstanceOfAny(IllegalArgumentException.class, NullPointerException.class);
    }

    private static Member member(long id, String hash, String name, long version) {
        return Member.restore(id, "customer@example.com", hash, name, null, MemberRole.CUSTOMER, version);
    }
}
