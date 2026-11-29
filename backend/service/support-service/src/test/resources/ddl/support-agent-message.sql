-- #471 A3 상담원 메시지 — 운영 · dev 수동 적용 DDL (배포 전 1회).
-- 정본은 MessageEntity 와 스냅숏 ddl/support-schema.sql 이다.
-- dev 포함 모든 환경에서 새 앱을 기동하기 전에 적용한다 — dev 의 ddl-auto=update 는 enum check · ck 제약을 바꾸지 않는다.
-- 기존 메시지는 모두 CUSTOMER 라 새 check 를 그대로 통과한다.
-- 적용: psql -v ON_ERROR_STOP=1 -f support-agent-message.sql. ALTER 는 한 트랜잭션이다 — 실패하면 아무것도 바뀌지 않는다. 성공 뒤 재실행하지 않는다.
SET client_encoding = 'UTF8';

-- preflight 1 (읽기 전용): 바꿀 enum check 의 기본 이름을 확인한다. 기대 결과: 정확히 1행 support_message_author_type_check.
-- 빠지거나 이름이 다르면 적용을 멈추고 실제 이름(\d support.support_message)으로 스크립트를 고친다(IF EXISTS 로 건너뛰지 않는다).
SELECT con.conname
FROM pg_constraint con
JOIN pg_class rel ON rel.oid = con.conrelid
JOIN pg_namespace ns ON ns.oid = rel.relnamespace
WHERE ns.nspname = 'support' AND rel.relname = 'support_message'
  AND con.conname IN ('support_message_author_type_check', 'ck_support_message_agent_author')
ORDER BY 1;

-- preflight 2 (읽기 전용): 새 check 에 걸릴 기존 행. 기대 결과: 0행.
SELECT id FROM support.support_message WHERE author_type <> 'CUSTOMER';

begin;
set local lock_timeout = '5s';

alter table support.support_message
    drop constraint support_message_author_type_check,
    add constraint support_message_author_type_check check ((author_type in ('CUSTOMER','AGENT'))),
    add constraint ck_support_message_agent_author check (author_type <> 'AGENT' or author_member_id is not null);

commit;
