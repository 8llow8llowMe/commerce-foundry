package com.commercefoundry.domainlayer.member.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.global.config.AuthServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=auth",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"})
@Import({AuthServiceFeaturesConfig.class, QuerydslConfigurer.class, SocialIdentityRepositoryAdapter.class})
class SocialIdentityPersistenceTest {
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = MemberRepositoryPostgres.instance();

    private static final String RACE_SUBJECT_PREFIX = "social-identity-persistence-race-";

    @Autowired SocialIdentityRepositoryPort identities;
    @Autowired PlatformTransactionManager transactions;
    @Autowired JdbcTemplate jdbc;

    @BeforeAll
    @AfterAll
    static void verifyNoCommittedRaceFixtures(@Autowired JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("select count(*) from auth.social_identity where subject like ?", Long.class, RACE_SUBJECT_PREFIX + "%"))
            .as("공유 PostgreSQL에 남은 소셜 식별자 경합 픽스처")
            .isZero();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentPostgresTransactionsArbitrateBothUniqueKeys() throws Exception {
        for (boolean sameMember : new boolean[]{false, true}) {
            assertUniqueKeyRace(sameMember);
        }
    }

    private void assertUniqueKeyRace(boolean sameMember) throws Exception {
        long id = UUID.randomUUID().getMostSignificantBits() >>> 2;
        String subject = RACE_SUBJECT_PREFIX + UUID.randomUUID();
        String secondSubject = sameMember ? subject + "-other" : subject;
        var start = new CountDownLatch(1);

        try {
            try (var pool = Executors.newFixedThreadPool(2)) {
                var one = pool.submit(() -> appendAfter(start, id, id, subject));
                var two = pool.submit(() -> appendAfter(start, id + 1, sameMember ? id : id + 1, secondSubject));
                start.countDown();
                assertThat(List.of(one.get(10, TimeUnit.SECONDS), two.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
            }
            if (sameMember) {
                assertThat(identities.findProviders(id)).containsExactly(SocialProvider.KAKAO);
                assertThat(Stream.of(subject, secondSubject)
                    .filter(value -> identities.findMemberId(SocialProvider.KAKAO, value).isPresent()).count()).isEqualTo(1);
            } else {
                assertThat(identities.findMemberId(SocialProvider.KAKAO, subject).orElseThrow()).isIn(id, id + 1);
                assertThat(identities.findProviders(id).size() + identities.findProviders(id + 1).size()).isEqualTo(1);
            }
        } finally {
            // 두 작업이 종료된 뒤, 각 후보의 ID와 subject에 일치하는 커밋 행만 정리한다.
            new TransactionTemplate(transactions).executeWithoutResult(status -> jdbc.update("""
                delete from auth.social_identity
                where provider = ? and ((id = ? and subject = ?) or (id = ? and subject = ?))
                """, SocialProvider.KAKAO.name(), id, subject, id + 1, secondSubject));
        }
    }

    private boolean appendAfter(CountDownLatch start, long id, long memberId, String subject) throws Exception {
        start.await();
        try {
            new TransactionTemplate(transactions)
                .executeWithoutResult(status -> identities.append(id, memberId, SocialProvider.KAKAO, subject));
            return true;
        } catch (MemberException conflict) {
            assertThat(conflict.getErrorCode()).isEqualTo(MemberErrorCode.SOCIAL_IDENTITY_CONFLICT);
            return false;
        }
    }

    @Test
    void memberProviderUniqueConstraintAndProviderProjection() {
        identities.append(11, 111, SocialProvider.KAKAO, "first");
        identities.append(12, 111, SocialProvider.NAVER, "second");
        assertThat(identities.findProviders(111)).containsExactly(SocialProvider.KAKAO, SocialProvider.NAVER);
        assertThat(identities.findSubject(111, SocialProvider.KAKAO)).contains("first");
        assertThat(identities.findSubject(222, SocialProvider.KAKAO)).isEmpty();
        assertThatThrownBy(() -> identities.append(13, 111, SocialProvider.KAKAO, "third")).isInstanceOf(MemberException.class)
            .extracting("errorCode").isEqualTo(MemberErrorCode.SOCIAL_IDENTITY_CONFLICT);
    }

    /** 비밀번호 재설정(#1894)이 쓰는 삭제. 지운 자리에 같은 소셜 계정을 다시 연결할 수 있어야 한다. */
    @Test
    void deleteAllByMemberIdRemovesOnlyThatMemberAndFreesSubjects() {
        identities.append(21, 121, SocialProvider.KAKAO, "unlink-kakao");
        identities.append(22, 121, SocialProvider.NAVER, "unlink-naver");
        identities.append(23, 122, SocialProvider.KAKAO, "unlink-other");

        assertThat(identities.deleteAllByMemberId(121)).isEqualTo(2);
        assertThat(identities.deleteAllByMemberId(121)).isZero();

        assertThat(identities.findProviders(121)).isEmpty();
        assertThat(identities.findMemberId(SocialProvider.KAKAO, "unlink-other")).contains(122L);
        identities.append(24, 121, SocialProvider.KAKAO, "unlink-kakao");
        assertThat(identities.findMemberId(SocialProvider.KAKAO, "unlink-kakao")).contains(121L);
    }

    @Test
    void providerAndSubjectUniqueConstraintMapsToDomainConflict() {
        identities.append(1, 101, SocialProvider.KAKAO, "subject");
        assertThat(identities.findMemberId(SocialProvider.KAKAO, "subject")).contains(101L);
        identities.append(2, 102, SocialProvider.NAVER, "subject");
        assertThatThrownBy(() -> identities.append(3, 103, SocialProvider.KAKAO, "subject")).isInstanceOf(MemberException.class)
            .extracting("errorCode").isEqualTo(MemberErrorCode.SOCIAL_IDENTITY_CONFLICT);
    }
}
