package com.commercefoundry.domainlayer.member.adapter.out.persistence.entity;

import com.commercefoundry.persistence.entity.BaseEntity;
import com.commercefoundry.security.principal.MemberRole;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;

/**
 * 고객과 관리자 계정이 한 테이블이다 (#4 결정 4). 역할 enum 은 security-core {@link MemberRole} 을 그대로 쓴다 — 저장한 값이 곧 access 토큰의
 * {@code role} claim 이라 이름이 두 곳에서 갈라지지 않게. 역할을 더하면 {@code role} check 제약도 바꾼다 ({@code coding-conventions.md} §9-8).
 *
 * <p>이메일은 정규화(앞뒤 공백 제거 + 소문자)한 값만 들어온다 — 유니크 키가 대소문자만 다른 중복을 막으려면 저장 전에 맞춰야 한다.
 * 애플리케이션을 거치지 않은 쓰기(이관 #19 · 수동 SQL)도 막도록 {@code ck_member_email_normalized} 가 소문자를 강제한다.
 *
 * <p>탈퇴 시각(#884)은 고객 행에만 있다 — 탈퇴는 고객 기능이고 운영자 계정은 비활성화({@code deactivated_at})로 끈다. {@code ck_member_withdrawn_at_customer} 가 강제한다.
 * 회원 목록 · 동의 조회는 기본 키로 좁힌 뒤 이 칸을 걸러 인덱스를 따로 두지 않는다.
 *
 * <p>{@code password_enabled}(#1894)는 DDL 기본값 {@code true} 를 둔다({@code @ColumnDefault}) — dev 는 {@code ddl-auto: update} 라 행이 있는 테이블에
 * {@code add column ... not null} 을 보내는데 기본값이 없으면 PostgreSQL 이 그 문장을 거절한다. Hibernate 는 경고만 남기고 기동하므로({@code hibernate.hbm2ddl.halt_on_error}
 * 기본값 false) 칸 없이 떠서 회원 조회가 모두 실패한다. 이 칸을 모르는 옛 버전의 INSERT 도 이 기본값으로 들어간다.
 * {@code ck_member_password_disabled_customer} 는 백필 · 수동 SQL 이 운영자의 비밀번호를 끄지 못하게 막는다.
 */
@Entity
@Table(
    name = "member",
    comment = "회원 (고객 · 관리자)",
    indexes = @Index(name = "idx_member_role_deactivated_at_id", columnList = "role, deactivated_at, id"),
    uniqueConstraints = @UniqueConstraint(name = MemberEntity.UK_EMAIL, columnNames = "email"),
    check = {
        @CheckConstraint(name = "ck_member_email_normalized", constraint = "email = lower(email)"),
        @CheckConstraint(name = MemberEntity.CK_WITHDRAWN_AT_CUSTOMER, constraint = "withdrawn_at is null or role = 'CUSTOMER'"),
        @CheckConstraint(name = MemberEntity.CK_PASSWORD_DISABLED_CUSTOMER, constraint = "password_enabled or role = 'CUSTOMER'")
    }
)
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class MemberEntity extends BaseEntity {

    /** 동시 가입이 사전 조회를 함께 지나면 이 키가 막는다 — 어댑터가 위반을 이메일 중복(AUTH_002)으로 바꾼다. */
    public static final String UK_EMAIL = "uk_member_email";

    /** 탈퇴 시각은 고객 행에만 (#884). */
    public static final String CK_WITHDRAWN_AT_CUSTOMER = "ck_member_withdrawn_at_customer";

    /** 비밀번호를 쓰지 않는 계정은 고객 행에만 (#1894). */
    public static final String CK_PASSWORD_DISABLED_CUSTOMER = "ck_member_password_disabled_customer";

    @Id
    @Column(name = "id", comment = "회원 아이디 (Snowflake)")
    private Long id;

    @Column(name = "email", nullable = false, length = 254, comment = "로그인 이메일 — 앞뒤 공백 제거 + 소문자로 정규화한 값")
    private String email;

    @Column(name = "password_hash", nullable = false, length = 100, comment = "비밀번호 BCrypt 해시. 원문은 저장하지 않는다")
    private String passwordHash;

    /** 빌더에서 빠뜨려도 소셜 전용으로 저장되지 않게 DDL 과 같은 기본값을 둔다. */
    @Builder.Default
    @ColumnDefault("true")
    @Column(name = "password_enabled", nullable = false, comment = "비밀번호를 인증 수단으로 쓰는 계정인지 (#1894). false 는 소셜로 가입한 고객이고 password_hash 는 난수 자리값이다")
    private boolean passwordEnabled = true;

    @Column(name = "name", nullable = false, length = 50, comment = "이름")
    private String name;

    @Column(name = "phone", length = 20, comment = "휴대폰 번호 — 숫자만 (01012345678). 없으면 null")
    private String phone;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 20, comment = "역할 (CUSTOMER / ADMIN / OWNER / MANAGER / STAFF) — access 토큰 role claim 값")
    private MemberRole role;

    @Column(name = "deactivated_at", comment = "관리자 비활성화 시각 (#193). 고객 · 활성 관리자는 null")
    private Instant deactivatedAt;

    @Column(name = "withdrawn_at", comment = "고객 탈퇴 시각 (#884). 되돌리지 않는다. 탈퇴하지 않은 고객 · 관리자는 null")
    private Instant withdrawnAt;

    @Version
    @Column(name = "version", nullable = false, comment = "낙관적 락 버전")
    private Long version;
}
