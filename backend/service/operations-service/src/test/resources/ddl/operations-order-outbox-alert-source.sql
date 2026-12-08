-- #477. 운영자가 새 operations 배포 전에 psql -v ON_ERROR_STOP=1 -f 로 적용한다.
-- Hibernate 생성 operations-schema.sql의 CHECK와 일치한다. 기존 데이터를 갱신하거나 신규 행을 넣지 않는다.
SET client_encoding = 'UTF8';
BEGIN;
SET LOCAL lock_timeout = '2s';
SET LOCAL statement_timeout = '30s';

ALTER TABLE operations.outbox_alert_state
    DROP CONSTRAINT ck_outbox_alert_state_source,
    ADD CONSTRAINT ck_outbox_alert_state_source
        CHECK (source in ('PAYMENT','RESTORE_AGING','RESTORE_HELD','REFUND_RECORDING','ORDER'));

COMMIT;
