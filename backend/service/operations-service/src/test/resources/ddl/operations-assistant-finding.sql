-- #224 P1-2 운영 비서 탐지 결과 저장 — 운영 수동 적용 DDL (새 operations-service 배포 전 1회).
-- 정본은 AssistantFindingEntity · AssistantFindingScanEntity 와 스냅숏 ddl/operations-schema.sql 이다.
-- 새 테이블 두 개와 인덱스 하나뿐이라 기존 행에 영향이 없다. 이 버전에는 두 테이블을 쓰는 실행 경로가 없다(탐지 스캔 연결은 #224 P1-3).
-- dev 는 ddl-auto=update 가 두 테이블을 새로 만든다(check 포함 새 테이블). 운영(ddl-auto=none)만 이 스크립트를 쓴다.
-- 적용: psql -v ON_ERROR_STOP=1 -f operations-assistant-finding.sql. 한 트랜잭션이다. 성공 뒤 재실행하지 않는다.
SET client_encoding = 'UTF8';

-- preflight (읽기 전용): 이미 있는지 확인한다. 기대 결과: 0행.
SELECT table_name FROM information_schema.tables WHERE table_schema = 'operations' AND table_name IN ('assistant_finding', 'assistant_finding_scan');

begin;
set local lock_timeout = '5s';

create table operations.assistant_finding (
    id bigint not null,
    created_at timestamp(6) with time zone not null,
    updated_at timestamp(6) with time zone not null,
    alerted_stage integer,
    first_detected_at timestamp(6) with time zone not null,
    last_seen_at timestamp(6) with time zone not null,
    observed_count integer not null,
    occurred_at timestamp(6) with time zone not null,
    resolved_at timestamp(6) with time zone,
    severity varchar(16) not null check ((severity in ('INFO','WARNING','CRITICAL'))),
    source_id bigint not null,
    stage integer not null,
    status varchar(16) not null check ((status in ('OPEN','RESOLVED','EXPIRED'))),
    type varchar(48) not null,
    version bigint not null,
    primary key (id),
    constraint uk_assistant_finding_type_source_id unique (type, source_id),
    constraint ck_assistant_finding_ids check (id > 0 and source_id > 0),
    constraint ck_assistant_finding_stage check (stage >= 1 and observed_count >= 1 and (alerted_stage is null or alerted_stage >= 1)),
    constraint ck_assistant_finding_resolved_at check ((status = 'OPEN' and resolved_at is null) or (status <> 'OPEN' and resolved_at is not null)),
    constraint ck_assistant_finding_chronology check (first_detected_at <= last_seen_at)
);

comment on table operations.assistant_finding is
    '운영 비서 탐지 결과 (종류 · 원천별 한 행)';

comment on column operations.assistant_finding.id is
    '탐지 결과 아이디 (Snowflake)';

comment on column operations.assistant_finding.created_at is
    '생성 시각';

comment on column operations.assistant_finding.updated_at is
    '수정 시각';

comment on column operations.assistant_finding.alerted_stage is
    '마지막으로 알린 단계. null 이면 알림 대기';

comment on column operations.assistant_finding.first_detected_at is
    '이번 회차를 처음 탐지한 로컬 시각';

comment on column operations.assistant_finding.last_seen_at is
    '마지막으로 본 로컬 시각';

comment on column operations.assistant_finding.observed_count is
    '이번 회차에서 이 결과를 본 스캔 수';

comment on column operations.assistant_finding.occurred_at is
    '원천 기준 시각 (예: 결제 승인 시각)';

comment on column operations.assistant_finding.resolved_at is
    '닫은 로컬 시각 (RESOLVED · EXPIRED). OPEN 이면 null';

comment on column operations.assistant_finding.severity is
    '심각도';

comment on column operations.assistant_finding.source_id is
    '원천 아이디 (종류별 외부 FK: 미출고는 order-service orders.id)';

comment on column operations.assistant_finding.stage is
    '원천 규칙이 정한 단계 (1 이상)';

comment on column operations.assistant_finding.status is
    '처리 상태 (OPEN · RESOLVED · EXPIRED)';

comment on column operations.assistant_finding.type is
    '탐지 종류 (예: OVERDUE_FULFILLMENT). CHECK 없음';

comment on column operations.assistant_finding.version is
    '낙관적 락 버전';

create table operations.assistant_finding_scan (
    type varchar(48) not null,
    created_at timestamp(6) with time zone not null,
    updated_at timestamp(6) with time zone not null,
    incomplete_reason varchar(32),
    last_alert_at timestamp(6) with time zone,
    last_complete_scan_at timestamp(6) with time zone,
    last_scan_at timestamp(6) with time zone not null,
    version bigint not null,
    primary key (type),
    constraint ck_assistant_finding_scan_state check ((incomplete_reason is null and last_complete_scan_at is not null and last_complete_scan_at = last_scan_at) or (incomplete_reason is not null and (last_complete_scan_at is null or last_complete_scan_at < last_scan_at)))
);

comment on table operations.assistant_finding_scan is
    '운영 비서 탐지 종류별 스캔 상태 (종류마다 한 행)';

comment on column operations.assistant_finding_scan.type is
    '탐지 종류. CHECK 없음';

comment on column operations.assistant_finding_scan.created_at is
    '생성 시각';

comment on column operations.assistant_finding_scan.updated_at is
    '수정 시각';

comment on column operations.assistant_finding_scan.incomplete_reason is
    '마지막 스캔이 완전하지 않았던 사유 코드. 완전했으면 null';

comment on column operations.assistant_finding_scan.last_alert_at is
    '이 종류로 마지막 알림을 저장한 로컬 시각';

comment on column operations.assistant_finding_scan.last_complete_scan_at is
    '마지막 완전 스캔의 관측 시작 시각. 아직 없으면 null';

comment on column operations.assistant_finding_scan.last_scan_at is
    '마지막으로 반영한 스캔(원천 실패 포함)의 관측 시작 시각. 다음 스캔은 이보다 뒤여야 한다';

comment on column operations.assistant_finding_scan.version is
    '낙관적 락 버전';

create index idx_assistant_finding_status_type_id
   on operations.assistant_finding (status, type, id);

commit;
