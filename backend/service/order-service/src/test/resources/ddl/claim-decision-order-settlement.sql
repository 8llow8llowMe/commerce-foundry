-- #695 PR-2 운영 DDL. 주문 정리 기능 플래그(order.claim.order-settlement.enabled)를 켜기 전에 1회 적용한다(결정 이력 새 종류 ORDER_SETTLEMENT).
-- 원본: ClaimDecisionEntity(ClaimDecisionHistory.Kind) + ddl/order-schema.sql. 직전 운영 형태는 #694(claim-decision.sql) · #722(order-return-reapply-grace.sql) 적용 뒤다.
-- 이름 없는 enum check(claim_decision_kind_check)를 지우고 값 하나를 더한 같은 이름의 check 로 바꾼다. 기존 행은 모두 이전 네 값이라 새 check 를 통과한다.
-- dev 포함 모든 환경에서 적용한다 — ddl-auto=update 는 enum check 를 바꾸지 않는다. 미적용이면 정리 실행이 결정 이력 저장에서 막혀 503 ORDER_077(저장 0건)이다.
-- 순서: 이 DDL 적용 → 새 order 배포 → 모든 인스턴스가 새 버전이 된 뒤 플래그 켜기. 플래그를 켜기 전에는 새 값 행이 없어 이전 order 로 롤백해도 안전하다.
-- 플래그를 켜 ORDER_SETTLEMENT 행이 생긴 뒤에는 PR-2 이전 order 로 롤백하지 않는다 — 이전 앱의 enum 이 이 값을 읽지 못해 그 클레임의 어드민 상세가 500 이고,
-- 플래그를 꺼도 행이 남아 풀리지 않는다. 롤링 배포 중에 플래그를 켜도 같은 이유로 남은 이전 인스턴스의 어드민 상세가 500 이다. check 는 되돌리지 않는다.
-- 적용: psql -v ON_ERROR_STOP=1 -f claim-decision-order-settlement.sql. 한 트랜잭션이다 — 실패하면 아무것도 바뀌지 않는다. 다시 적용해도 같은 check 다.
SET client_encoding = 'UTF8';

-- preflight (읽기 전용): orders.claim_decision 의 check 제약 전부를 이름 · 정의와 함께 본다. 기대 결과: 정확히 2행 — ck_claim_decision_fields 와
-- claim_decision_kind_check(이전 네 값, 이미 적용했으면 다섯 값). 종류 check 가 다른 이름이거나 둘 이상이면 적용을 멈추고 실제 이름으로 스크립트를 고친다
-- (IF EXISTS 로 건너뛰지 않는다 — 옛 check 가 남으면 새 값이 여전히 막힌다).
SELECT con.conname, pg_get_constraintdef(con.oid)
FROM pg_constraint con
JOIN pg_class rel ON rel.oid = con.conrelid
JOIN pg_namespace ns ON ns.oid = rel.relnamespace
WHERE ns.nspname = 'orders' AND rel.relname = 'claim_decision' AND con.contype = 'c'
ORDER BY con.conname;

BEGIN;
SET LOCAL lock_timeout = '5s';
ALTER TABLE orders.claim_decision DROP CONSTRAINT claim_decision_kind_check;
ALTER TABLE orders.claim_decision ADD CONSTRAINT claim_decision_kind_check CHECK (
    kind IN ('REFUND_CONFIRMATION', 'COMPLETION', 'CANCELLATION_REJECTION', 'RETURN_REJECTION', 'ORDER_SETTLEMENT'));
COMMIT;
