
    create schema auth;

    create table auth.admin_audit_log (
        id bigint not null,
        action varchar(40) not null,
        actor_member_id bigint,
        created_at timestamp(6) with time zone not null,
        result varchar(10) not null,
        target varchar(200),
        primary key (id),
        constraint ck_admin_audit_log_result check (result in ('SUCCESS', 'FAILURE'))
    );

    comment on table auth.admin_audit_log is
        '관리자 감사 로그 (추가만 한다 — admin.audit 로거 한 줄과 같은 네 칸)';

    comment on column auth.admin_audit_log.id is
        '감사 로그 아이디 (Snowflake — 시각순)';

    comment on column auth.admin_audit_log.action is
        '행위 (ADMIN_LOGIN / MEMBER_SEARCH …) — 로그 검색 키와 같은 이름';

    comment on column auth.admin_audit_log.actor_member_id is
        '행위한 관리자 회원 아이디 (FK: member.id). 로그인 실패처럼 모르면 null';

    comment on column auth.admin_audit_log.created_at is
        '행위 시각 (동기 기록이라 기록 시각과 같다)';

    comment on column auth.admin_audit_log.result is
        '결과 (SUCCESS / FAILURE) — 실패 이유는 나누지 않는다';

    comment on column auth.admin_audit_log.target is
        '대상 (member:<id> · members?role=..&page=..&size=..). 없으면 null. 개인정보 없음';

    create table auth.admin_otp_credential (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        confirmed_at timestamp(6) with time zone not null,
        key_id varchar(16) not null,
        last_used_time_step bigint not null,
        member_id bigint not null,
        secret_ciphertext varchar(128) not null,
        version bigint not null,
        primary key (id),
        constraint uk_admin_otp_credential_member_id unique (member_id)
    );

    comment on table auth.admin_otp_credential is
        '관리자 OTP 자격 (확정된 등록만, 회원당 하나)';

    comment on column auth.admin_otp_credential.id is
        'OTP 자격 아이디 (Snowflake)';

    comment on column auth.admin_otp_credential.created_at is
        '생성 시각';

    comment on column auth.admin_otp_credential.updated_at is
        '수정 시각';

    comment on column auth.admin_otp_credential.confirmed_at is
        '등록 확인 시각';

    comment on column auth.admin_otp_credential.key_id is
        '암호화 키 식별자 — base64url(SHA-256(키) 앞 8바이트). 회전 판단용';

    comment on column auth.admin_otp_credential.last_used_time_step is
        '마지막으로 받은 TOTP step (Unix 초 / 30). 이 값 이하의 코드는 다시 받지 않는다';

    comment on column auth.admin_otp_credential.member_id is
        '관리자 회원 아이디 (FK: member.id)';

    comment on column auth.admin_otp_credential.secret_ciphertext is
        'TOTP 비밀 AES-256-GCM 암호문 — base64(IV ‖ 암호문 ‖ 태그), AAD 는 용도 · 회원 아이디 · 자격 아이디';

    comment on column auth.admin_otp_credential.version is
        '낙관적 락 버전';

    create table auth.admin_otp_recovery_code (
        id bigint not null,
        code_hash varchar(100) not null,
        created_at timestamp(6) with time zone not null,
        member_id bigint not null,
        used_at timestamp(6) with time zone,
        primary key (id)
    );

    comment on table auth.admin_otp_recovery_code is
        '관리자 OTP 복구 코드 (1회용, BCrypt 해시)';

    comment on column auth.admin_otp_recovery_code.id is
        '복구 코드 아이디 (Snowflake)';

    comment on column auth.admin_otp_recovery_code.code_hash is
        '정규화한 복구 코드(대문자 10자)의 BCrypt 해시. 원문은 저장하지 않는다';

    comment on column auth.admin_otp_recovery_code.created_at is
        '발급 시각';

    comment on column auth.admin_otp_recovery_code.member_id is
        '관리자 회원 아이디 (FK: member.id)';

    comment on column auth.admin_otp_recovery_code.used_at is
        '사용 시각. 쓰지 않았으면 null';

    create table auth.member (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        deactivated_at timestamp(6) with time zone,
        email varchar(254) not null,
        name varchar(50) not null,
        password_enabled boolean default true not null,
        password_hash varchar(100) not null,
        phone varchar(20),
        role varchar(20) not null check ((role in ('CUSTOMER','ADMIN','OWNER','MANAGER','STAFF'))),
        version bigint not null,
        withdrawn_at timestamp(6) with time zone,
        primary key (id),
        constraint uk_member_email unique (email),
        constraint ck_member_email_normalized check (email = lower(email)),
        constraint ck_member_withdrawn_at_customer check (withdrawn_at is null or role = 'CUSTOMER'),
        constraint ck_member_password_disabled_customer check (password_enabled or role = 'CUSTOMER')
    );

    comment on table auth.member is
        '회원 (고객 · 관리자)';

    comment on column auth.member.id is
        '회원 아이디 (Snowflake)';

    comment on column auth.member.created_at is
        '생성 시각';

    comment on column auth.member.updated_at is
        '수정 시각';

    comment on column auth.member.deactivated_at is
        '관리자 비활성화 시각 (#193). 고객 · 활성 관리자는 null';

    comment on column auth.member.email is
        '로그인 이메일 — 앞뒤 공백 제거 + 소문자로 정규화한 값';

    comment on column auth.member.name is
        '이름';

    comment on column auth.member.password_enabled is
        '비밀번호를 인증 수단으로 쓰는 계정인지 (#1894). false 는 소셜로 가입한 고객이고 password_hash 는 난수 자리값이다';

    comment on column auth.member.password_hash is
        '비밀번호 BCrypt 해시. 원문은 저장하지 않는다';

    comment on column auth.member.phone is
        '휴대폰 번호 — 숫자만 (01012345678). 없으면 null';

    comment on column auth.member.role is
        '역할 (CUSTOMER / ADMIN / OWNER / MANAGER / STAFF) — access 토큰 role claim 값';

    comment on column auth.member.version is
        '낙관적 락 버전';

    comment on column auth.member.withdrawn_at is
        '고객 탈퇴 시각 (#884). 되돌리지 않는다. 탈퇴하지 않은 고객 · 관리자는 null';

    create table auth.member_agreement (
        id bigint not null,
        agreed boolean not null,
        agreement_type varchar(30) not null check ((agreement_type in ('TERMS_OF_SERVICE','PRIVACY_POLICY','MARKETING','MARKETING_NIGHT'))),
        created_at timestamp(6) with time zone not null,
        member_id bigint not null,
        reconfirmed boolean,
        terms_version varchar(20) not null,
        primary key (id)
    );

    comment on table auth.member_agreement is
        '회원 동의 이력 (추가만 한다 — 현재 상태는 회원 · 유형별 최근 행)';

    comment on column auth.member_agreement.id is
        '동의 이력 아이디 (Snowflake)';

    comment on column auth.member_agreement.agreed is
        '동의 여부 — false 는 거절 · 철회';

    comment on column auth.member_agreement.agreement_type is
        '동의 유형 (TERMS_OF_SERVICE / PRIVACY_POLICY / MARKETING / MARKETING_NIGHT)';

    comment on column auth.member_agreement.created_at is
        '동의 · 철회 · 재확인 응답 시각';

    comment on column auth.member_agreement.member_id is
        '회원 아이디 (FK: member.id)';

    comment on column auth.member_agreement.reconfirmed is
        '수신 동의 재확인 응답이면 true';

    comment on column auth.member_agreement.terms_version is
        '동의 당시 시행 중이던 약관 버전 (auth.agreement.versions.*)';

    create table auth.outbox (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        aggregate_id varchar(100) not null,
        aggregate_type varchar(50) not null,
        available_at timestamp(6) with time zone not null,
        event_type varchar(100) not null,
        last_error_code varchar(100),
        payload text not null,
        publish_attempts integer not null,
        published_at timestamp(6) with time zone,
        schema_version integer not null,
        version bigint not null,
        primary key (id)
    );

    comment on table auth.outbox is
        '이벤트 발행 대기열 (transactional outbox)';

    comment on column auth.outbox.id is
        'outbox 행 아이디 (Snowflake — 시간순, 같은 키의 발행 순서)';

    comment on column auth.outbox.created_at is
        '생성 시각';

    comment on column auth.outbox.updated_at is
        '수정 시각';

    comment on column auth.outbox.aggregate_id is
        '집합 아이디 — Kafka 키(같은 키는 같은 파티션 · 순서)';

    comment on column auth.outbox.aggregate_type is
        '집합 종류 (예: member)';

    comment on column auth.outbox.available_at is
        '이 시각부터 보낸다 — 예약 · 재시도 백오프 같은 지연 발행';

    comment on column auth.outbox.event_type is
        '이벤트 종류 — 토픽 끝 토막 (예: marketing-consent-changed)';

    comment on column auth.outbox.last_error_code is
        '마지막 발행 실패 코드 (예외 타입 · Kafka 오류 코드만, 메시지 원문 없음)';

    comment on column auth.outbox.payload is
        '이벤트 봉투 JSON (연락처 · 개인정보 없음)';

    comment on column auth.outbox.publish_attempts is
        '실패한 발행 시도 수';

    comment on column auth.outbox.published_at is
        'Kafka 에 보낸 시각. 아직이면 null';

    comment on column auth.outbox.schema_version is
        '페이로드 계약 버전 (1부터)';

    comment on column auth.outbox.version is
        '낙관적 락 버전 — 발행 표시 · 실패 기록이 올린다';

    create table auth.shedlock (
        name varchar(64) not null,
        lock_until timestamp(6) with time zone not null,
        locked_at timestamp(6) with time zone not null,
        locked_by varchar(255) not null,
        primary key (name)
    );

    comment on table auth.shedlock is
        '단일 실행 락 (ShedLock — outbox 릴레이 · 정리)';

    comment on column auth.shedlock.name is
        '락 이름';

    comment on column auth.shedlock.lock_until is
        '이 시각까지 락을 쥔다';

    comment on column auth.shedlock.locked_at is
        '락을 잡은 시각';

    comment on column auth.shedlock.locked_by is
        '락을 잡은 인스턴스 (호스트 이름)';

    create table auth.shipping_address (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        address_line1 varchar(200) not null,
        address_line2 varchar(200),
        city varchar(100),
        country_code varchar(2) not null,
        default_member_id bigint,
        label varchar(30),
        member_id bigint not null,
        postal_code varchar(20),
        recipient_name varchar(50) not null,
        recipient_phone varchar(20) not null,
        state_province varchar(100),
        version bigint not null,
        primary key (id),
        constraint uk_shipping_address_default_member_id unique (default_member_id),
        constraint ck_shipping_address_country_code check (char_length(country_code) = 2 and country_code = upper(country_code)),
        constraint ck_shipping_address_default_member_id check (default_member_id is null or default_member_id = member_id)
    );

    comment on table auth.shipping_address is
        '회원 배송지 주소록';

    comment on column auth.shipping_address.id is
        '배송지 아이디 (Snowflake)';

    comment on column auth.shipping_address.created_at is
        '생성 시각';

    comment on column auth.shipping_address.updated_at is
        '수정 시각';

    comment on column auth.shipping_address.address_line1 is
        '주소 (국내 도로명 · 지번 주소, 해외 street address)';

    comment on column auth.shipping_address.address_line2 is
        '상세 주소 (동 · 호수 등). 없으면 null';

    comment on column auth.shipping_address.city is
        '도시 — 해외 주소는 필수, 국내는 없으면 null';

    comment on column auth.shipping_address.country_code is
        '국가 코드 (ISO 3166-1 alpha-2 대문자)';

    comment on column auth.shipping_address.default_member_id is
        '기본 배송지면 member_id 와 같은 값, 아니면 null — 회원당 기본 하나를 유니크 키로 강제한다 (FK: member.id — member_id 와 같은 값의 복제 칸)';

    comment on column auth.shipping_address.label is
        '배송지 별칭 (집 · 회사). 없으면 null';

    comment on column auth.shipping_address.member_id is
        '회원 아이디 (FK: member.id)';

    comment on column auth.shipping_address.postal_code is
        '우편번호 — KR 은 숫자 5자리 필수, 해외는 없으면 null';

    comment on column auth.shipping_address.recipient_name is
        '받는 사람 이름';

    comment on column auth.shipping_address.recipient_phone is
        '받는 사람 연락처 — 하이픈 · 공백을 뺀 값 (국내 숫자 · 해외 E.164)';

    comment on column auth.shipping_address.state_province is
        '주 · 도 (state / province). 없으면 null';

    comment on column auth.shipping_address.version is
        '낙관적 락 버전';

    create table auth.social_identity (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        member_id bigint not null,
        provider varchar(20) not null check ((provider in ('KAKAO','NAVER'))),
        subject varchar(255) not null,
        primary key (id),
        constraint uk_social_identity_provider_subject unique (provider, subject),
        constraint uk_social_identity_member_id_provider unique (member_id, provider)
    );

    comment on table auth.social_identity is
        '소셜 로그인 식별자 — 이메일 자동 연결 금지';

    comment on column auth.social_identity.id is
        '소셜 식별자 아이디 (Snowflake)';

    comment on column auth.social_identity.created_at is
        '생성 시각';

    comment on column auth.social_identity.updated_at is
        '수정 시각';

    comment on column auth.social_identity.member_id is
        '회원 아이디 (FK: member.id)';

    comment on column auth.social_identity.provider is
        '소셜 제공자 (KAKAO / NAVER)';

    comment on column auth.social_identity.subject is
        '제공자가 발급한 사용자 식별자';

    create index idx_admin_audit_log_action_id
       on auth.admin_audit_log (action, id);

    create index idx_admin_audit_log_actor_member_id_id
       on auth.admin_audit_log (actor_member_id, id);

    create index idx_admin_audit_log_target_id
       on auth.admin_audit_log (target, id);

    create index idx_admin_otp_recovery_code_member_id
       on auth.admin_otp_recovery_code (member_id);

    create index idx_member_role_deactivated_at_id
       on auth.member (role, deactivated_at, id);

    create index idx_member_agreement_member_id_agreement_type
       on auth.member_agreement (member_id, agreement_type);

    create index idx_outbox_published_at_available_at
       on auth.outbox (published_at, available_at);

    create index idx_shipping_address_member_id
       on auth.shipping_address (member_id);

    create index idx_social_identity_member_id
       on auth.social_identity (member_id);
