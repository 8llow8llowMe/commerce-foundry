-- Source: OperationsSchemaSnapshotTest -> build/ddl/operations-schema.sql.
-- operations.marketing_campaign 테이블을 만드는 DDL 을 먼저 적용한다. 이 파일은 새 operations 를 배포하기 전에 적용한다 —
-- 새 버전은 예약을 읽고 저장하는 SQL 에 campaign_id 를 넣으므로, 칸이 없으면 트리거와 발송 작업이 실패한다.
-- 구버전은 이 칸을 모르고 null 로 저장하므로 먼저 적용해도 동작이 같다. 기존 예약은 null 그대로 두고 채우지 않는다.
set client_encoding = 'UTF8';
begin;
set local lock_timeout = '5s';

alter table operations.marketing_delivery
    add column campaign_id bigint;

comment on column operations.marketing_delivery.campaign_id is
        '예약 시점에 진행 중이던 캠페인 (FK: marketing_campaign.id). 없으면 null';

commit;

-- 적용은 psql -v ON_ERROR_STOP=1 -f 로 한다 — 앞 문장이 실패했는데 성공으로 끝나는 일을 막는다.
-- 트랜잭션 밖에서 실행한다. 실패해 INVALID 인덱스가 남으면 drop index concurrently 뒤 다시 만든다.
create index concurrently if not exists idx_marketing_delivery_campaign_id_created_at_id
    on operations.marketing_delivery (campaign_id, created_at, id);
