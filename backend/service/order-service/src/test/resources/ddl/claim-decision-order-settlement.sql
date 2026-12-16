-- #695 PR-2 운영 DDL. 주문 정리 기능 플래그(order.claim.order-settlement.enabled)를 켜기 전에 1회 적용한다(결정 이력 새 종류 ORDER_SETTLEMENT).
-- 원본: ClaimDecisionEntity(ClaimDecisionHistory.Kind) + ddl/order-schema.sql. 직전 운영 형태는 #694(claim-decision.sql) · #722(order-return-reapply-grace.sql) 적용 뒤다.
-- 이름 없는 enum check(claim_decision_kind_check)를 지우고 값 하나를 더한 같은 이름의 check 로 바꾼다. 기존 행은 모두 이전 네 값이라 새 check 를 통과한다.
-- dev 포함 모든 환경에서 적용한다 — ddl-auto=update 는 enum check 를 바꾸지 않는다. 이전 앱은 새 값을 쓰지 않으므로 롤링 · 롤백 중에도 안전하다.
-- 롤백해도 check 를 되돌리지 않는다(새 값 행이 있으면 되돌릴 수 없다). 순서: 이 DDL 적용 → 새 order 배포 → 플래그 켜기.
-- 적용: psql -v ON_ERROR_STOP=1 -f claim-decision-order-settlement.sql. 한 트랜잭션이다 — 실패하면 아무것도 바뀌지 않는다. 다시 적용해도 같은 check 다.
SET client_encoding = 'UTF8';

-- preflight (읽기 전용): 바꿀 check 의 이름과 지금 정의를 확인한다. 기대 결과: 정확히 1행 — claim_decision_kind_check 와 이전 네 값(또는 이미 적용했으면 다섯 값).
-- 행이 없거나 이름이 다르면 적용을 멈추고 실제 이름(\d orders.claim_decision)으로 스크립트를 고친다(IF EXISTS 로 건너뛰지 않는다).
SELECT con.conname, pg_get_constraintdef(con.oid)
FROM pg_constraint con
JOIN pg_class rel ON rel.oid = con.conrelid
JOIN pg_namespace ns ON ns.oid = rel.relnamespace
WHERE ns.nspname = 'orders' AND rel.relname = 'claim_decision' AND con.contype = 'c' AND con.conname = 'claim_decision_kind_check';

BEGIN;
SET LOCAL lock_timeout = '5s';
ALTER TABLE orders.claim_decision DROP CONSTRAINT claim_decision_kind_check;
ALTER TABLE orders.claim_decision ADD CONSTRAINT claim_decision_kind_check CHECK (
    kind IN ('REFUND_CONFIRMATION', 'COMPLETION', 'CANCELLATION_REJECTION', 'RETURN_REJECTION', 'ORDER_SETTLEMENT'));
COMMIT;
