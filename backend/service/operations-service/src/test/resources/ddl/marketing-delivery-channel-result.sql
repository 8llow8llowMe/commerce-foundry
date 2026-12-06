-- Source: OperationsSchemaSnapshotTest -> build/ddl/operations-schema.sql.
-- 기존 C1 세 상태는 보존한다. 발송 게이트를 닫고 구버전 트리거 소비자와 작업 워커를 모두 교체한 뒤 새 값을 기록한다.
-- 새 값이 기록된 DB에 구버전 소비자와 작업 워커를 연결하거나 제약을 구버전으로 좁히지 않는다.
set client_encoding = 'UTF8';
begin;

alter table operations.marketing_delivery
    drop constraint marketing_delivery_status_check,
    add constraint marketing_delivery_status_check check ((status in ('SCHEDULED','STUB_ACCEPTED','SKIPPED_NO_CONSENT','TEST_ACCEPTED','CHANNEL_REJECTED','OUTCOME_UNKNOWN')));

comment on column operations.marketing_delivery.finished_at is
        '자동 실행을 닫은 시각 또는 확정 응답 기록 시각. 예약 중이면 null';

comment on column operations.marketing_delivery.status is
        '자동 실행 상태와 채널 응답 분류 — 고객 도달 상태는 없다';

commit;
