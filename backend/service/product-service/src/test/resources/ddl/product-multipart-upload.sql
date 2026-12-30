-- #1820 상품 서비스 멀티파트 격리 업로드. 환경별 product 스키마에 배포 전 적용.
BEGIN;

    create table product.multipart_upload_quota (
        id integer not null,
        primary key (id),
        constraint ck_multipart_upload_quota_id check (id = 1)
    );

    comment on column product.multipart_upload_quota.id is
        '격리 버킷 quota 예약을 직렬화하는 DB별 단일 행';

    create table product.multipart_upload_session (
        id uuid not null,
        approved_etag varchar(256),
        approved_sha256 varchar(64),
        approved_version_id varchar(1024),
        cleanup_target varchar(16) check ((cleanup_target in ('CREATING','UPLOADING','COMPLETING','CANCELING','UPLOADED','CANCELED','EXPIRED'))),
        completion_attempted boolean not null,
        content_length bigint not null,
        content_type varchar(32) not null,
        expires_at timestamp(6) with time zone not null,
        idempotency_key uuid not null,
        lease_token uuid,
        lease_until timestamp(6) with time zone,
        owner_id bigint not null,
        part_size bigint not null,
        pinned_parts varchar(6144) not null,
        quarantine_released_at timestamp(6) with time zone,
        scan_finalized_at timestamp(6) with time zone,
        scan_request_event_id uuid,
        scan_result_fingerprint varchar(128),
        scan_status varchar(16) check ((scan_status in ('READY','REJECTED'))),
        source_etag varchar(1024),
        source_version_id uuid,
        status varchar(16) not null check ((status in ('CREATING','UPLOADING','COMPLETING','CANCELING','UPLOADED','CANCELED','EXPIRED'))),
        upload_id varchar(1024),
        versioned_source_required boolean default false not null,
        primary key (id),
        constraint uk_multipart_upload_session_owner_id_idempotency_key unique (owner_id, idempotency_key)
    );

    comment on column product.multipart_upload_session.id is
        '업로드 세션 ID';

    comment on column product.multipart_upload_session.approved_etag is
        '비공개 승인본을 검증할 때의 ETag';

    comment on column product.multipart_upload_session.approved_sha256 is
        '비공개 승인본의 검증된 전체 SHA-256';

    comment on column product.multipart_upload_session.approved_version_id is
        '비공개 승인본을 검증할 때의 스토리지 버전 ID';

    comment on column product.multipart_upload_session.cleanup_target is
        '정리 성공 시 전이할 상태';

    comment on column product.multipart_upload_session.completion_attempted is
        '저장소 조립 호출이 시작됐는지 여부';

    comment on column product.multipart_upload_session.content_length is
        '파일 예약 크기(바이트)';

    comment on column product.multipart_upload_session.content_type is
        '세션 생성 시 선언한 MIME';

    comment on column product.multipart_upload_session.expires_at is
        '세션 만료 시각';

    comment on column product.multipart_upload_session.idempotency_key is
        '소유자별 세션 생성 멱등 키';

    comment on column product.multipart_upload_session.lease_token is
        '원격 작업 lease 토큰';

    comment on column product.multipart_upload_session.lease_until is
        '원격 작업 lease 만료 시각';

    comment on column product.multipart_upload_session.owner_id is
        '업로드 소유자 회원 ID (외부 FK: auth-service member.id)';

    comment on column product.multipart_upload_session.part_size is
        '마지막 조각을 제외한 업로드 조각 크기(바이트)';

    comment on column product.multipart_upload_session.pinned_parts is
        '조각별 고정 SHA-256 체크섬과 주소 발급 횟수';

    comment on column product.multipart_upload_session.quarantine_released_at is
        '격리 원본이 사라진 것이 확인된 시각';

    comment on column product.multipart_upload_session.scan_finalized_at is
        '검사 결과 확정 시각';

    comment on column product.multipart_upload_session.scan_request_event_id is
        '업로드 조립 트랜잭션과 함께 저장된 검사 요청 이벤트 ID';

    comment on column product.multipart_upload_session.scan_result_fingerprint is
        '동일한 검사 결과 재전달과 충돌을 구분하는 값';

    comment on column product.multipart_upload_session.scan_status is
        '비공개 승인본 검증 또는 격리 거부 결과';

    comment on column product.multipart_upload_session.source_etag is
        '조립 응답에서 확인한 격리 원본 ETag';

    comment on column product.multipart_upload_session.source_version_id is
        '조립 응답에서 확인한 격리 원본 스토리지 버전 ID';

    comment on column product.multipart_upload_session.status is
        '업로드 상태';

    comment on column product.multipart_upload_session.upload_id is
        '격리 저장소 multipart 업로드 ID';

    comment on column product.multipart_upload_session.versioned_source_required is
        '원본 스토리지 버전의 고정이 필요한 세션 여부';

    create index idx_multipart_upload_session_status_expires_at
       on product.multipart_upload_session (status, expires_at);

    create index idx_multipart_upload_session_status_scan_status_release_final
       on product.multipart_upload_session (status, scan_status, quarantine_released_at, scan_finalized_at);

INSERT INTO product.multipart_upload_quota (id) VALUES (1);

COMMIT;
