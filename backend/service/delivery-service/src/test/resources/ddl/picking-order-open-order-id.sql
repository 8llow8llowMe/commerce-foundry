-- #742 PR-A. PostgreSQL 17 / delivery schema. 출고 묶음의 주문 점유 칼럼과 유일 키를 더한다.
-- 새 delivery-service 를 기동하기 전에 psql -v ON_ERROR_STOP=1 -f 로 적용한다(dev · local 포함 — ddl-auto update 는 칼럼 · 유일 키를 먼저 만들 수 있으나
-- exclusion_reason enum check 교체 · backfill · ck_picking_order_open_order_id 는 하지 않는다). 운영은 #742 PR-B 와 함께 배포한다.
-- 순서: 출고 묶음 생성 중지 공지 → 이 스크립트 → 아래 사후 점검 → 새 delivery-service → 사후 점검 한 번 더 → 생성 재개
-- (deploy-guide.md "출고 묶음 주문 점유 배포").
-- 내용: 자기 점검, open_order_id 칼럼 · 코멘트, exclusion_reason check 에 IN_ANOTHER_BATCH 추가, 기존 대상 행 backfill, uk_picking_order_open_order_id ·
-- ck_picking_order_open_order_id 추가. 한 트랜잭션이다 — 실패하면 아무것도 바뀌지 않는다.
-- 자기 점검: exclusion_reason 을 보는 check 가(ck_picking_order_target_snapshot · ck_picking_order_open_order_id 를 빼고) 열 check
-- picking_order_exclusion_reason_check 하나뿐이어야 하고, open_order_id 가 이미 있으면 bigint 여야 한다. 아니면 RAISE(P0001).
-- backfill: 제외 행을 뺀 대상 행 가운데 주문별 최신 묶음(picking_batch.created_at desc, 같으면 batch_id desc)의 행만 open_order_id = order_id 로 점유하고,
-- 이미 점유된 주문은 건너뛴다. 기존 중복 묶음의 행 · 품목 · 검수 이력은 그대로 둔다 — 최신이 아닌 묶음의 대상 행은 점유하지 않는 "밀린 행"으로 남는다.
-- 다시 실행해도 같은 최종 상태다. 단 PR-B 의 묶음 닫기(점유 해제)를 운영에서 쓰기 시작한 뒤에는 다시 실행하지 않는다 — 닫은 묶음의 주문을 다시 점유한다.
-- 사후 점검 ① (0행 기대 — 점유 행이 없는 대상 주문. 나오면 재실행 조건 안에서 이 스크립트를 다시 돌린다):
--   select po.order_id, po.batch_id from delivery.picking_order po
--    where po.exclusion_reason is null and po.open_order_id is null
--      and not exists (select 1 from delivery.picking_order held where held.open_order_id = po.order_id);
-- 사후 점검 ② (0행 기대 — 점유 묶음보다 늦게 만든 비점유 대상 행. 재실행으로 고쳐지지 않는다 — 그 묶음 · 주문을 현장에 공지하고 수동 판정한다):
--   select po.batch_id, po.order_id, held.batch_id as holding_batch_id from delivery.picking_order po
--     join delivery.picking_batch b on b.id = po.batch_id
--     join delivery.picking_order held on held.open_order_id = po.order_id
--     join delivery.picking_batch hb on hb.id = held.batch_id
--    where po.exclusion_reason is null and po.open_order_id is null and (b.created_at, b.id) > (hb.created_at, hb.id);
-- 제약 · 코멘트 문안은 Hibernate 생성 스냅숏(delivery-schema.sql)과 같다. Source: DeliverySchemaSnapshotTest -> build/ddl/delivery-schema.sql.
SET client_encoding = 'UTF8';
BEGIN;
SET LOCAL lock_timeout = '2s';
SET LOCAL statement_timeout = '30s';
LOCK TABLE delivery.picking_order IN ACCESS EXCLUSIVE MODE;
DO $$
DECLARE
    reason_checks text[];
    open_order_type text;
BEGIN
    SELECT coalesce(array_agg(c.conname::text ORDER BY c.conname), ARRAY[]::text[]) INTO reason_checks
      FROM pg_constraint c
      JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attname = 'exclusion_reason' AND NOT a.attisdropped
     WHERE c.conrelid = 'delivery.picking_order'::regclass AND c.contype = 'c' AND a.attnum = ANY (c.conkey)
       AND c.conname NOT IN ('ck_picking_order_target_snapshot', 'ck_picking_order_open_order_id');
    IF reason_checks <> ARRAY['picking_order_exclusion_reason_check']::text[] THEN
        RAISE EXCEPTION 'delivery.picking_order.exclusion_reason must have only the column check picking_order_exclusion_reason_check (found %)',
            reason_checks;
    END IF;
    SELECT format_type(a.atttypid, a.atttypmod) INTO open_order_type
      FROM pg_attribute a
     WHERE a.attrelid = 'delivery.picking_order'::regclass AND a.attname = 'open_order_id' AND NOT a.attisdropped;
    IF open_order_type IS NOT NULL AND open_order_type <> 'bigint' THEN
        RAISE EXCEPTION 'delivery.picking_order.open_order_id must be bigint (found %)', open_order_type;
    END IF;
END
$$;
ALTER TABLE delivery.picking_order ADD COLUMN IF NOT EXISTS open_order_id bigint;
COMMENT ON COLUMN delivery.picking_order.open_order_id IS
    '점유 주문 아이디 (외부 FK: order-service orders.id) — 주문을 점유한 대상 행만 order_id 와 같고, 제외 행 · 이행 때 밀린 레거시 대상 행 · 점유를 푼 행은 null (주문당 점유 1행)';
ALTER TABLE delivery.picking_order DROP CONSTRAINT picking_order_exclusion_reason_check;
ALTER TABLE delivery.picking_order ADD CONSTRAINT picking_order_exclusion_reason_check
    CHECK ((exclusion_reason in ('ORDER_NOT_FOUND','PAYMENT_PENDING','CANCELED_OR_EXPIRED','ALREADY_SHIPPED','NOT_READY_TO_SHIP','OVERSEAS_SHIPPING','CUSTOM_ORDER_INCLUDED','NO_ORDER_ITEMS','IN_ANOTHER_BATCH')));
UPDATE delivery.picking_order po
   SET open_order_id = po.order_id
  FROM (
        SELECT DISTINCT ON (t.order_id) t.id
          FROM delivery.picking_order t
          JOIN delivery.picking_batch b ON b.id = t.batch_id
         WHERE t.exclusion_reason IS NULL
         ORDER BY t.order_id, b.created_at DESC, t.batch_id DESC
       ) latest
 WHERE po.id = latest.id
   AND NOT EXISTS (SELECT 1 FROM delivery.picking_order held WHERE held.open_order_id = po.order_id);
ALTER TABLE delivery.picking_order DROP CONSTRAINT IF EXISTS uk_picking_order_open_order_id;
ALTER TABLE delivery.picking_order ADD CONSTRAINT uk_picking_order_open_order_id UNIQUE (open_order_id);
ALTER TABLE delivery.picking_order DROP CONSTRAINT IF EXISTS ck_picking_order_open_order_id;
ALTER TABLE delivery.picking_order ADD CONSTRAINT ck_picking_order_open_order_id
    CHECK (open_order_id is null or (exclusion_reason is null and open_order_id = order_id));
COMMIT;
