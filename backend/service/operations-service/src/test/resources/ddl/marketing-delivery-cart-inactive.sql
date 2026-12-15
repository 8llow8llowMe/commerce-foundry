-- Source: OperationsSchemaSnapshotTest -> build/ddl/operations-schema.sql.
-- 기존 여섯 상태는 보존한다(#1180 marketing-delivery-channel-result.sql 적용 뒤). 발송 게이트를 닫고 작업 워커를 모두 교체한 뒤 새 값을 기록한다.
-- 새 값이 기록된 DB에 구버전 작업 워커를 연결하거나 제약을 구버전으로 좁히지 않는다.
set client_encoding = 'UTF8';
begin;

alter table operations.marketing_delivery
    drop constraint marketing_delivery_status_check,
    add constraint marketing_delivery_status_check check ((status in ('SCHEDULED','STUB_ACCEPTED','SKIPPED_NO_CONSENT','TEST_ACCEPTED','CHANNEL_REJECTED','OUTCOME_UNKNOWN','SKIPPED_CART_INACTIVE')));

commit;
