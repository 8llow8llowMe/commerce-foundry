-- #470 상담 본문 보존 정리에서 대화를 빼는 보류 · 해제 — 운영 수동 적용 DDL (1회).
-- 정본은 ConversationRetentionHoldEntity 와 스냅숏 ddl/support-schema.sql 이다. 새 테이블 하나만 만들고 기존 support 테이블의 행 · 제약은 바꾸지 않는다.
-- 운영(ddl-auto=none)은 새 이미지를 배포하기 전에 적용한다 — 테이블이 없으면 보류 API 가 실패하고, 보존 정리는 질의가 실패해 아무것도 지우지 않는다. 그 밖의 상담 기능은 그대로다.
-- dev(ddl-auto=update)는 새 앱이 기동하면서 같은 테이블을 만든다. 앱 배포 전에 적용하고, 이미 만들어졌으면 적용하지 않는다(preflight 로 확인).
-- 적용: psql -v ON_ERROR_STOP=1 -f support-conversation-retention-hold.sql. 한 트랜잭션이다 — 실패하면 아무것도 바뀌지 않는다. 성공 뒤 재실행하지 않는다(테이블이 있어 실패한다).
-- 이미지를 되돌려도 이 테이블을 지우지 않는다 — 분쟁 중인 대화의 보류 기록이다. 배포 · 롤백 순서는 deploy-guide.md 를 따른다.
set client_encoding = 'UTF8';

-- preflight (읽기 전용): 같은 이름의 테이블이 아직 없어야 한다. 기대 결과: 1행 null. null 이 아니면 적용을 멈춘다.
select to_regclass('support.support_conversation_retention_hold');

begin;

create table support.support_conversation_retention_hold (
    id bigint not null,
    created_at timestamp(6) with time zone not null,
    updated_at timestamp(6) with time zone not null,
    active_conversation_id bigint,
    conversation_id bigint not null,
    placed_at timestamp(6) with time zone not null,
    placed_by_member_id bigint not null,
    reason varchar(32) not null check ((reason in ('CUSTOMER_DISPUTE','PAYMENT_DISPUTE','LEGAL_REQUEST','INCIDENT_INVESTIGATION'))),
    release_reason varchar(32) check ((release_reason in ('REASON_ENDED','PLACED_BY_MISTAKE'))),
    released_at timestamp(6) with time zone,
    released_by_member_id bigint,
    version bigint not null,
    primary key (id),
    constraint uk_support_conversation_retention_hold_active_conversation_id unique (active_conversation_id),
    constraint ck_support_conversation_retention_hold_state check (id > 0 and conversation_id > 0 and placed_by_member_id > 0 and ((active_conversation_id is not null and active_conversation_id = conversation_id and release_reason is null and released_by_member_id is null and released_at is null) or (active_conversation_id is null and release_reason is not null and released_by_member_id is not null and released_by_member_id > 0 and released_at is not null and released_at >= placed_at)))
);

comment on table support.support_conversation_retention_hold is
    '상담 본문 보존 정리 보류 (한 행이 보류 한 번)';

comment on column support.support_conversation_retention_hold.id is
    '보류 아이디 (Snowflake)';

comment on column support.support_conversation_retention_hold.created_at is
    '생성 시각';

comment on column support.support_conversation_retention_hold.updated_at is
    '수정 시각';

comment on column support.support_conversation_retention_hold.active_conversation_id is
    '걸려 있는 보류의 대화 아이디 — 풀면 null (대화당 걸린 보류 1개 유니크)';

comment on column support.support_conversation_retention_hold.conversation_id is
    '대화 아이디 (FK: support_conversation.id)';

comment on column support.support_conversation_retention_hold.placed_at is
    '보류한 시각 (UTC)';

comment on column support.support_conversation_retention_hold.placed_by_member_id is
    '보류한 운영자 아이디 (외부 FK: auth-service member.id)';

comment on column support.support_conversation_retention_hold.reason is
    '보류 사유';

comment on column support.support_conversation_retention_hold.release_reason is
    '해제 사유, 걸려 있으면 null';

comment on column support.support_conversation_retention_hold.released_at is
    '해제한 시각 (UTC), 걸려 있으면 null';

comment on column support.support_conversation_retention_hold.released_by_member_id is
    '해제한 운영자 아이디 (외부 FK: auth-service member.id), 걸려 있으면 null';

comment on column support.support_conversation_retention_hold.version is
    '낙관적 락 버전';

create index idx_support_conversation_retention_hold_conversation_id_id
   on support.support_conversation_retention_hold (conversation_id, id);

commit;
