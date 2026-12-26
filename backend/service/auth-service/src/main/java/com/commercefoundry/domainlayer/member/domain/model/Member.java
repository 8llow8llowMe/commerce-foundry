package com.commercefoundry.domainlayer.member.domain.model;

import com.commercefoundry.security.principal.MemberRole;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 회원 — 고객과 관리자 계정이 같은 테이블이고 {@link #role} 로 나뉜다 (#4 결정 4, 관리자 발급은 #6).
 *
 * <p><b>검증은 쓰는 쪽에서만 한다.</b> 가입({@link #signUp}) · 수정({@link #changeProfile})이 넘겨받은 값을 정규화하고 규칙을 검사한다 —
 * 이메일은 앞뒤 공백 제거 + 소문자, 이름은 앞뒤 공백 제거, 전화번호는 하이픈 · 공백을 뺀 숫자만. 규칙을 벗어나면 {@link IllegalArgumentException} 이다
 * (요청 검증 AUTH_1xx 를 지나온 값이라 여기서 걸리면 호출 코드의 오류다). 저장된 행은 {@link #restore} 로 검증 없이 되살린다 —
 * 이관(#19) 데이터가 지금 규칙 밖이어도 조회 · 로그인이 500 이 되지 않게. 캐노니컬 생성자도 null 만 본다.
 *
 * <p>역할은 security-core {@link MemberRole} 을 그대로 쓴다 — 저장한 값이 곧 access 토큰 {@code role} claim 이라 두 enum 이 갈라지지 않게.
 *
 * <p>상태는 메서드가 새 값을 돌려주는 방식으로만 바뀐다. setter 를 두지 않는다.
 *
 * @param passwordHash BCrypt 해시. 원문은 어디에도 두지 않는다 — {@link #toString()} 에도 싣지 않는다
 * @param phone 숫자만({@code 01012345678}). 없으면 null
 * @param version 낙관적 락 버전. 아직 저장하지 않은 회원은 null
 * @param deactivatedAt 운영자 비활성화 시각 (#193). 고객은 null. null 이면 활성 운영자다
 * @param withdrawnAt 고객 탈퇴 시각 (#884). 탈퇴하지 않았으면 null. 운영자 비활성화({@code deactivatedAt})와 달리 되돌리지 않고, 고객에게만 있다
 *                    (DB {@code ck_member_withdrawn_at_customer})
 * @param passwordEnabled 비밀번호를 인증 수단으로 쓰는 계정인가 (#1894, 정의 {@code security-guide.md} §13). false 는 소셜로 가입한 고객뿐이고
 *                        ({@code ck_member_password_disabled_customer}), 그때 {@code passwordHash} 는 아무도 모르는 난수 해시 자리값이다
 */
public record Member(
    long id, String email, String passwordHash, String name, String phone, MemberRole role, Long version, Instant deactivatedAt, Instant withdrawnAt,
    boolean passwordEnabled
) {

    public static final int EMAIL_MAX_LENGTH = 254;

    /**
     * 탈퇴 회원 이메일 묘비값의 도메인 (#884). RFC 2606 의 {@code .invalid} 최상위 도메인이라 실제 메일함이 없다.
     * 신규 고객·운영자 계정은 이 도메인과 하위 도메인을 받지 않는다({@link #isReservedEmail}). 기존 계정 이메일은 복원한다.
     */
    public static final String WITHDRAWN_EMAIL_DOMAIN = "withdrawn.invalid";

    /** 탈퇴 회원의 비밀번호 해시 자리값 (#884). BCrypt 모양이 아니라 어떤 비밀번호와도 맞지 않는다. */
    public static final String WITHDRAWN_PASSWORD_HASH = "!withdrawn";

    /** 탈퇴 회원의 이름 자리값 (#884). 이름 칸은 비울 수 없다. */
    public static final String WITHDRAWN_NAME = "탈퇴한 회원";

    /** 운영자 추가 · 역할 변경으로 줄 수 있는 역할 (#236). 기존 ADMIN 은 이행용이라 {@link #admin} 으로만 만들고, 새로 주거나 되돌리지 않는다. */
    public static final Set<MemberRole> ASSIGNABLE_ROLES = Collections.unmodifiableSet(EnumSet.of(MemberRole.OWNER, MemberRole.MANAGER, MemberRole.STAFF));
    public static final int NAME_MAX_LENGTH = 50;

    /** 국내 휴대폰 번호 — 숫자만 10~11자리. 해외 번호는 영문 스토어 회원가입 이슈에서 넓힌다. */
    private static final Pattern PHONE_DIGITS = Pattern.compile("01[0-9]{8,9}");
    private static final Pattern PHONE_SEPARATORS = Pattern.compile("[\\s-]");

    public Member {
        Objects.requireNonNull(email, "email");
        Objects.requireNonNull(passwordHash, "passwordHash");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(role, "role");
    }

    /**
     * 고객 회원가입. 값을 정규화 · 검증한다. 역할은 언제나 {@link MemberRole#CUSTOMER} 다 — 요청으로 역할을 받지 않는다.
     *
     * @throws IllegalArgumentException 이메일 · 이름 · 전화가 규칙 밖이거나, 이메일이 묘비값 도메인이다({@link #isReservedEmail}).
     *                                  요청 검증(AUTH_1xx)을 지나온 값이라 여기서 걸리면 호출 코드의 오류다
     */
    public static Member signUp(long id, String email, String passwordHash, String name, String phone) {
        return new Member(id, normalizeNewAccountEmail(email), passwordHash, normalizeName(name), normalizePhone(phone),
            MemberRole.CUSTOMER, null, null, null, true);
    }

    /**
     * 소셜로 처음 가입한 고객 (#1894). 값 규칙은 {@link #signUp} 과 같고 전화번호는 없다. 비밀번호를 쓰지 않는 계정이라 로그인 · 재설정 · 비밀번호 재확인이 모두 거절된다.
     *
     * @param passwordHash 아무도 모르는 난수의 BCrypt 해시 — 칸이 필수라 채우는 자리값이다
     */
    public static Member socialSignUp(long id, String email, String passwordHash, String name) {
        return new Member(id, normalizeNewAccountEmail(email), passwordHash, normalizeName(name), null, MemberRole.CUSTOMER, null, null, null, false);
    }

    /**
     * 이행 전 관리자 계정({@link MemberRole#ADMIN}) — 발급 플래그({@code auth.operator-roles.issuance-enabled})를 끈 되돌리기 상태에서만
     * 초기 시드(#6) · 역할 없는 운영자 추가(#193)가 쓴다. 켜져 있으면(기본) 두 경로 모두 {@link #operator}(OWNER)다 (#236). ADMIN 은 OWNER 와 같은 권한으로 인정한다.
     */
    public static Member admin(long id, String email, String passwordHash, String name) {
        return newOperator(id, email, passwordHash, name, MemberRole.ADMIN);
    }

    /**
     * 운영자 계정 (#236). 이메일 · 이름을 가입과 같은 규칙으로 정규화 · 검증한다. 전화번호는 없다(null). 고객 가입({@link #signUp})과 달리 동의 이력을 남기지 않는다 —
     * 운영자는 이용약관 동의 대상이 아니다.
     *
     * @param role 줄 수 있는 역할({@link #ASSIGNABLE_ROLES} — OWNER · MANAGER · STAFF). ADMIN 은 {@link #admin} 으로만 만든다
     * @throws IllegalArgumentException 줄 수 있는 역할이 아니다(ADMIN · CUSTOMER)
     */
    public static Member operator(long id, String email, String passwordHash, String name, MemberRole role) {
        requireAssignableRole(role);
        return newOperator(id, email, passwordHash, name, role);
    }

    private static Member newOperator(long id, String email, String passwordHash, String name, MemberRole role) {
        return new Member(id, normalizeNewAccountEmail(email), passwordHash, normalizeName(name), null, role, null, null, null, true);
    }

    private static String normalizeNewAccountEmail(String email) {
        String normalized = normalizeEmail(email);
        if (isReservedEmail(normalized)) {
            throw new IllegalArgumentException("계정 생성에 쓸 수 없는 이메일 도메인이다");
        }
        return normalized;
    }

    /**
     * 시험 픽스처용이다. main 은 모든 칸을 넘기는 {@link #restore(long, String, String, String, String, MemberRole, Long, Instant, Instant, boolean)} 만 쓴다 —
     * 칸 수를 줄인 오버로드는 소셜 전용 계정을 비밀번호를 쓰는 계정으로 조용히 바꾼다({@code AuthServiceArchitectureTest} 가 막는다).
     */
    public static Member restore(long id, String email, String passwordHash, String name, String phone, MemberRole role, Long version) {
        return restore(id, email, passwordHash, name, phone, role, version, null, null);
    }

    /** 시험 픽스처용이다. {@code deactivatedAt} 이 있으면 비활성 관리자다 (#193). 탈퇴 시각은 없고 비밀번호를 쓰는 계정이다. */
    public static Member restore(
        long id, String email, String passwordHash, String name, String phone, MemberRole role, Long version, Instant deactivatedAt
    ) {
        return restore(id, email, passwordHash, name, phone, role, version, deactivatedAt, null);
    }

    /** 시험 픽스처용이다. {@code withdrawnAt} 이 있으면 탈퇴한 고객이다 (#884). 비밀번호를 쓰는 계정이다. */
    public static Member restore(
        long id, String email, String passwordHash, String name, String phone, MemberRole role, Long version, Instant deactivatedAt, Instant withdrawnAt
    ) {
        return restore(id, email, passwordHash, name, phone, role, version, deactivatedAt, withdrawnAt, true);
    }

    /** 저장된 행을 검증 없이 되살린다 — 영속성 매퍼가 쓴다. 규칙 밖 값(이관 데이터)도 그대로 둔다. {@code passwordEnabled} 가 false 면 소셜 전용 계정이다 (#1894). */
    public static Member restore(
        long id, String email, String passwordHash, String name, String phone, MemberRole role, Long version, Instant deactivatedAt, Instant withdrawnAt,
        boolean passwordEnabled
    ) {
        return new Member(id, email, passwordHash, name, phone, role, version, deactivatedAt, withdrawnAt, passwordEnabled);
    }

    /**
     * 이름 · 전화번호를 바꾼 회원. 넘겨받은 칸만 정규화 · 검증하고, 넘기지 않은 칸은 저장된 값 그대로다. 바뀐 것이 없으면 같은 값({@code equals})이다.
     *
     * @param newName null 이면 그대로
     * @param newPhone null 이면 그대로, 빈 문자열이면 지운다. 공백만 있는 값은 요청 검증이 AUTH_109 로 거절한다
     */
    public Member changeProfile(String newName, String newPhone) {
        String changedName = newName == null ? name : normalizeName(newName);
        String changedPhone = newPhone == null ? phone : normalizePhone(newPhone);
        return new Member(id, email, passwordHash, changedName, changedPhone, role, version, deactivatedAt, withdrawnAt, passwordEnabled);
    }

    /** 비밀번호 해시를 바꾼 회원. 원문은 받지 않는다. */
    public Member changePassword(String newPasswordHash) {
        Objects.requireNonNull(newPasswordHash, "passwordHash");
        return new Member(id, email, newPasswordHash, name, phone, role, version, deactivatedAt, withdrawnAt, passwordEnabled);
    }

    /**
     * 탈퇴한 고객 (#884). 행은 주문이 가리키므로 남기고 이메일 · 비밀번호 · 이름 · 전화번호를 자리값으로 바꾼다. 되돌리는 메서드는 없다.
     *
     * <p>소셜 전용 계정도 {@code passwordEnabled} 를 true 로 맞춘다 — 탈퇴하면 소셜 연결이 지워져, false 로 두면 "연결 없는 소셜 전용 계정" 을 찾는
     * #1894 점검에 영구히 걸린다. 로그인 · 재설정 · 재확인은 모두 탈퇴 여부를 먼저 봐 이 값이 권한을 주지 않는다.
     *
     * @throws IllegalArgumentException 활성 고객이 아니다(운영자 · 이미 탈퇴). 요청의 거절은 부르는 쪽이 먼저 한다
     */
    public Member withdraw(Instant at) {
        Objects.requireNonNull(at, "withdrawnAt");
        if (!isActiveCustomer()) {
            throw new IllegalArgumentException("탈퇴하지 않은 고객만 탈퇴한다");
        }
        return new Member(id, withdrawnEmail(id), WITHDRAWN_PASSWORD_HASH, WITHDRAWN_NAME, null, role, version, null, at, true);
    }

    /**
     * 비활성화한 운영자 계정. 운영자 역할 전체({@link MemberRole#OPERATOR_ROLES})가 대상이다. 고객에게 부르면 호출 코드의 오류다.
     *
     * @throws IllegalArgumentException 운영자가 아니거나 시각이 없다
     */
    public Member deactivate(Instant at) {
        Objects.requireNonNull(at, "deactivatedAt");
        if (!isOperator()) {
            throw new IllegalArgumentException("운영자 계정만 비활성화한다");
        }
        return new Member(id, email, passwordHash, name, phone, role, version, at, withdrawnAt, passwordEnabled);
    }

    /**
     * 다시 켠 운영자 계정 (#236). 비활성화 시각만 지운다 — 비밀번호 · OTP 자격은 끄기 전 그대로라 예전 자격으로 다시 로그인한다(의도).
     *
     * @throws IllegalArgumentException 운영자가 아니다
     */
    public Member reactivate() {
        if (!isOperator()) {
            throw new IllegalArgumentException("운영자 계정만 다시 켠다");
        }
        return new Member(id, email, passwordHash, name, phone, role, version, null, withdrawnAt, passwordEnabled);
    }

    /**
     * 역할을 바꾼 운영자 계정 (#236). 같은 역할이면 같은 값({@code equals})이다. 누가 바꿀 수 있는지는 {@link #canBeManagedBy} · {@link #canAssignRole} 이,
     * 마지막 대표 관리자 강등은 {@link #isLastActiveOwner} 가 따진다.
     *
     * @throws IllegalArgumentException 이 계정이 운영자가 아니거나, 새 역할이 줄 수 있는 역할(OWNER · MANAGER · STAFF)이 아니다 — 이행용 ADMIN 으로 되돌리지 않는다
     */
    public Member changeRole(MemberRole newRole) {
        if (!isOperator()) {
            throw new IllegalArgumentException("운영자 계정만 역할을 바꾼다");
        }
        requireAssignableRole(newRole);
        return new Member(id, email, passwordHash, name, phone, newRole, version, deactivatedAt, withdrawnAt, passwordEnabled);
    }

    /**
     * 고객 역할 계정인가. 관리자 계정은 고객 로그인으로 들어오지 못한다 (#4 결정 4, 관리자 로그인은 #6).
     * 고객 로그인 · 토큰 재발급 · 내 정보처럼 "지금 쓸 수 있는 고객" 판정은 탈퇴까지 보는 {@link #isActiveCustomer} 로 한다.
     */
    public boolean isCustomer() {
        return role == MemberRole.CUSTOMER;
    }

    /** 탈퇴한 고객인가 (#884). 탈퇴는 되돌리지 않는다 — 운영자 비활성화({@link #deactivatedAt})와 뜻이 다르다. */
    public boolean isWithdrawn() {
        return withdrawnAt != null;
    }

    /**
     * 고객 로그인 · 토큰 재발급 · 소셜 로그인 · 간편 로그인 연결을 지금 쓸 수 있는 고객인가 — 고객 역할이고 탈퇴하지 않았다 (#884).
     * 탈퇴 회원은 거절 이유를 따로 밝히지 않는다(로그인은 {@code AUTH_001}, 재발급은 {@code AUTH_011}).
     */
    public boolean isActiveCustomer() {
        return isCustomer() && !isWithdrawn();
    }

    /** 소셜로 처음 가입해 비밀번호를 쓰지 않는 고객인가 (#1894). 소셜 연결이 있는 일반 계정은 아니다 — 연결이 있는지는 {@code social_identity} 가 답한다. */
    public boolean isSocialOnly() {
        return isCustomer() && !passwordEnabled;
    }

    /**
     * 운영자 계정인가 — 기존 ADMIN · OWNER · MANAGER · STAFF ({@link MemberRole#isOperator}, #236). 관리자 로그인(#6)을 쓸 수 있는 역할이고,
     * 고객 계정은 관리자 로그인으로 들어오지 못한다 — {@link #isCustomer} 의 반대편이다. 무엇을 할 수 있는지는 역할별 기능 권한이 정한다.
     */
    public boolean isOperator() {
        return role.isOperator();
    }

    /** 대표 관리자(소유자) 계정인가 — 기존 ADMIN · OWNER ({@link MemberRole#isOwner}). 마지막 관리자 가드 · 시스템 알림 수신자의 기준이다 (#236). */
    public boolean isOwner() {
        return role.isOwner();
    }

    /** 관리자 로그인 · 어드민 API 를 아직 쓸 수 있는 운영자 계정인가. 비활성화(#193)된 운영자는 아니다. */
    public boolean isActiveOperator() {
        return isOperator() && deactivatedAt == null;
    }

    /**
     * {@code target} 이 활성 대표 관리자 중 마지막 한 명인가 — 끄면 운영자 계정을 관리할 사람이 남지 않는다 (#193 · #236).
     * 매니저 · 스태프는 대표 관리자가 아니라 언제나 false 다. 대표 관리자 수는 {@code activeOperators} 중 활성 대표 관리자만 센다.
     *
     * @param activeOperators 같은 트랜잭션에서 잠가 읽은 활성 운영자 전부
     */
    public static boolean isLastActiveOwner(Member target, Collection<Member> activeOperators) {
        return target.isOwner() && activeOperators.stream()
            .noneMatch(other -> other.id() != target.id() && other.isOwner() && other.isActiveOperator());
    }

    /**
     * 이 운영자 계정의 역할 · 상태(비활성화 · 재활성화)를 {@code actor} 가 바꿀 수 있는가. 대표 관리자 계정은 활성 대표 관리자만 바꾼다 —
     * 매니저 · 스태프가 직원 관리 권한을 받게 되더라도 대표 관리자를 내보내거나 강등하지 못하게 (#236). 매니저 · 스태프 계정은 행위자를 따지지 않는다
     * (권한 판정은 메서드 보안이 하고, 줄 수 있는 역할은 {@link #canAssignRole} 이 본다).
     *
     * @param actor 행위자. 활성 운영자가 아니면(없음 · 비활성) 빈 값
     */
    public boolean canBeManagedBy(Optional<Member> actor) {
        return !isOwner() || actor.filter(Member::isActiveOperator).filter(Member::isOwner).isPresent();
    }

    /**
     * {@code actor} 가 {@code newRole} 을 줄 수 있는가 (#236). 행위자는 활성 운영자여야 한다. 대표 관리자 역할(OWNER)은 활성 대표 관리자만 주고,
     * 대표 관리자가 아닌 행위자는 자기보다 높은 역할을 주지 못한다(스태프 &lt; 매니저 &lt; 대표 관리자). 이행용 ADMIN · 고객 역할은 누구도 주지 못한다(false).
     *
     * @param actor 행위자. 활성 운영자가 아니면(없음 · 비활성) 빈 값
     */
    public static boolean canAssignRole(Optional<Member> actor, MemberRole newRole) {
        Objects.requireNonNull(newRole, "newRole");
        if (!isAssignableRole(newRole)) {
            return false;
        }
        return actor.filter(Member::isActiveOperator)
            .filter(granter -> granter.isOwner() || (!newRole.isOwner() && rank(newRole) <= rank(granter.role())))
            .isPresent();
    }

    /** 역할 높낮이 — 대표 관리자(ADMIN · OWNER) 3, 매니저 2, 스태프 1, 고객 0. */
    private static int rank(MemberRole role) {
        return switch (role) {
            case ADMIN, OWNER -> 3;
            case MANAGER -> 2;
            case STAFF -> 1;
            case CUSTOMER -> 0;
        };
    }

    /** 줄 수 있는 역할인가 ({@link #ASSIGNABLE_ROLES}). */
    public static boolean isAssignableRole(MemberRole role) {
        return role != null && ASSIGNABLE_ROLES.contains(role);
    }

    private static void requireAssignableRole(MemberRole role) {
        Objects.requireNonNull(role, "role");
        if (!isAssignableRole(role)) {
            throw new IllegalArgumentException("줄 수 있는 운영자 역할이 아니다: " + role);
        }
    }

    /**
     * 저장 · 조회 키로 쓰는 이메일 — {@link #canonicalEmail} 에 길이 검증을 더한다. 로그인(#4 A3)도 이 함수로 찾는다.
     *
     * @throws IllegalArgumentException 비었거나 {@value #EMAIL_MAX_LENGTH}자를 넘는다
     */
    public static String normalizeEmail(String email) {
        Objects.requireNonNull(email, "email");
        String normalized = canonicalEmail(email);
        if (normalized.isEmpty() || normalized.length() > EMAIL_MAX_LENGTH) {
            throw new IllegalArgumentException("email 길이가 규칙을 벗어났다");
        }
        return normalized;
    }

    /**
     * 같은 계정이면 같은 값이 되는 이메일 형태 — 앞뒤 공백 제거 + 소문자({@link Locale#ROOT}). 검증하지 않는 순수 함수이고 null 은 빈 문자열이다.
     * 멱등이라 이미 정규화한 값은 그대로 나온다. 거절하면 안 되는 쪽(시도 계수기 #66 — 카운터 키가 DB 조회 키와 같아야 한다)이 쓰고,
     * 저장 · 조회 키는 검증까지 하는 {@link #normalizeEmail} 로 만든다.
     */
    public static String canonicalEmail(String email) {
        return email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
    }

    /**
     * 탈퇴 회원 이메일 묘비값 (#884) — {@code withdrawn-<회원 아이디>@}{@value #WITHDRAWN_EMAIL_DOMAIN}. 탈퇴 익명화가 이메일 칸을 이 값으로 바꾼다.
     * 회원 아이디별로 생성값이 서로 다르며, 소문자라 {@code ck_member_email_normalized} 를 지나고, 254자를 넘지 않는다.
     * 신규 계정은 이 도메인을 받지 않는다({@link #isReservedEmail}). 실제 익명화를 적용하기 전에는 기존 데이터의 주소 충돌을 확인한다.
     */
    public static String withdrawnEmail(long memberId) {
        return "withdrawn-" + memberId + "@" + WITHDRAWN_EMAIL_DOMAIN;
    }

    /**
     * 가입에 쓸 수 없는 예약 이메일인가 (#884) — 도메인이 묘비값 도메인({@value #WITHDRAWN_EMAIL_DOMAIN})이거나 그 하위 도메인이다.
     * 저장 · 조회 키와 같은 형태({@link #canonicalEmail})로 비교하고 도메인 끝의 점(FQDN 표기)은 무시한다 — 대소문자 · 공백 · 끝 점만 다른 변형도 예약이다.
     * {@code @} 가 없으면 예약이 아니다(형식 검증은 부르는 쪽 몫이다).
     */
    public static boolean isReservedEmail(String email) {
        String canonical = canonicalEmail(email);
        int at = canonical.lastIndexOf('@');
        if (at < 0) {
            return false;
        }
        int domainEnd = canonical.length();
        while (domainEnd > at + 1 && canonical.charAt(domainEnd - 1) == '.') {
            domainEnd--;
        }
        String domain = canonical.substring(at + 1, domainEnd);
        return domain.equals(WITHDRAWN_EMAIL_DOMAIN) || domain.endsWith("." + WITHDRAWN_EMAIL_DOMAIN);
    }

    private static String normalizeName(String name) {
        Objects.requireNonNull(name, "name");
        String normalized = name.strip();
        if (normalized.isEmpty() || normalized.length() > NAME_MAX_LENGTH) {
            throw new IllegalArgumentException("name 길이가 규칙을 벗어났다");
        }
        return normalized;
    }

    /** 하이픈 · 공백을 뺀 숫자만. null · 빈 값은 "번호 없음"(null)이다. */
    private static String normalizePhone(String phone) {
        if (phone == null) {
            return null;
        }
        String digits = PHONE_SEPARATORS.matcher(phone).replaceAll("");
        if (digits.isEmpty()) {
            return null;
        }
        if (!PHONE_DIGITS.matcher(digits).matches()) {
            throw new IllegalArgumentException("phone 형식이 규칙을 벗어났다");
        }
        return digits;
    }

    /** 비밀번호 해시 · 개인정보(이메일 · 이름 · 전화)를 싣지 않는다 — 로그 · 예외 메시지로 새지 않게 ({@code coding-conventions.md} §8). */
    @Override
    public String toString() {
        return "Member[id=" + id + ", role=" + role + ", version=" + version + ", deactivatedAt=" + deactivatedAt + ", withdrawnAt=" + withdrawnAt
            + ", passwordEnabled=" + passwordEnabled + "]";
    }
}
