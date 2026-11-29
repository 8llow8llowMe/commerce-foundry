-- #471-B1 상담원 이관 알림 outbox — 운영 수동 적용 DDL (배포 전 1회).
-- 정본은 OutboxEntity · ShedLockEntity 와 스냅숏 ddl/support-schema.sql 이다(payment.outbox · payment.shedlock 과 같은 모양).
-- 이 버전부터 고객 상담원 연결 요청이 메시징 on/off 와 무관하게 support.outbox 에 쓴다 — 앱 배포 전에 적용한다(없으면 연결 요청이 500).
-- dev 는 ddl-auto=update 가 두 테이블 · 인덱스를 새로 만든다(새 테이블이라 check 교체 문제가 없다). 운영(ddl-auto=none)만 이 스크립트를 쓴다.
-- 적용: psql -v ON_ERROR_STOP=1 -f support-messaging.sql. 한 트랜잭션이다 — 실패하면 아무것도 바뀌지 않는다. 성공 뒤 재실행하지 않는다.
SET client_encoding = 'UTF8';

-- preflight (읽기 전용): 이미 있는지 확인한다. 기대 결과: 0행. 행이 나오면 멈추고 원인을 확인한다.
SELECT table_name FROM information_schema.tables WHERE table_schema = 'support' AND table_name IN ('outbox', 'shedlock');

begin;

create table support.outbox (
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

comment on table support.outbox is '이벤트 발행 대기열 (transactional outbox)';
comment on column support.outbox.id is 'outbox 행 아이디 (Snowflake — 시간순, 같은 키의 발행 순서)';
comment on column support.outbox.created_at is '생성 시각';
comment on column support.outbox.updated_at is '수정 시각';
comment on column support.outbox.aggregate_id is '집합 아이디 — Kafka 키(같은 키는 같은 파티션 · 순서)';
comment on column support.outbox.aggregate_type is '집합 종류 (예: conversation)';
comment on column support.outbox.available_at is '이 시각부터 보낸다 — 예약 · 재시도 백오프 같은 지연 발행';
comment on column support.outbox.event_type is '이벤트 종류 — 토픽 끝 토막 (예: conversation-handoff-requested)';
comment on column support.outbox.last_error_code is '마지막 발행 실패 코드 (예외 타입 · Kafka 오류 코드만, 메시지 원문 없음)';
comment on column support.outbox.payload is '이벤트 봉투 JSON (고객 메시지 · 개인정보 없음)';
comment on column support.outbox.publish_attempts is '실패한 발행 시도 수';
comment on column support.outbox.published_at is 'Kafka 에 보낸 시각. 아직이면 null';
comment on column support.outbox.schema_version is '페이로드 계약 버전 (1부터)';
comment on column support.outbox.version is '낙관적 락 버전 — 발행 표시 · 실패 기록이 올린다';

create index idx_outbox_published_at_available_at on support.outbox (published_at, available_at);

create table support.shedlock (
    name varchar(64) not null,
    lock_until timestamp(6) with time zone not null,
    locked_at timestamp(6) with time zone not null,
    locked_by varchar(255) not null,
    primary key (name)
);

comment on table support.shedlock is '단일 실행 락 (ShedLock — outbox 릴레이 · 정리)';
comment on column support.shedlock.name is '락 이름';
comment on column support.shedlock.lock_until is '이 시각까지 락을 쥔다';
comment on column support.shedlock.locked_at is '락을 잡은 시각';
comment on column support.shedlock.locked_by is '락을 잡은 인스턴스 (호스트 이름)';

commit;
