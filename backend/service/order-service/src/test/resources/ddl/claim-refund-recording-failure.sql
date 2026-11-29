-- #727 PR-A 운영 DDL (배포 전 1회) — 환불 기록 연속 실패(503 ORDER_036) 관측 전용 테이블. 클레임당 한 행.
-- 원본: ClaimRefundRecordingFailureEntity + ddl/order-schema.sql. 직전 운영 형태는 #17 B2c(claim-return-fault.sql) 적용 뒤다.
-- 새 order 를 기동하기 전에 적용한다 — ddl-auto=validate 라 테이블이 없으면 기동하지 않는다. 기존 행은 건드리지 않는다(새 테이블뿐).
-- 이전 앱은 이 테이블을 모르고 읽지도 쓰지도 않으므로 롤링 · 롤백 중에도 안전하다. 롤백해도 테이블은 남겨 둔다.
-- 적용: psql -v ON_ERROR_STOP=1 -f claim-refund-recording-failure.sql. 한 트랜잭션이다 — 실패하면 아무것도 바뀌지 않는다. 성공 뒤 재실행하지 않는다.
SET client_encoding = 'UTF8';

SET lock_timeout = '5s';
BEGIN;
CREATE TABLE orders.claim_refund_recording_failure (
    claim_id bigint NOT NULL,
    created_at timestamp(6) with time zone NOT NULL,
    updated_at timestamp(6) with time zone NOT NULL,
    consecutive_count integer NOT NULL,
    first_failed_at timestamp(6) with time zone NOT NULL,
    last_failed_at timestamp(6) with time zone NOT NULL,
    PRIMARY KEY (claim_id),
    CONSTRAINT ck_claim_refund_recording_failure_count_positive CHECK (consecutive_count >= 1 and first_failed_at <= last_failed_at)
);

COMMENT ON TABLE orders.claim_refund_recording_failure IS '클레임 환불 기록 연속 실패 관측 (503 ORDER_036, 클레임당 1행)';
COMMENT ON COLUMN orders.claim_refund_recording_failure.claim_id IS '클레임 아이디 (FK: claim.id)';
COMMENT ON COLUMN orders.claim_refund_recording_failure.created_at IS '생성 시각';
COMMENT ON COLUMN orders.claim_refund_recording_failure.updated_at IS '수정 시각';
COMMENT ON COLUMN orders.claim_refund_recording_failure.consecutive_count IS '잇단 환불 기록 실패(ORDER_036) 횟수';
COMMENT ON COLUMN orders.claim_refund_recording_failure.first_failed_at IS '이번 연속 실패의 첫 시각';
COMMENT ON COLUMN orders.claim_refund_recording_failure.last_failed_at IS '이번 연속 실패의 마지막 시각';
COMMIT;
