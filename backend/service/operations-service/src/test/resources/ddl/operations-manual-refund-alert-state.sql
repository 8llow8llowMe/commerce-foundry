-- #910 C2b. 기본 OFF 상태에서 새 operations-service 배포 전 1회 적용한다.
-- psql -v ON_ERROR_STOP=1 -f operations-manual-refund-alert-state.sql
-- 앱 롤백 시 상태 행과 알림은 보존한다. 기존 테이블 변경과 백필은 없다.
set client_encoding = 'UTF8';
begin;
set local lock_timeout = '5s';

create table operations.manual_refund_alert_state (
    id smallint not null,
    created_at timestamp(6) with time zone not null,
    updated_at timestamp(6) with time zone not null,
    cleanup_alert_at timestamp(6) with time zone,
    last_accepted_local_at timestamp(6) with time zone not null,
    last_generation bigint not null,
    last_observed_at timestamp(6) with time zone not null,
    permanent_alert_at timestamp(6) with time zone,
    restoration_alert_at timestamp(6) with time zone,
    version bigint not null,
    primary key (id),
    constraint ck_manual_refund_alert_state_singleton check (id = 1),
    constraint ck_manual_refund_alert_state_generation check (last_generation > 0),
    constraint ck_manual_refund_alert_state_chronology check (last_observed_at <= last_accepted_local_at and (permanent_alert_at is null or permanent_alert_at <= last_accepted_local_at) and (restoration_alert_at is null or restoration_alert_at <= last_accepted_local_at) and (cleanup_alert_at is null or cleanup_alert_at <= last_accepted_local_at))
);

comment on table operations.manual_refund_alert_state is
    '수동 환불 대사 알림의 수락 워터마크';

comment on column operations.manual_refund_alert_state.id is
    '대사 알림 상태의 고정 키';

comment on column operations.manual_refund_alert_state.created_at is
    '생성 시각';

comment on column operations.manual_refund_alert_state.updated_at is
    '수정 시각';

comment on column operations.manual_refund_alert_state.cleanup_alert_at is
    '주문 정리 실패의 마지막 알림 시각';

comment on column operations.manual_refund_alert_state.last_accepted_local_at is
    '마지막 수락 로컬 시각';

comment on column operations.manual_refund_alert_state.last_generation is
    '마지막 수락 원천 스캔 세대';

comment on column operations.manual_refund_alert_state.last_observed_at is
    '마지막 수락 원천 조회 시각';

comment on column operations.manual_refund_alert_state.permanent_alert_at is
    '영구 불일치의 마지막 알림 시각';

comment on column operations.manual_refund_alert_state.restoration_alert_at is
    '재고 복원 실패의 마지막 알림 시각';

comment on column operations.manual_refund_alert_state.version is
    '낙관적 락 버전';

commit;
