-- #722 운영 DDL. 새 order-service 기동 전에 1회 적용한다(반품 거절 뒤 자동 구매 확정 재접수 유예 기한).
-- nullable 칸 추가뿐이라 기존 행은 null 그대로다(소급 없음 — null 이면 배송 완료 시각 + 기본 기간만 본다). 인덱스는 만들지 않는다.
-- 이전 앱은 이 칸을 모르고 INSERT · UPDATE 해도 null 로 남는다. 앱 롤백 시에도 칸을 지우지 않는다. 다시 적용해도 바뀌지 않는다(IF NOT EXISTS).
SET client_encoding = 'UTF8';
BEGIN;
SET LOCAL lock_timeout = '5s';
ALTER TABLE orders.orders ADD COLUMN IF NOT EXISTS auto_confirm_due_at timestamp(6) with time zone;

COMMENT ON COLUMN orders.orders.auto_confirm_due_at IS
    '자동 구매 확정 기한 (#722). 반품 정리로 배송 완료에 돌아올 때 채운다. 배송 완료 상태에서만 쓰고 다른 상태에서는 마지막 값이 남는다. null 이면 배송 완료 시각 + 기본 기간만 본다';
COMMIT;
