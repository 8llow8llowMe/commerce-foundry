-- #742 PR-A · PR-B. PostgreSQL 17 / delivery schema. 출고 묶음의 주문 점유 칼럼 · 유일 키와 묶음 닫은 시각 칼럼을 더한다.
-- 새 delivery-service 를 기동하기 전에 psql -v ON_ERROR_STOP=1 -f 로 적용한다(dev · local 포함 — PR-A 스크립트를 이미 돌린 곳도 한 번 더.
-- ddl-auto update 는 칼럼 · 유일 키를 먼저 만들 수 있으나 exclusion_reason enum check 교체 · backfill · ck_picking_order_open_order_id 는 하지 않는다).
-- 순서: 출고 묶음 생성 중지 공지 → 이 스크립트 → 아래 사후 점검 → 모든 인스턴스를 새 delivery-service 로 → 사후 점검 한 번 더 → 생성 재개,
-- 묶음 닫기도 재개 뒤부터 쓴다(deploy-guide.md "출고 묶음 주문 점유 배포").
-- 내용: 자기 점검, open_order_id 칼럼 · 코멘트, closed_at 칼럼 · 코멘트, exclusion_reason check 에 IN_ANOTHER_BATCH 추가, 열린 묶음 대상 행 backfill,
-- uk_picking_order_open_order_id · ck_picking_order_open_order_id 추가. 한 트랜잭션이다 — 실패하면 아무것도 바뀌지 않는다.
-- 자기 점검: exclusion_reason 을 보는 check 가(ck_picking_order_target_snapshot · ck_picking_order_open_order_id 를 빼고) 열 check
-- picking_order_exclusion_reason_check 하나뿐이어야 하고, open_order_id 가 이미 있으면 bigint, closed_at 이 이미 있으면 timestamp(6) with time zone
-- 이어야 한다. 아니면 RAISE(P0001).
-- backfill: 닫힌 묶음(closed_at 있음)과 제외 행을 뺀 대상 행 가운데 주문별 최신 묶음(picking_batch.created_at desc, 같으면 batch_id desc)의 행만
-- open_order_id = order_id 로 점유하고, 이미 점유된 주문과 대상 행이 닫힌 묶음에 하나라도 있는 주문은 건너뛴다(첫 배포에는 닫힌 묶음이 없다).
-- 기존 중복 묶음의 행 · 품목 · 검수 이력은 그대로 둔다 — 최신이 아닌 묶음의 대상 행은 점유하지 않는 "밀린 행"으로 남는다(검수는 DELIVERY_044 로 막힌다).
-- 재실행: 닫기를 쓰기 시작한 뒤에도 돌릴 수 있다 — 닫힌 묶음의 행도, 닫힌 묶음에 담겼던 주문의 밀린 행도 점유로 올리지 않는다(밀린 묶음은 생성 때의 옛
-- 스냅숏이라 올리면 이중 포장 · 취소 수량을 꺼내는 길이 된다). 운영 중 재실행도 생성 · 닫기 중지 공지 뒤에 돌리고, 잠금 대기 초과(55P03) · 교착(40P01)이면
-- 아무것도 바뀌지 않았으니 다시 돌린다.
-- 사후 점검 ① (배포 창에서 0행 기대 — 점유 행이 없는 열린 묶음 대상 주문. 배포 창에서 나오면 이 스크립트를 다시 돌린다. 닫기를 쓰기 시작한 뒤 나오는
-- 밀린 행은 정상이다 — 점유 묶음이 닫혀 풀린 주문이다. 그 밀린 묶음을 닫고 새 묶음(새 스냅숏)으로 다시 담는다):
--   select po.order_id, po.batch_id from delivery.picking_order po
--     join delivery.picking_batch b on b.id = po.batch_id
--    where po.exclusion_reason is null and po.open_order_id is null and b.closed_at is null
--      and not exists (select 1 from delivery.picking_order held where held.open_order_id = po.order_id);
-- 사후 점검 ② (0행 기대 — 점유 묶음보다 늦게 만든 열린 묶음의 비점유 대상 행. 재실행으로 고쳐지지 않는다 — 그 묶음 · 주문을 현장에 공지하고 수동 판정한다):
--   select po.batch_id, po.order_id, held.batch_id as holding_batch_id from delivery.picking_order po
--     join delivery.picking_batch b on b.id = po.batch_id
--     join delivery.picking_order held on held.open_order_id = po.order_id
--     join delivery.picking_batch hb on hb.id = held.batch_id
--    where po.exclusion_reason is null and po.open_order_id is null and b.closed_at is null and (b.created_at, b.id) > (hb.created_at, hb.id);
-- 사후 점검 ③ (0행 기대 — 닫힌 묶음인데 점유가 남은 행. 불변식 위반이라 그 묶음 상세가 500 이다. closed_at 을 손으로 채우지 않는다 — 닫기 API 를 쓴다):
--   select po.batch_id, po.order_id from delivery.picking_order po
--     join delivery.picking_batch b on b.id = po.batch_id
--    where b.closed_at is not null and po.open_order_id is not null;
-- 제약 · 코멘트 문안은 Hibernate 생성 스냅숏(delivery-schema.sql)과 같다. Source: DeliverySchemaSnapshotTest -> build/ddl/delivery-schema.sql.
SET client_encoding = 'UTF8';
BEGIN;
SET LOCAL lock_timeout = '2s';
SET LOCAL statement_timeout = '30s';
LOCK TABLE delivery.picking_batch, delivery.picking_order IN ACCESS EXCLUSIVE MODE;
DO $$
DECLARE
    reason_checks text[];
    open_order_type text;
    closed_at_type text;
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
    SELECT format_type(a.atttypid, a.atttypmod) INTO closed_at_type
      FROM pg_attribute a
     WHERE a.attrelid = 'delivery.picking_batch'::regclass AND a.attname = 'closed_at' AND NOT a.attisdropped;
    IF closed_at_type IS NOT NULL AND closed_at_type <> 'timestamp(6) with time zone' THEN
        RAISE EXCEPTION 'delivery.picking_batch.closed_at must be timestamp(6) with time zone (found %)', closed_at_type;
    END IF;
END
$$;
ALTER TABLE delivery.picking_batch ADD COLUMN IF NOT EXISTS closed_at timestamp(6) with time zone;
COMMENT ON COLUMN delivery.picking_batch.closed_at IS
    '닫은 시각 (UTC) — null 이면 열린 묶음. 닫으면 되돌리지 않고 이 묶음의 주문 점유를 푼다';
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
         WHERE t.exclusion_reason IS NULL AND b.closed_at IS NULL
           AND NOT EXISTS (SELECT 1 FROM delivery.picking_order c JOIN delivery.picking_batch cb ON cb.id = c.batch_id
                            WHERE c.order_id = t.order_id AND c.exclusion_reason IS NULL AND cb.closed_at IS NOT NULL)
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
