-- #471-B2 상담원 이관 알림 — 운영 수동 적용 DDL (켜기 전 1회).
-- 정본은 CsHandoffAlertEntity · CsHandoffAlertWindowEntity 와 스냅숏 ddl/operations-schema.sql 이다.
-- 새 테이블 두 개뿐이라 기존 행에 영향이 없다. 게이트(OPERATIONS_CS_HANDOFF_ALERT_ENABLED)를 켜기 전에 적용한다 — 꺼져 있으면 앱은 두 테이블을 쓰지 않는다.
-- dev 는 ddl-auto=update 가 두 테이블을 새로 만든다(check 포함 새 테이블). 운영(ddl-auto=none)만 이 스크립트를 쓴다.
-- 적용: psql -v ON_ERROR_STOP=1 -f operations-cs-handoff-alert.sql. 한 트랜잭션이다. 성공 뒤 재실행하지 않는다.
SET client_encoding = 'UTF8';

-- preflight (읽기 전용): 이미 있는지 확인한다. 기대 결과: 0행.
SELECT table_name FROM information_schema.tables WHERE table_schema = 'operations' AND table_name IN ('cs_handoff_alert', 'cs_handoff_alert_window');

begin;

create table operations.cs_handoff_alert (
    handoff_id bigint not null,
    created_at timestamp(6) with time zone not null,
    updated_at timestamp(6) with time zone not null,
    conversation_id bigint not null,
    notified boolean not null,
    requested_at timestamp(6) with time zone not null,
    primary key (handoff_id),
    constraint ck_cs_handoff_alert_ids check (handoff_id > 0 and conversation_id > 0)
);

comment on table operations.cs_handoff_alert is '받은 상담원 이관 회차 (알림 중복 방지)';
comment on column operations.cs_handoff_alert.handoff_id is '이관 회차 아이디 (외부 FK: support-service support_conversation_event.id)';
comment on column operations.cs_handoff_alert.created_at is '생성 시각';
comment on column operations.cs_handoff_alert.updated_at is '수정 시각';
comment on column operations.cs_handoff_alert.conversation_id is '대화 아이디 (외부 FK: support-service support_conversation.id)';
comment on column operations.cs_handoff_alert.notified is '운영자 알림을 만들었는지 — 같은 대화의 억제 시간 안 재이관이면 false';
comment on column operations.cs_handoff_alert.requested_at is '이관 요청 시각 (UTC, 이벤트 값)';

create table operations.cs_handoff_alert_window (
    conversation_id bigint not null,
    created_at timestamp(6) with time zone not null,
    updated_at timestamp(6) with time zone not null,
    last_notified_at timestamp(6) with time zone not null,
    primary key (conversation_id),
    constraint ck_cs_handoff_alert_window_conversation_id check (conversation_id > 0)
);

comment on table operations.cs_handoff_alert_window is '대화별 마지막 상담원 이관 알림 시각 (재이관 알림 억제)';
comment on column operations.cs_handoff_alert_window.conversation_id is '대화 아이디 (외부 FK: support-service support_conversation.id)';
comment on column operations.cs_handoff_alert_window.created_at is '생성 시각';
comment on column operations.cs_handoff_alert_window.updated_at is '수정 시각';
comment on column operations.cs_handoff_alert_window.last_notified_at is '마지막으로 운영자 알림을 만든 시각 (UTC)';

commit;
