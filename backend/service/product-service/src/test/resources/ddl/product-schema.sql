
    create schema product;

    create table product.category (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        display_order integer not null,
        name varchar(50) not null,
        parent_id bigint,
        visible boolean not null,
        primary key (id)
    );

    comment on table product.category is
        '상품 카테고리 (계층)';

    comment on column product.category.id is
        '카테고리 아이디 (Snowflake)';

    comment on column product.category.created_at is
        '생성 시각';

    comment on column product.category.updated_at is
        '수정 시각';

    comment on column product.category.display_order is
        '같은 상위 안의 노출 순서 (오름차순)';

    comment on column product.category.name is
        '카테고리명';

    comment on column product.category.parent_id is
        '상위 카테고리 아이디 (FK: category.id). 최상위면 null';

    comment on column product.category.visible is
        '스토어프론트 노출 여부';

    create table product.display_item (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        alt_text varchar(200),
        caption varchar(200),
        display_order integer not null,
        item_type varchar(20) not null check ((item_type in ('MEDIA','PRODUCT','LOOK'))),
        look_id bigint,
        media_type varchar(20) check ((media_type in ('IMAGE','VIDEO'))),
        mobile_poster_url varchar(500),
        mobile_url varchar(500),
        pc_poster_url varchar(500),
        pc_url varchar(500),
        product_id bigint,
        section_id bigint not null,
        primary key (id),
        constraint uk_display_item_section_id_display_order unique (section_id, display_order),
        constraint ck_display_item_media_fields check (item_type <> 'MEDIA' or (media_type is not null and pc_url is not null and product_id is null and look_id is null)),
        constraint ck_display_item_product_fields check (item_type <> 'PRODUCT' or (product_id is not null and media_type is null and pc_url is null and mobile_url is null and pc_poster_url is null and mobile_poster_url is null and alt_text is null and look_id is null)),
        constraint ck_display_item_look_fields check (item_type <> 'LOOK' or (look_id is not null and look_id > 0 and product_id is null and media_type is null and pc_url is null and mobile_url is null and pc_poster_url is null and mobile_poster_url is null and alt_text is null)),
        constraint ck_display_item_video_poster check (media_type is null or (media_type = 'VIDEO' and pc_poster_url is not null) or (media_type = 'IMAGE' and pc_poster_url is null and mobile_poster_url is null)),
        constraint ck_display_item_display_order_non_negative check (display_order >= 0)
    );

    comment on table product.display_item is
        '메인 전시 아이템 (미디어 · 상품 또는 룩 참조)';

    comment on column product.display_item.id is
        '전시 아이템 아이디 (Snowflake). 섹션 수정마다 새로 발급한다';

    comment on column product.display_item.created_at is
        '생성 시각';

    comment on column product.display_item.updated_at is
        '수정 시각';

    comment on column product.display_item.alt_text is
        '미디어 대체 텍스트';

    comment on column product.display_item.caption is
        '아이템 설명 문구';

    comment on column product.display_item.display_order is
        '섹션 안의 순서 (0 부터, 오름차순)';

    comment on column product.display_item.item_type is
        '아이템 유형 (MEDIA · PRODUCT · LOOK)';

    comment on column product.display_item.look_id is
        '룩 아이디 (FK: look.id). 룩 아이템만';

    comment on column product.display_item.media_type is
        '미디어 종류 (IMAGE · VIDEO). 미디어 아이템만';

    comment on column product.display_item.mobile_poster_url is
        '영상 포스터 (모바일). 없으면 PC 포스터를 쓴다';

    comment on column product.display_item.mobile_url is
        '모바일 미디어 주소. 없으면 PC 주소를 쓴다';

    comment on column product.display_item.pc_poster_url is
        '영상 포스터 (PC). 영상이면 필수';

    comment on column product.display_item.pc_url is
        'PC 미디어 주소. 미디어 아이템만';

    comment on column product.display_item.product_id is
        '상품 아이디 (FK: product.id). 상품 아이템만';

    comment on column product.display_item.section_id is
        '전시 섹션 아이디 (FK: display_section.id)';

    create table product.display_section (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        body text,
        display_order integer not null,
        end_at timestamp(6) with time zone,
        link_label varchar(50),
        link_url varchar(500),
        section_type varchar(20) not null check ((section_type in ('HERO','PRODUCT_PICK','STORY','LOOK','DETAIL'))),
        start_at timestamp(6) with time zone,
        subtitle varchar(200),
        title varchar(200),
        visible boolean not null,
        primary key (id),
        constraint ck_display_section_period check (end_at is null or start_at is null or end_at > start_at),
        constraint ck_display_section_body_length check (body is null or char_length(body) <= 2000),
        constraint ck_display_section_display_order_non_negative check (display_order >= 0)
    );

    comment on table product.display_section is
        '메인 전시 섹션';

    comment on column product.display_section.id is
        '전시 섹션 아이디 (Snowflake)';

    comment on column product.display_section.created_at is
        '생성 시각';

    comment on column product.display_section.updated_at is
        '수정 시각';

    comment on column product.display_section.body is
        '본문 (개행 허용, 2000자 이하)';

    comment on column product.display_section.display_order is
        '메인 화면 안의 노출 순서 (오름차순, 같으면 아이디 오름차순)';

    comment on column product.display_section.end_at is
        '노출 종료 시각 (제외). null 이면 제한 없음';

    comment on column product.display_section.link_label is
        '이동 버튼 문구';

    comment on column product.display_section.link_url is
        '이동 주소 — 슬래시로 시작하는 상대 경로 또는 https';

    comment on column product.display_section.section_type is
        '섹션 유형 (HERO · PRODUCT_PICK · STORY · LOOK · DETAIL)';

    comment on column product.display_section.start_at is
        '노출 시작 시각 (포함). null 이면 제한 없음';

    comment on column product.display_section.subtitle is
        '부제목';

    comment on column product.display_section.title is
        '제목';

    comment on column product.display_section.visible is
        '고객 메인 노출 여부';

    create table product.look (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        description text,
        display_order integer not null,
        image_alt_text varchar(200),
        image_height integer,
        image_url varchar(500) not null,
        image_width integer,
        title varchar(100) not null,
        visible boolean not null,
        primary key (id),
        constraint ck_look_description_length check (description is null or char_length(description) <= 1000),
        constraint ck_look_display_order_non_negative check (display_order >= 0)
    );

    comment on table product.look is
        '룩 (Shop the Look)';

    comment on column product.look.id is
        '룩 아이디 (Snowflake)';

    comment on column product.look.created_at is
        '생성 시각';

    comment on column product.look.updated_at is
        '수정 시각';

    comment on column product.look.description is
        '설명 (평문, 개행 허용, 1000자 이하)';

    comment on column product.look.display_order is
        '룩 목록 안의 노출 순서 (오름차순, 같으면 아이디 오름차순)';

    comment on column product.look.image_alt_text is
        '대표 이미지 대체 텍스트';

    comment on column product.look.image_height is
        '대표 이미지 원본 세로 px. 모르면 null';

    comment on column product.look.image_url is
        '대표 이미지 주소 — 스토어 미디어 저장소의 공개 주소 아래';

    comment on column product.look.image_width is
        '대표 이미지 원본 가로 px. 모르면 null';

    comment on column product.look.title is
        '제목 (평문)';

    comment on column product.look.visible is
        '고객 노출 여부';

    create table product.look_item (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        display_order integer not null,
        look_id bigint not null,
        product_id bigint not null,
        primary key (id),
        constraint uk_look_item_look_id_display_order unique (look_id, display_order),
        constraint uk_look_item_look_id_product_id unique (look_id, product_id),
        constraint ck_look_item_display_order_non_negative check (display_order >= 0)
    );

    comment on table product.look_item is
        '룩 구성 상품';

    comment on column product.look_item.id is
        '룩 아이템 아이디 (Snowflake). 룩 수정마다 새로 발급한다';

    comment on column product.look_item.created_at is
        '생성 시각';

    comment on column product.look_item.updated_at is
        '수정 시각';

    comment on column product.look_item.display_order is
        '룩 안의 순서 (0 부터, 오름차순)';

    comment on column product.look_item.look_id is
        '룩 아이디 (FK: look.id)';

    comment on column product.look_item.product_id is
        '상품 아이디 (FK: product.id)';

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

    create table product.outbox (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        aggregate_id varchar(100) not null,
        aggregate_type varchar(50) not null,
        available_at timestamp(6) with time zone not null,
        event_type varchar(100) not null,
        last_error_code varchar(100),
        payload text not null,
        publish_attempts integer not null,
        published_at timestamp(6) with time zone,
        schema_version integer not null,
        version bigint not null,
        primary key (id)
    );

    comment on table product.outbox is
        '이벤트 발행 대기열 (transactional outbox)';

    comment on column product.outbox.id is
        'outbox 행 아이디 (Snowflake — 시간순, 같은 키의 발행 순서)';

    comment on column product.outbox.created_at is
        '생성 시각';

    comment on column product.outbox.updated_at is
        '수정 시각';

    comment on column product.outbox.aggregate_id is
        '집합 아이디 — Kafka 키(같은 키는 같은 파티션 · 순서)';

    comment on column product.outbox.aggregate_type is
        '집합 종류 (예: restock-alert)';

    comment on column product.outbox.available_at is
        '이 시각부터 보낸다 — 예약 · 재시도 백오프 같은 지연 발행';

    comment on column product.outbox.event_type is
        '이벤트 종류 — 토픽 끝 토막 (예: marketing-trigger)';

    comment on column product.outbox.last_error_code is
        '마지막 발행 실패 코드 (예외 타입 · Kafka 오류 코드만, 메시지 원문 없음)';

    comment on column product.outbox.payload is
        '이벤트 봉투 JSON (개인정보 원문 없음)';

    comment on column product.outbox.publish_attempts is
        '실패한 발행 시도 수';

    comment on column product.outbox.published_at is
        'Kafka 에 보낸 시각. 아직이면 null';

    comment on column product.outbox.schema_version is
        '페이로드 계약 버전 (1부터)';

    comment on column product.outbox.version is
        '낙관적 락 버전 — 발행 표시 · 실패 기록이 올린다';

    create table product.page_document (
        id bigint not null,
        latest_version integer not null,
        slug varchar(80) not null,
        primary key (id),
        constraint uk_page_document_slug unique (slug),
        constraint ck_page_document_latest_version check (latest_version > 0)
    );

    comment on table product.page_document is
        '페이지 문서 초안 루트';

    comment on column product.page_document.id is
        '페이지 아이디 (Snowflake)';

    comment on column product.page_document.latest_version is
        '최신 문서 버전 번호';

    comment on column product.page_document.slug is
        '생성 뒤 고정되는 페이지 slug';

    create table product.page_document_asset (
        asset_id uuid not null,
        content_length bigint not null,
        content_type varchar(20) not null,
        created_at timestamp(6) with time zone not null,
        media_type varchar(16) not null check ((media_type in ('IMAGE'))),
        object_key varchar(200) not null,
        page_id bigint not null,
        upload_key uuid not null,
        uploaded_by bigint not null,
        primary key (asset_id),
        constraint uk_page_document_asset_upload_key unique (upload_key),
        constraint uk_page_document_asset_object_key unique (object_key),
        constraint ck_page_document_asset_positive check (uploaded_by > 0 and page_id > 0),
        constraint ck_page_document_asset_content_type check (content_type in ('image/jpeg','image/png','image/webp')),
        constraint ck_page_document_asset_content_length check (content_length between 1 and 10485760)
    );

    comment on table product.page_document_asset is
        '페이지가 소유한 비공개 이미지 자산 (불변)';

    comment on column product.page_document_asset.asset_id is
        '자산 아이디 (확정 시 서버 발급, 문서 이미지 블록의 assetId)';

    comment on column product.page_document_asset.content_length is
        '확정한 객체 크기 (바이트, 최대 10 MiB)';

    comment on column product.page_document_asset.content_type is
        '확정한 콘텐츠 타입 (image/jpeg · image/png · image/webp)';

    comment on column product.page_document_asset.created_at is
        '확정 시각 (UTC)';

    comment on column product.page_document_asset.media_type is
        '자산 미디어 종류';

    comment on column product.page_document_asset.object_key is
        '비공개 저장소 객체 키 (자산 아이디로 유추할 수 없다)';

    comment on column product.page_document_asset.page_id is
        '소유 페이지 아이디 (FK: page_document.id)';

    comment on column product.page_document_asset.upload_key is
        '확정한 업로드 키 — 같은 키 재확정이 같은 자산을 돌려준다';

    comment on column product.page_document_asset.uploaded_by is
        '업로드 관리자 아이디 (외부 FK: auth.member.id)';

    create table product.page_document_publication (
        page_id bigint not null,
        version_number integer not null,
        published_at timestamp(6) with time zone not null,
        published_by bigint not null,
        primary key (page_id, version_number),
        constraint ck_page_document_publication_positive check (version_number > 0 and published_by > 0)
    );

    comment on table product.page_document_publication is
        '페이지 문서 버전별 최초 게시 이력';

    comment on column product.page_document_publication.page_id is
        '페이지 아이디 (FK: page_document_version.page_id, version_number와 복합)';

    comment on column product.page_document_publication.version_number is
        '게시한 문서 버전 (FK: page_document_version.version_number, page_id와 복합)';

    comment on column product.page_document_publication.published_at is
        '최초 게시 시각 (UTC)';

    comment on column product.page_document_publication.published_by is
        '최초 게시 관리자 아이디 (외부 FK: auth.member.id)';

    create table product.page_document_version (
        page_id bigint not null,
        version_number integer not null,
        authored_by bigint not null,
        created_at timestamp(6) with time zone not null,
        document_json text not null,
        schema_version integer not null,
        title varchar(100) not null,
        primary key (page_id, version_number),
        constraint ck_page_document_version_positive check (version_number > 0 and schema_version > 0 and authored_by > 0),
        constraint ck_page_document_version_payload_size check (octet_length(document_json) between 1 and 65536)
    );

    comment on table product.page_document_version is
        '페이지별 불변 문서 버전';

    comment on column product.page_document_version.page_id is
        '페이지 아이디 (FK: page_document.id)';

    comment on column product.page_document_version.version_number is
        '페이지 안 문서 버전 번호';

    comment on column product.page_document_version.authored_by is
        '작성 관리자 아이디 (외부 FK: auth.member.id)';

    comment on column product.page_document_version.created_at is
        '작성 시각 (UTC)';

    comment on column product.page_document_version.document_json is
        '검증한 JSON 문서 원문 (UTF-8 최대 64 KiB)';

    comment on column product.page_document_version.schema_version is
        'JSON 문서 스키마 버전';

    comment on column product.page_document_version.title is
        '해당 버전의 페이지 제목 (평문)';

    create table product.page_document_version_asset (
        asset_id uuid not null,
        page_id bigint not null,
        version_number integer not null,
        primary key (asset_id, page_id, version_number),
        constraint ck_page_document_version_asset_positive check (page_id > 0 and version_number > 0)
    );

    comment on table product.page_document_version_asset is
        '페이지 문서 버전이 참조한 이미지 자산 (불변)';

    comment on column product.page_document_version_asset.asset_id is
        '참조한 자산 아이디 (FK: page_document_asset.asset_id)';

    comment on column product.page_document_version_asset.page_id is
        '페이지 아이디 (FK: page_document_version.page_id, version_number와 복합)';

    comment on column product.page_document_version_asset.version_number is
        '참조한 문서 버전 (FK: page_document_version.version_number, page_id와 복합)';

    create table product.processed_event (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        consumer_group varchar(200) not null,
        event_id uuid not null,
        event_type varchar(100) not null,
        processed_at timestamp(6) with time zone not null,
        primary key (id),
        constraint uk_processed_event_consumer_group_event_id unique (consumer_group, event_id)
    );

    comment on table product.processed_event is
        '처리한 이벤트 기록 (멱등 컨슈머 inbox)';

    comment on column product.processed_event.id is
        '처리 기록 아이디 (Snowflake)';

    comment on column product.processed_event.created_at is
        '생성 시각';

    comment on column product.processed_event.updated_at is
        '수정 시각';

    comment on column product.processed_event.consumer_group is
        '컨슈머 그룹 (예: commerce-foundry.prod.product.order-stock-release)';

    comment on column product.processed_event.event_id is
        '이벤트 아이디 (봉투 eventId)';

    comment on column product.processed_event.event_type is
        '이벤트 종류 (예: order-expired)';

    comment on column product.processed_event.processed_at is
        '처리 시각 — 보존 기간 정리 기준';

    create table product.product (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        category_id bigint not null,
        created_by_member_id bigint,
        custom_order boolean not null,
        custom_order_lead_time_days integer,
        custom_order_notice varchar(500),
        deleted_at timestamp(6) with time zone,
        description_html text,
        description_html_en text,
        expected_ship_date date,
        list_price_amount bigint,
        list_price_currency varchar(3) check ((list_price_currency in ('KRW','USD'))),
        max_quantity_per_order integer,
        name varchar(100) not null,
        name_en varchar(100),
        preorder boolean not null,
        sale_price_amount bigint not null,
        sale_price_currency varchar(3) not null check ((sale_price_currency in ('KRW','USD'))),
        sale_status varchar(20) not null check ((sale_status in ('ON_SALE','STOP_SELLING'))),
        summary varchar(200),
        summary_en varchar(200),
        version bigint not null,
        visible boolean not null,
        primary key (id),
        constraint ck_product_sale_price_non_negative check (sale_price_amount >= 0),
        constraint ck_product_list_price_pair check ((list_price_amount is null and list_price_currency is null) or (list_price_amount is not null and list_price_currency is not null)),
        constraint ck_product_list_price_currency check (list_price_currency is null or list_price_currency = sale_price_currency),
        constraint ck_product_list_price_non_negative check (list_price_amount is null or list_price_amount >= 0),
        constraint ck_product_expected_ship_date_preorder check (preorder = true or expected_ship_date is null),
        constraint ck_product_deleted_hidden check (deleted_at is null or (visible = false and sale_status = 'STOP_SELLING'))
    );

    comment on table product.product is
        '상품';

    comment on column product.product.id is
        '상품 아이디 (Snowflake)';

    comment on column product.product.created_at is
        '생성 시각';

    comment on column product.product.updated_at is
        '수정 시각';

    comment on column product.product.category_id is
        '대표 카테고리 아이디 (FK: category.id). 상세 경로 표시용, 진열 카테고리(product_category)에도 반드시 포함';

    comment on column product.product.created_by_member_id is
        '등록한 어드민 (외부 FK: auth-service member.id). 이관 · 시드면 null';

    comment on column product.product.custom_order is
        '맞춤 제작 상품 여부';

    comment on column product.product.custom_order_lead_time_days is
        '맞춤 제작 소요일';

    comment on column product.product.custom_order_notice is
        '맞춤 제작 안내 문구';

    comment on column product.product.deleted_at is
        '삭제 시각 (soft delete). null 이면 삭제되지 않은 상품. 삭제되면 숨김 · 판매 종료로 고정된다(ck_product_deleted_hidden)';

    comment on column product.product.description_html is
        '상세 설명 HTML. 표시 전 sanitize 대상';

    comment on column product.product.description_html_en is
        '영문 상세 설명 HTML. 없으면 기본 설명 사용, 표시 전 sanitize 대상';

    comment on column product.product.expected_ship_date is
        '발송 예정일 (순차 발송 시작일). 프리오더 상품만 갖는다. 프리오더인데 null 이면 발송일 추후 안내';

    comment on column product.product.list_price_amount is
        '정가 (할인 전, 최소 화폐 단위). null 이면 할인 표시 없음';

    comment on column product.product.list_price_currency is
        '정가 통화';

    comment on column product.product.max_quantity_per_order is
        '1회 주문 최대 수량. null 이면 제한 없음';

    comment on column product.product.name is
        '상품명';

    comment on column product.product.name_en is
        '영문 상품명. 없으면 기본 상품명 사용';

    comment on column product.product.preorder is
        '프리오더(예약 판매) 상품 여부. 판매 가능 판정 · 재고는 일반 상품과 같다';

    comment on column product.product.sale_price_amount is
        '기본 판매가 (최소 화폐 단위). SKU 추가금의 기준이자 목록 최저가';

    comment on column product.product.sale_price_currency is
        '기본 판매가 통화';

    comment on column product.product.sale_status is
        '판매 상태 (ON_SALE / STOP_SELLING). 품절은 저장하지 않는다 — 재고에서 유도';

    comment on column product.product.summary is
        '한 줄 요약';

    comment on column product.product.summary_en is
        '영문 한 줄 요약. 없으면 기본 요약 사용';

    comment on column product.product.version is
        '낙관적 락 버전';

    comment on column product.product.visible is
        '스토어프론트 노출 여부. false 면 상세 404 · 목록 제외';

    create table product.product_category (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        category_id bigint not null,
        display_order integer not null,
        product_id bigint not null,
        primary key (id),
        constraint uk_product_category_product_id_category_id unique (product_id, category_id)
    );

    comment on table product.product_category is
        '상품 진열 카테고리 (다중)';

    comment on column product.product_category.id is
        '상품 진열 카테고리 아이디 (Snowflake)';

    comment on column product.product_category.created_at is
        '생성 시각';

    comment on column product.product_category.updated_at is
        '수정 시각';

    comment on column product.product_category.category_id is
        '진열 카테고리 아이디 (FK: category.id)';

    comment on column product.product_category.display_order is
        '카테고리 안의 진열 순서 (오름차순). 어드민 수동 정렬용';

    comment on column product.product_category.product_id is
        '상품 아이디 (FK: product.id)';

    create table product.product_content_block (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        block_type varchar(20) not null check ((block_type in ('CRAFT','MATERIAL','FIT'))),
        body_html text,
        body_html_en text,
        display_order integer not null,
        fit_model_height_cm integer,
        fit_note varchar(200),
        fit_note_en varchar(200),
        fit_worn_size varchar(20),
        product_id bigint not null,
        title varchar(60) not null,
        title_en varchar(60),
        primary key (id),
        constraint uk_product_content_block_product_id_display_order unique (product_id, display_order),
        constraint ck_product_content_block_display_order_positive check (display_order >= 1),
        constraint ck_product_content_block_fit_fields check ((block_type = 'FIT' and fit_model_height_cm is not null and fit_worn_size is not null) or (block_type <> 'FIT' and fit_model_height_cm is null and fit_worn_size is null and fit_note is null and fit_note_en is null)),
        constraint ck_product_content_block_fit_model_height_range check (fit_model_height_cm is null or fit_model_height_cm between 100 and 250)
    );

    comment on table product.product_content_block is
        '상품 상세 콘텐츠 블록 (제작 공정 · 소재 · 착용 정보)';

    comment on column product.product_content_block.id is
        '콘텐츠 블록 아이디 (Snowflake). 교체마다 새로 발급한다';

    comment on column product.product_content_block.created_at is
        '생성 시각';

    comment on column product.product_content_block.updated_at is
        '수정 시각';

    comment on column product.product_content_block.block_type is
        '블록 유형 (CRAFT 제작 공정 / MATERIAL 소재 / FIT 착용 정보)';

    comment on column product.product_content_block.body_html is
        '정제한 본문 HTML';

    comment on column product.product_content_block.body_html_en is
        '정제한 영문 본문 HTML. 없으면 고객 영문 요청에 기본 본문 사용';

    comment on column product.product_content_block.display_order is
        '상품 안의 노출 순서 (1 부터, 오름차순)';

    comment on column product.product_content_block.fit_model_height_cm is
        'FIT 모델 키 (cm, 100~250). FIT 이 아니면 null';

    comment on column product.product_content_block.fit_note is
        'FIT 착용 메모';

    comment on column product.product_content_block.fit_note_en is
        'FIT 영문 착용 메모. 없으면 고객 영문 요청에 기본 메모 사용';

    comment on column product.product_content_block.fit_worn_size is
        'FIT 모델 착용 사이즈 표시 문자열 (옵션 아이디가 아니다). FIT 이 아니면 null';

    comment on column product.product_content_block.product_id is
        '상품 아이디 (FK: product.id)';

    comment on column product.product_content_block.title is
        '제목';

    comment on column product.product_content_block.title_en is
        '영문 제목. 없으면 고객 영문 요청에 기본 제목 사용';

    create table product.product_content_block_image (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        block_id bigint not null,
        display_order integer not null,
        image_id bigint not null,
        primary key (id),
        constraint uk_product_content_block_image_block_id_display_order unique (block_id, display_order),
        constraint uk_product_content_block_image_block_id_image_id unique (block_id, image_id),
        constraint ck_product_content_block_image_display_order_positive check (display_order >= 1)
    );

    comment on table product.product_content_block_image is
        '콘텐츠 블록 이미지 참조 (상품 갤러리 이미지)';

    comment on column product.product_content_block_image.id is
        '블록 이미지 참조 아이디 (Snowflake). 블록 교체마다 새로 발급한다';

    comment on column product.product_content_block_image.created_at is
        '생성 시각';

    comment on column product.product_content_block_image.updated_at is
        '수정 시각';

    comment on column product.product_content_block_image.block_id is
        '콘텐츠 블록 아이디 (FK: product_content_block.id)';

    comment on column product.product_content_block_image.display_order is
        '블록 안의 이미지 순서 (1 부터, 오름차순)';

    comment on column product.product_content_block_image.image_id is
        '상품 갤러리 이미지 아이디 (FK: product_image.id)';

    create table product.product_custom_order_field (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        display_order integer not null,
        field_key varchar(30) not null,
        help_text varchar(200),
        input_type varchar(20) not null check ((input_type in ('NUMBER','TEXT'))),
        label varchar(50) not null,
        max_value numeric(10,2),
        min_value numeric(10,2),
        product_id bigint not null,
        required boolean not null,
        step_value numeric(10,2),
        unit varchar(10),
        primary key (id),
        constraint uk_product_custom_order_field_product_id_field_key unique (product_id, field_key)
    );

    comment on table product.product_custom_order_field is
        '맞춤 제작 입력 항목 (치수 등)';

    comment on column product.product_custom_order_field.id is
        '입력 항목 아이디 (Snowflake)';

    comment on column product.product_custom_order_field.created_at is
        '생성 시각';

    comment on column product.product_custom_order_field.updated_at is
        '수정 시각';

    comment on column product.product_custom_order_field.display_order is
        '노출 순서';

    comment on column product.product_custom_order_field.field_key is
        '입력 항목 키 (chest, memo). 주문 항목 스냅숏과 검증 오류 field 이름에 쓴다';

    comment on column product.product_custom_order_field.help_text is
        '도움말';

    comment on column product.product_custom_order_field.input_type is
        '입력 유형 (NUMBER / TEXT)';

    comment on column product.product_custom_order_field.label is
        '표시 이름';

    comment on column product.product_custom_order_field.max_value is
        'NUMBER 최대값 / TEXT 최대 글자 수';

    comment on column product.product_custom_order_field.min_value is
        'NUMBER 최소값';

    comment on column product.product_custom_order_field.product_id is
        '상품 아이디 (FK: product.id)';

    comment on column product.product_custom_order_field.required is
        '필수 입력 여부';

    comment on column product.product_custom_order_field.step_value is
        'NUMBER 증분 (0.5 등)';

    comment on column product.product_custom_order_field.unit is
        '단위 (cm)';

    create table product.product_draft (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        applied_at timestamp(6) with time zone,
        applied_by_member_id bigint,
        applied_product_id bigint,
        apply_request_hash varchar(64),
        expires_at timestamp(6) with time zone not null,
        failure_code varchar(64),
        generation_no integer default 0 not null,
        generation_requested_at timestamp(6) with time zone,
        generation_requested_by_member_id bigint,
        input_hash varchar(64),
        input_json text not null,
        job_id bigint,
        rejected_at timestamp(6) with time zone,
        rejected_by_member_id bigint,
        requested_by_member_id bigint not null,
        result_json text,
        status varchar(16) not null check ((status in ('REQUESTED','GENERATING','READY','FAILED','APPLIED','REJECTED','EXPIRED'))),
        version bigint not null,
        primary key (id),
        constraint uk_product_draft_job_id unique (job_id),
        constraint ck_product_draft_rejected check ((status = 'REJECTED') = (rejected_by_member_id is not null and rejected_at is not null)),
        constraint ck_product_draft_input_json_length check (char_length(input_json) <= 32768),
        constraint ck_product_draft_generation_no check (generation_no between 0 and 3),
        constraint ck_product_draft_generation_fields check ((generation_no = 0 and generation_requested_by_member_id is null and generation_requested_at is null and input_hash is null and job_id is null) or (generation_no > 0 and generation_requested_by_member_id is not null and generation_requested_at is not null and input_hash is not null)),
        constraint ck_product_draft_generating_job check (status <> 'GENERATING' or job_id is not null),
        constraint ck_product_draft_ready_result check (status <> 'READY' or result_json is not null),
        constraint ck_product_draft_result_json_length check (char_length(result_json) <= 32768),
        constraint ck_product_draft_applied check ((status = 'APPLIED') = (applied_product_id is not null and applied_by_member_id is not null and applied_at is not null and apply_request_hash is not null))
    );

    comment on table product.product_draft is
        'AI 상품 등록 초안';

    comment on column product.product_draft.id is
        '초안 아이디 (Snowflake)';

    comment on column product.product_draft.created_at is
        '생성 시각';

    comment on column product.product_draft.updated_at is
        '수정 시각';

    comment on column product.product_draft.applied_at is
        '적용 시각. 적용 전에는 null';

    comment on column product.product_draft.applied_by_member_id is
        '적용한 어드민 회원 아이디 (외부 FK: auth-service member.id). 적용 전에는 null';

    comment on column product.product_draft.applied_product_id is
        '적용으로 만든 상품 아이디 (#359 C2). 적용 전에는 null';

    comment on column product.product_draft.apply_request_hash is
        '적용 요청(검토 값) 정규 JSON 의 SHA-256 (소문자 hex 64자) — 같은 값의 재시도는 같은 상품을 돌려준다';

    comment on column product.product_draft.expires_at is
        '보관 만료 시각 — 지나면 적용 · 거절할 수 없다';

    comment on column product.product_draft.failure_code is
        '생성 실패 코드 (operations 결과의 고정 코드). 실패 전에는 null';

    comment on column product.product_draft.generation_no is
        '시작한 AI 생성 회차 (0 = 시작 전, 1~3)';

    comment on column product.product_draft.generation_requested_at is
        '현재 회차 생성을 시작한 시각. 시작 전에는 null';

    comment on column product.product_draft.generation_requested_by_member_id is
        '현재 회차 생성을 시작한 어드민 회원 아이디 (외부 FK: auth-service member.id). 시작 전에는 null';

    comment on column product.product_draft.input_hash is
        '생성 입력 정규 JSON 의 SHA-256 (소문자 hex 64자). 첫 회차를 시작할 때 정하고 재시도는 이 값을 보낸다';

    comment on column product.product_draft.input_json is
        '운영자 입력(사실 · 이미지) JSON — 고객 개인정보 없음, 32768자 이하';

    comment on column product.product_draft.job_id is
        '현재 회차 생성 작업 아이디 (외부 FK: operations-service job.id). 등록 응답 반영 전에는 null';

    comment on column product.product_draft.rejected_at is
        '거절 시각. 거절 전에는 null';

    comment on column product.product_draft.rejected_by_member_id is
        '거절한 어드민 회원 아이디. 거절 전에는 null';

    comment on column product.product_draft.requested_by_member_id is
        '초안을 만든 어드민 회원 아이디 (auth member.id, 서비스 밖 참조)';

    comment on column product.product_draft.result_json is
        'AI 생성 결과 JSON — 32768자 이하, 결과 반영 전에는 null';

    comment on column product.product_draft.status is
        '초안 상태 (REQUESTED / GENERATING / READY / FAILED / APPLIED / REJECTED / EXPIRED). 만료는 읽을 때 expires_at 으로 판정한다';

    comment on column product.product_draft.version is
        '낙관적 락 버전';

    create table product.product_draft_generation_gate (
        id integer not null,
        primary key (id),
        constraint ck_product_draft_generation_gate_singleton check (id = 1)
    );

    comment on table product.product_draft_generation_gate is
        'AI 상품 초안 매장 전체 생성 게이트';

    comment on column product.product_draft_generation_gate.id is
        '단일 게이트 행 (항상 1)';

    create table product.product_image (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        alt_text varchar(200),
        display_order integer not null,
        height integer,
        image_type varchar(20) not null check ((image_type in ('THUMBNAIL','GALLERY','VIDEO'))),
        poster_url varchar(500),
        product_id bigint not null,
        storage_key varchar(500),
        url varchar(500) not null,
        width integer,
        primary key (id),
        constraint uk_product_image_product_id_image_type_display_order unique (product_id, image_type, display_order),
        constraint ck_product_image_thumbnail_display_order check (image_type <> 'THUMBNAIL' or display_order = 0),
        constraint ck_product_image_poster_url check ((image_type = 'VIDEO' and poster_url is not null) or (image_type <> 'VIDEO' and poster_url is null))
    );

    comment on table product.product_image is
        '상품 이미지';

    comment on column product.product_image.id is
        '상품 이미지 아이디 (Snowflake)';

    comment on column product.product_image.created_at is
        '생성 시각';

    comment on column product.product_image.updated_at is
        '수정 시각';

    comment on column product.product_image.alt_text is
        '대체 텍스트';

    comment on column product.product_image.display_order is
        '같은 유형 안의 순서. THUMBNAIL 은 항상 0';

    comment on column product.product_image.height is
        '원본 세로 px. 모르면 null';

    comment on column product.product_image.image_type is
        '이미지 유형 — THUMBNAIL(목록 대표, 상품당 1개) / GALLERY(상세 갤러리) / VIDEO(상세 갤러리 영상)';

    comment on column product.product_image.poster_url is
        '영상 포스터 이미지 URL. VIDEO 면 필수, 그 밖에는 null';

    comment on column product.product_image.product_id is
        '상품 아이디 (FK: product.id)';

    comment on column product.product_image.storage_key is
        '관리되는 상품 이미지 오브젝트 키. 기존 이관 이미지는 null';

    comment on column product.product_image.url is
        '이미지 URL. VIDEO 면 영상 파일 URL';

    comment on column product.product_image.width is
        '원본 가로 px. 모르면 null';

    create table product.product_option_group (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        display_order integer not null,
        name varchar(50) not null,
        name_en varchar(30),
        product_id bigint not null,
        retired_at timestamp(6) with time zone,
        primary key (id),
        constraint uk_product_option_group_product_id_name unique (product_id, name)
    );

    comment on table product.product_option_group is
        '상품 옵션 그룹 (색상·사이즈)';

    comment on column product.product_option_group.id is
        '옵션 그룹 아이디 (Snowflake)';

    comment on column product.product_option_group.created_at is
        '생성 시각';

    comment on column product.product_option_group.updated_at is
        '수정 시각';

    comment on column product.product_option_group.display_order is
        '노출 순서 (오름차순)';

    comment on column product.product_option_group.name is
        '옵션 그룹명';

    comment on column product.product_option_group.name_en is
        '옵션 그룹 영문명. 없으면 한국어 이름으로 표시';

    comment on column product.product_option_group.product_id is
        '상품 아이디 (FK: product.id)';

    comment on column product.product_option_group.retired_at is
        '은퇴 시각. null 이면 사용 중. 은퇴한 그룹은 고객 상세에서 빠지고, 행은 주문 · 장바구니의 옵션명 표시용으로 남는다';

    create table product.product_option_value (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        display_order integer not null,
        name varchar(50) not null,
        name_en varchar(50),
        option_group_id bigint not null,
        product_id bigint not null,
        retired_at timestamp(6) with time zone,
        primary key (id),
        constraint uk_product_option_value_option_group_id_name unique (option_group_id, name)
    );

    comment on table product.product_option_value is
        '상품 옵션 값';

    comment on column product.product_option_value.id is
        '옵션 값 아이디 (Snowflake)';

    comment on column product.product_option_value.created_at is
        '생성 시각';

    comment on column product.product_option_value.updated_at is
        '수정 시각';

    comment on column product.product_option_value.display_order is
        '그룹 안의 노출 순서';

    comment on column product.product_option_value.name is
        '옵션 값명';

    comment on column product.product_option_value.name_en is
        '옵션 값 영문명. 없으면 한국어 이름으로 표시';

    comment on column product.product_option_value.option_group_id is
        '옵션 그룹 아이디 (FK: product_option_group.id)';

    comment on column product.product_option_value.product_id is
        '상품 아이디 (FK: product.id) — 상세를 상품 단위로 한 번에 읽기 위한 비정규화';

    comment on column product.product_option_value.retired_at is
        '은퇴 시각. null 이면 사용 중. 은퇴한 값과 그 값을 쓰는 SKU 는 고객 상세에서 빠지고, 행은 주문 · 장바구니의 옵션명 표시용으로 남는다';

    create table product.product_price (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        list_price_amount bigint,
        list_price_currency varchar(3) check ((list_price_currency in ('KRW','USD'))),
        product_id bigint not null,
        sale_price_amount bigint not null,
        sale_price_currency varchar(3) not null check ((sale_price_currency in ('KRW','USD'))),
        primary key (id),
        constraint uk_product_price_product_id_sale_price_currency unique (product_id, sale_price_currency),
        constraint ck_product_price_ids_positive check (id > 0 and product_id > 0),
        constraint ck_product_price_sale_non_negative check (sale_price_amount >= 0),
        constraint ck_product_price_list_pair check ((list_price_amount is null and list_price_currency is null) or (list_price_amount is not null and list_price_currency is not null)),
        constraint ck_product_price_list_currency check (list_price_currency is null or list_price_currency = sale_price_currency),
        constraint ck_product_price_list_above_sale check (list_price_amount is null or list_price_amount > sale_price_amount)
    );

    comment on table product.product_price is
        '상품 통화별 가격 (기존 읽기·쓰기 미연결)';

    comment on column product.product_price.id is
        '상품 가격 아이디 (Snowflake)';

    comment on column product.product_price.created_at is
        '생성 시각';

    comment on column product.product_price.updated_at is
        '수정 시각';

    comment on column product.product_price.list_price_amount is
        '정가 (최소 화폐 단위). null이면 정가 없음';

    comment on column product.product_price.list_price_currency is
        '정가 통화. 금액과 함께 null 또는 판매가 통화와 동일';

    comment on column product.product_price.product_id is
        '상품 아이디 (FK: product.id)';

    comment on column product.product_price.sale_price_amount is
        '기본 판매가 (최소 화폐 단위, 0 이상)';

    comment on column product.product_price.sale_price_currency is
        '기본 판매가 통화';

    create table product.product_size_cell (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        cell_value numeric(10,2) not null,
        column_id bigint not null,
        row_id bigint not null,
        primary key (id),
        constraint uk_product_size_cell_row_id_column_id unique (row_id, column_id),
        constraint ck_product_size_cell_value_range check (cell_value > 0 and cell_value <= 9999.99)
    );

    comment on table product.product_size_cell is
        '상품 사이즈표 칸';

    comment on column product.product_size_cell.id is
        '사이즈 칸 아이디 (Snowflake)';

    comment on column product.product_size_cell.created_at is
        '생성 시각';

    comment on column product.product_size_cell.updated_at is
        '수정 시각';

    comment on column product.product_size_cell.cell_value is
        '치수 값. 0 초과 9999.99 이하, 소수 둘째 자리. 템플릿 저장 단위 그대로';

    comment on column product.product_size_cell.column_id is
        '템플릿 항목 아이디 (FK: size_chart_template_column.id)';

    comment on column product.product_size_cell.row_id is
        '사이즈 행 아이디 (FK: product_size_row.id)';

    create table product.product_size_chart (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        note varchar(500),
        product_id bigint not null,
        revision bigint default 0 not null,
        template_id bigint not null,
        primary key (id),
        constraint uk_product_size_chart_product_id unique (product_id)
    );

    comment on table product.product_size_chart is
        '상품 사이즈표';

    comment on column product.product_size_chart.id is
        '상품 사이즈표 아이디 (Snowflake)';

    comment on column product.product_size_chart.created_at is
        '생성 시각';

    comment on column product.product_size_chart.updated_at is
        '수정 시각';

    comment on column product.product_size_chart.note is
        '사이즈표 비고. 없으면 null';

    comment on column product.product_size_chart.product_id is
        '상품 아이디 (FK: product.id)';

    comment on column product.product_size_chart.revision is
        '업무 리비전. 최초 0, 전체 교체마다 1 증가';

    comment on column product.product_size_chart.template_id is
        '사이즈표 템플릿 아이디 (FK: size_chart_template.id)';

    create table product.product_size_row (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        display_order integer not null,
        size_chart_id bigint not null,
        size_label varchar(20) not null,
        primary key (id),
        constraint uk_product_size_row_size_chart_id_size_label unique (size_chart_id, size_label),
        constraint uk_product_size_row_size_chart_id_display_order unique (size_chart_id, display_order),
        constraint ck_product_size_row_display_order_non_negative check (display_order >= 0)
    );

    comment on table product.product_size_row is
        '상품 사이즈표 행';

    comment on column product.product_size_row.id is
        '사이즈 행 아이디 (Snowflake)';

    comment on column product.product_size_row.created_at is
        '생성 시각';

    comment on column product.product_size_row.updated_at is
        '수정 시각';

    comment on column product.product_size_row.display_order is
        '사이즈 노출 순서 (같은 표 안에서 유일, 오름차순)';

    comment on column product.product_size_row.size_chart_id is
        '상품 사이즈표 아이디 (FK: product_size_chart.id)';

    comment on column product.product_size_row.size_label is
        '사이즈 이름';

    create table product.reorder_snapshot_state (
        name varchar(20) not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        calculated_at timestamp(6) with time zone not null,
        cover_days integer not null,
        default_lead_time_days integer,
        safety_days integer not null,
        sales_window_days integer not null,
        sku_count integer not null,
        primary key (name),
        constraint ck_reorder_snapshot_state_name check (name = 'DEFAULT'),
        constraint ck_reorder_snapshot_state_settings check (sales_window_days >= 14 and sales_window_days <= 365 and safety_days >= 0 and cover_days >= 1 and sku_count >= 0 and (default_lead_time_days is null or (default_lead_time_days >= 1 and default_lead_time_days <= 365)))
    );

    comment on table product.reorder_snapshot_state is
        '재주문 추천 스냅숏 상태 (단일 행)';

    comment on column product.reorder_snapshot_state.name is
        '상태 행 이름 (DEFAULT 하나)';

    comment on column product.reorder_snapshot_state.created_at is
        '생성 시각';

    comment on column product.reorder_snapshot_state.updated_at is
        '수정 시각';

    comment on column product.reorder_snapshot_state.calculated_at is
        '스냅숏 계산 기준 시각 (엄격 증가)';

    comment on column product.reorder_snapshot_state.cover_days is
        '계산에 쓴 보충 주기(일)';

    comment on column product.reorder_snapshot_state.default_lead_time_days is
        '계산에 쓴 기본 납기(일). 없으면 null';

    comment on column product.reorder_snapshot_state.safety_days is
        '계산에 쓴 안전 일수';

    comment on column product.reorder_snapshot_state.sales_window_days is
        '계산에 쓴 판매 기간(일)';

    comment on column product.reorder_snapshot_state.sku_count is
        '스냅숏 행 수';

    create table product.reorder_suggestion (
        sku_id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        available_quantity bigint not null,
        days_of_cover bigint,
        effective_days integer not null,
        incoming_quantity bigint,
        lead_time_days integer,
        lead_time_source varchar(20) not null check ((lead_time_source in ('SKU','DEFAULT','NONE'))),
        net_sold_quantity bigint not null,
        previous_sold_quantity bigint not null,
        recent_sold_quantity bigint not null,
        recommended_quantity bigint,
        reorder_point_quantity bigint,
        status varchar(30) not null check ((status in ('REORDER_NOW','LEAD_TIME_MISSING','SUFFICIENT','NO_RECENT_SALES'))),
        status_rank integer not null,
        uncertainties varchar(200) not null,
        primary key (sku_id),
        constraint ck_reorder_suggestion_quantities_non_negative check (available_quantity >= 0 and net_sold_quantity >= 0 and recent_sold_quantity >= 0 and previous_sold_quantity >= 0),
        constraint ck_reorder_suggestion_effective_days_range check (effective_days >= 1 and effective_days <= 365),
        constraint ck_reorder_suggestion_lead_time check ((lead_time_source = 'NONE' and lead_time_days is null and recommended_quantity is null and reorder_point_quantity is null) or (lead_time_source <> 'NONE' and lead_time_days is not null and recommended_quantity >= 0 and reorder_point_quantity >= 0))
    );

    comment on table product.reorder_suggestion is
        '재주문 추천 스냅숏 (SKU별, 재계산마다 전체 교체)';

    comment on column product.reorder_suggestion.sku_id is
        'SKU 아이디 (PK · FK: sku.id)';

    comment on column product.reorder_suggestion.created_at is
        '생성 시각';

    comment on column product.reorder_suggestion.updated_at is
        '수정 시각';

    comment on column product.reorder_suggestion.available_quantity is
        '계산 시점 판매 가능 수량 (재고 행 없으면 0)';

    comment on column product.reorder_suggestion.days_of_cover is
        '지금 재고로 버틸 일수. 판매가 없으면 null';

    comment on column product.reorder_suggestion.effective_days is
        '속도 계산 일수 = min(판매 기간, SKU 생성 후 일수), 최소 1';

    comment on column product.reorder_suggestion.incoming_quantity is
        '계산 시점 입고 예정 수량. 모르면 null';

    comment on column product.reorder_suggestion.lead_time_days is
        '계산에 쓴 납기(일). 납기가 없으면 null';

    comment on column product.reorder_suggestion.lead_time_source is
        '납기 출처 (SKU / DEFAULT / NONE)';

    comment on column product.reorder_suggestion.net_sold_quantity is
        '판매 기간 안 결제 확정 수량 − 그 선점의 결제 후 복원 수량';

    comment on column product.reorder_suggestion.previous_sold_quantity is
        '직전 7일(8~14일 전) 순판매 수량 (추세 비교용)';

    comment on column product.reorder_suggestion.recent_sold_quantity is
        '최근 7일 순판매 수량 (추세 비교용)';

    comment on column product.reorder_suggestion.recommended_quantity is
        '추천 주문 수량 (0 이상). 납기가 없으면 null';

    comment on column product.reorder_suggestion.reorder_point_quantity is
        '재주문 시점 수량. 납기가 없으면 null';

    comment on column product.reorder_suggestion.status is
        '추천 상태 (REORDER_NOW / LEAD_TIME_MISSING / SUFFICIENT / NO_RECENT_SALES)';

    comment on column product.reorder_suggestion.status_rank is
        '목록 정렬 순위 (상태 선언 순서, 0 이 가장 급함)';

    comment on column product.reorder_suggestion.uncertainties is
        '불확실성 코드 쉼표 목록 (선언 순서, 없으면 빈 문자열)';

    create table product.restock_alert_subscription (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        member_id bigint not null,
        sku_id bigint not null,
        primary key (id),
        constraint uk_restock_alert_subscription_member_id_sku_id unique (member_id, sku_id)
    );

    comment on table product.restock_alert_subscription is
        '고객 재입고 알림 신청 (회원 × SKU 하나)';

    comment on column product.restock_alert_subscription.id is
        '재입고 알림 신청 아이디 (Snowflake)';

    comment on column product.restock_alert_subscription.created_at is
        '생성 시각';

    comment on column product.restock_alert_subscription.updated_at is
        '수정 시각';

    comment on column product.restock_alert_subscription.member_id is
        '신청한 회원 아이디 (외부 FK: auth-service 회원 id)';

    comment on column product.restock_alert_subscription.sku_id is
        'SKU 아이디 (FK: sku.id)';

    create table product.shedlock (
        name varchar(64) not null,
        lock_until timestamp(6) with time zone not null,
        locked_at timestamp(6) with time zone not null,
        locked_by varchar(255) not null,
        primary key (name)
    );

    comment on table product.shedlock is
        '단일 실행 락 (ShedLock — 메시징 정리)';

    comment on column product.shedlock.name is
        '락 이름';

    comment on column product.shedlock.lock_until is
        '이 시각까지 락을 쥔다';

    comment on column product.shedlock.locked_at is
        '락을 잡은 시각';

    comment on column product.shedlock.locked_by is
        '락을 잡은 인스턴스 (호스트 이름)';

    create table product.size_chart_draft (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        applied_at timestamp(6) with time zone,
        applied_by_member_id bigint,
        apply_hash varchar(64),
        apply_receipt_json text,
        base_chart_id bigint,
        base_chart_revision bigint,
        candidate_hash varchar(64),
        candidate_json text,
        expires_at timestamp(6) with time zone not null,
        idempotency_key uuid not null,
        input_hash varchar(64) not null,
        job_id bigint,
        product_id bigint not null,
        request_hash varchar(64) not null,
        requested_by_member_id bigint not null,
        source_json text not null,
        status varchar(16) not null check ((status in ('REQUESTED','READY','FAILED','CANCELLED','APPLIED'))),
        template_id bigint not null,
        template_json text not null,
        template_revision bigint not null,
        version bigint not null,
        primary key (id),
        constraint uk_size_chart_draft_requested_by_member_id_idempotency_key unique (requested_by_member_id, idempotency_key),
        constraint uk_size_chart_draft_job_id unique (job_id),
        constraint ck_size_chart_draft_base_chart_pair check ((base_chart_id is null and base_chart_revision is null) or (base_chart_id is not null and base_chart_id > 0 and base_chart_revision is not null and base_chart_revision >= 0)),
        constraint ck_size_chart_draft_candidate check ((status in ('READY', 'APPLIED') and job_id is not null and candidate_json is not null and candidate_hash is not null) or (status not in ('READY', 'APPLIED') and candidate_json is null and candidate_hash is null)),
        constraint ck_size_chart_draft_apply_receipt check ((status = 'APPLIED' and apply_hash is not null and apply_receipt_json is not null and applied_by_member_id is not null and applied_at is not null) or (status <> 'APPLIED' and apply_hash is null and apply_receipt_json is null and applied_by_member_id is null and applied_at is null)),
        constraint ck_size_chart_draft_revision check (template_revision >= 0 and version >= 0),
        constraint ck_size_chart_draft_hash_length check (char_length(request_hash) = 64 and char_length(input_hash) = 64 and (candidate_hash is null or char_length(candidate_hash) = 64) and (apply_hash is null or char_length(apply_hash) = 64)),
        constraint ck_size_chart_draft_source_json_length check (char_length(source_json) between 1 and 32768),
        constraint ck_size_chart_draft_template_json_length check (char_length(template_json) between 1 and 32768),
        constraint ck_size_chart_draft_candidate_json_length check (char_length(candidate_json) between 1 and 32768),
        constraint ck_size_chart_draft_apply_receipt_json_length check (char_length(apply_receipt_json) between 1 and 32768)
    );

    comment on table product.size_chart_draft is
        'AI size chart draft and application receipt';

    comment on column product.size_chart_draft.id is
        'Draft ID (Snowflake)';

    comment on column product.size_chart_draft.created_at is
        '생성 시각';

    comment on column product.size_chart_draft.updated_at is
        '수정 시각';

    comment on column product.size_chart_draft.applied_at is
        'Original apply time';

    comment on column product.size_chart_draft.applied_by_member_id is
        'Applying admin ID (external FK: auth.member.id)';

    comment on column product.size_chart_draft.apply_hash is
        'Canonical apply request SHA-256 lowercase hex';

    comment on column product.size_chart_draft.apply_receipt_json is
        'Sanitized original apply response, at most 32768 characters';

    comment on column product.size_chart_draft.base_chart_id is
        'Captured chart ID (FK: product_size_chart.id), absent with revision';

    comment on column product.size_chart_draft.base_chart_revision is
        'Captured chart revision, absent with ID';

    comment on column product.size_chart_draft.candidate_hash is
        'Candidate JSON SHA-256 lowercase hex';

    comment on column product.size_chart_draft.candidate_json is
        'Validated candidate snapshot, at most 32768 characters';

    comment on column product.size_chart_draft.expires_at is
        'Content expiry; mutations are rejected from this instant';

    comment on column product.size_chart_draft.idempotency_key is
        'Actor scoped request key';

    comment on column product.size_chart_draft.input_hash is
        'Generation input SHA-256 lowercase hex';

    comment on column product.size_chart_draft.job_id is
        'Generation job ID (external FK: operations.job.id)';

    comment on column product.size_chart_draft.product_id is
        'Product ID (FK: product.id)';

    comment on column product.size_chart_draft.request_hash is
        'Canonical request SHA-256 lowercase hex';

    comment on column product.size_chart_draft.requested_by_member_id is
        'Requesting admin ID (external FK: auth.member.id)';

    comment on column product.size_chart_draft.source_json is
        'Sanitized source snapshot, at most 32768 characters';

    comment on column product.size_chart_draft.status is
        'REQUESTED / READY / FAILED / CANCELLED / APPLIED';

    comment on column product.size_chart_draft.template_id is
        'Template ID (FK: size_chart_template.id)';

    comment on column product.size_chart_draft.template_json is
        'Sanitized template snapshot, at most 32768 characters';

    comment on column product.size_chart_draft.template_revision is
        'Captured template revision';

    comment on column product.size_chart_draft.version is
        'Optimistic lock version';

    create table product.size_chart_template (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        base_unit varchar(10) not null check ((base_unit in ('CM','INCH'))),
        name varchar(50) not null,
        revision bigint default 0 not null,
        primary key (id),
        constraint ck_size_chart_template_base_unit check (base_unit in ('CM', 'INCH'))
    );

    comment on table product.size_chart_template is
        '사이즈표 템플릿';

    comment on column product.size_chart_template.id is
        '사이즈표 템플릿 아이디 (Snowflake)';

    comment on column product.size_chart_template.created_at is
        '생성 시각';

    comment on column product.size_chart_template.updated_at is
        '수정 시각';

    comment on column product.size_chart_template.base_unit is
        '치수 저장 단위 (CM 또는 INCH). 화면 변환은 응답에서만 한다';

    comment on column product.size_chart_template.name is
        '템플릿 이름';

    comment on column product.size_chart_template.revision is
        '업무 리비전. 최초 0, 수정마다 1 증가';

    create table product.size_chart_template_column (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        description varchar(200),
        display_order integer not null,
        name varchar(30) not null,
        template_id bigint not null,
        primary key (id),
        constraint uk_size_chart_template_column_template_id_name unique (template_id, name),
        constraint ck_size_chart_template_column_display_order_non_negative check (display_order >= 0)
    );

    comment on table product.size_chart_template_column is
        '사이즈표 템플릿 항목';

    comment on column product.size_chart_template_column.id is
        '템플릿 항목 아이디 (Snowflake)';

    comment on column product.size_chart_template_column.created_at is
        '생성 시각';

    comment on column product.size_chart_template_column.updated_at is
        '수정 시각';

    comment on column product.size_chart_template_column.description is
        '항목 설명. 없으면 null';

    comment on column product.size_chart_template_column.display_order is
        '항목 노출 순서 (오름차순, 같으면 아이디 오름차순)';

    comment on column product.size_chart_template_column.name is
        '항목 이름';

    comment on column product.size_chart_template_column.template_id is
        '사이즈표 템플릿 아이디 (FK: size_chart_template.id)';

    create table product.sku (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        additional_price_amount bigint not null,
        additional_price_currency varchar(3) not null check ((additional_price_currency in ('KRW','USD'))),
        barcode varchar(64),
        hs_code varchar(10),
        option_value_key varchar(255) not null,
        product_id bigint not null,
        sale_status varchar(20) not null check ((sale_status in ('ON_SALE','STOP_SELLING'))),
        weight_grams integer,
        primary key (id),
        constraint uk_sku_product_id_option_value_key unique (product_id, option_value_key),
        constraint uk_sku_barcode unique (barcode),
        constraint ck_sku_additional_price_non_negative check (additional_price_amount >= 0),
        constraint ck_sku_weight_grams_positive check (weight_grams is null or weight_grams > 0),
        constraint ck_sku_hs_code_format check (hs_code is null or (char_length(hs_code) between 6 and 10 and ltrim(hs_code, '0123456789') = ''))
    );

    comment on table product.sku is
        'SKU (상품 × 옵션 값 조합)';

    comment on column product.sku.id is
        'SKU 아이디 (Snowflake)';

    comment on column product.sku.created_at is
        '생성 시각';

    comment on column product.sku.updated_at is
        '수정 시각';

    comment on column product.sku.additional_price_amount is
        '옵션 추가금 (0 이상, 최소 화폐 단위)';

    comment on column product.sku.additional_price_currency is
        '추가금 통화 — 상품 기본 판매가 통화와 같아야 한다';

    comment on column product.sku.barcode is
        '포장 검수 바코드 (스토어 내 유일, 미등록이면 null)';

    comment on column product.sku.hs_code is
        '통관 신고용 HS 코드 (숫자 6~10자리) — 해외 판매 상품만 필수, null 이면 미입력';

    comment on column product.sku.option_value_key is
        '옵션 값 아이디 조합 키 — 값 아이디 오름차순을 쉼표(,)로 이은 문자열. 옵션 없는 상품은 빈 문자열';

    comment on column product.sku.product_id is
        '상품 아이디 (FK: product.id)';

    comment on column product.sku.sale_status is
        '판매 상태 (ON_SALE / STOP_SELLING). 품절은 저장하지 않는다 — 재고에서 유도';

    comment on column product.sku.weight_grams is
        '배송 무게 (그램, 1 이상) — 해외 배송비 견적에 쓴다. 해외 판매 상품만 필수, null 이면 미입력';

    create table product.sku_cost (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        admin_member_id bigint not null,
        amount bigint not null,
        cost_type varchar(20) not null check ((cost_type in ('GOODS','PACKAGING'))),
        currency varchar(3) not null check ((currency in ('KRW','USD'))),
        effective_from timestamp(6) with time zone not null,
        reason varchar(200) not null,
        sku_id bigint not null,
        primary key (id),
        constraint uk_sku_cost_sku_id_cost_type_effective_from unique (sku_id, cost_type, effective_from),
        constraint ck_sku_cost_amount_non_negative check (amount >= 0)
    );

    comment on table product.sku_cost is
        'SKU 원가 적용 이력 (append-only)';

    comment on column product.sku_cost.id is
        'SKU 원가 이력 아이디 (Snowflake)';

    comment on column product.sku_cost.created_at is
        '생성 시각';

    comment on column product.sku_cost.updated_at is
        '수정 시각';

    comment on column product.sku_cost.admin_member_id is
        '기록한 어드민 회원 아이디 (외부 FK: auth-service member.id)';

    comment on column product.sku_cost.amount is
        '원가 (0 이상, 최소 화폐 단위). 0 은 0원이라고 명시한 값';

    comment on column product.sku_cost.cost_type is
        '원가 유형 (GOODS 매입 · 제작 원가 / PACKAGING 포장 변동비)';

    comment on column product.sku_cost.currency is
        '원가 통화 — 같은 SKU · 유형의 첫 행 통화로 고정';

    comment on column product.sku_cost.effective_from is
        '적용 시작 시각 (포함). 같은 SKU · 유형의 다음 행 시작 전까지 적용';

    comment on column product.sku_cost.reason is
        '변경 사유';

    comment on column product.sku_cost.sku_id is
        'SKU 아이디 (FK: sku.id)';

    create table product.sku_price (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        additional_price_amount bigint not null,
        additional_price_currency varchar(3) not null check ((additional_price_currency in ('KRW','USD'))),
        sku_id bigint not null,
        primary key (id),
        constraint uk_sku_price_sku_id_additional_price_currency unique (sku_id, additional_price_currency),
        constraint ck_sku_price_ids_positive check (id > 0 and sku_id > 0),
        constraint ck_sku_price_additional_non_negative check (additional_price_amount >= 0)
    );

    comment on table product.sku_price is
        'SKU 통화별 추가금 (기존 읽기·쓰기 미연결)';

    comment on column product.sku_price.id is
        'SKU 가격 아이디 (Snowflake)';

    comment on column product.sku_price.created_at is
        '생성 시각';

    comment on column product.sku_price.updated_at is
        '수정 시각';

    comment on column product.sku_price.additional_price_amount is
        '옵션 추가금 (최소 화폐 단위, 0 이상)';

    comment on column product.sku_price.additional_price_currency is
        '옵션 추가금 통화';

    comment on column product.sku_price.sku_id is
        'SKU 아이디 (FK: sku.id)';

    create table product.sku_reorder_setting (
        sku_id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        incoming_quantity bigint,
        incoming_updated_at timestamp(6) with time zone,
        lead_time_days integer,
        primary key (sku_id),
        constraint ck_sku_reorder_setting_lead_time_days_range check (lead_time_days is null or (lead_time_days >= 1 and lead_time_days <= 365)),
        constraint ck_sku_reorder_setting_incoming_quantity_non_negative check (incoming_quantity is null or incoming_quantity >= 0),
        constraint ck_sku_reorder_setting_incoming_updated_at check ((incoming_quantity is null and incoming_updated_at is null) or (incoming_quantity is not null and incoming_updated_at is not null)),
        constraint ck_sku_reorder_setting_not_empty check (lead_time_days is not null or incoming_quantity is not null)
    );

    comment on table product.sku_reorder_setting is
        'SKU별 재주문 추천 입력(납기 · 입고 예정 수량). 행이 없으면 기본 납기 · 입고 예정 모름';

    comment on column product.sku_reorder_setting.sku_id is
        'SKU 아이디 (PK · FK: sku.id)';

    comment on column product.sku_reorder_setting.created_at is
        '생성 시각';

    comment on column product.sku_reorder_setting.updated_at is
        '수정 시각';

    comment on column product.sku_reorder_setting.incoming_quantity is
        '이미 주문해 입고를 기다리는 수량 (0 이상). null이면 모름';

    comment on column product.sku_reorder_setting.incoming_updated_at is
        '입고 예정 수량을 마지막으로 바꾼 시각. 수량이 없으면 null';

    comment on column product.sku_reorder_setting.lead_time_days is
        '주문부터 입고까지 걸리는 일수 (1~365). null이면 배포 기본 납기';

    create table product.stock (
        sku_id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        available_quantity bigint not null,
        stock_managed boolean not null,
        primary key (sku_id),
        constraint ck_stock_available_quantity_non_negative check (available_quantity >= 0)
    );

    comment on table product.stock is
        'SKU 재고 (SKU 와 1:1). 행이 없는 SKU 는 품절';

    comment on column product.stock.sku_id is
        'SKU 아이디 (PK · FK: sku.id)';

    comment on column product.stock.created_at is
        '생성 시각';

    comment on column product.stock.updated_at is
        '수정 시각';

    comment on column product.stock.available_quantity is
        '판매 가능 수량 (선점분 제외, 0 이상)';

    comment on column product.stock.stock_managed is
        '재고 관리 여부. false 면 수량과 무관하게 품절이 아니다 (무제한)';

    create table product.stock_adjustment_history (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        admin_member_id bigint not null,
        after_quantity bigint not null,
        after_stock_managed boolean not null,
        before_quantity bigint not null,
        before_stock_managed boolean not null,
        delta bigint not null,
        memo varchar(200),
        reason varchar(30) not null check ((reason in ('RESTOCK','RECOUNT','DAMAGE','MANAGEMENT_CHANGE','OTHER'))),
        sku_id bigint not null,
        primary key (id)
    );

    comment on table product.stock_adjustment_history is
        '어드민 재고 조정 이력 (append-only)';

    comment on column product.stock_adjustment_history.id is
        '재고 조정 이력 아이디 (Snowflake)';

    comment on column product.stock_adjustment_history.created_at is
        '생성 시각';

    comment on column product.stock_adjustment_history.updated_at is
        '수정 시각';

    comment on column product.stock_adjustment_history.admin_member_id is
        '조정한 어드민 회원 아이디 (외부 FK: auth-service 회원 id)';

    comment on column product.stock_adjustment_history.after_quantity is
        '조정 후 판매 가능 수량';

    comment on column product.stock_adjustment_history.after_stock_managed is
        '조정 후 재고 관리 여부';

    comment on column product.stock_adjustment_history.before_quantity is
        '조정 전 판매 가능 수량. 재고 행이 없던 SKU 는 0 (품절)';

    comment on column product.stock_adjustment_history.before_stock_managed is
        '조정 전 재고 관리 여부. 재고 행이 없던 SKU 는 true (품절)';

    comment on column product.stock_adjustment_history.delta is
        '수량 변화 (after_quantity - before_quantity)';

    comment on column product.stock_adjustment_history.memo is
        '조정 메모';

    comment on column product.stock_adjustment_history.reason is
        '조정 사유 (RESTOCK / RECOUNT / DAMAGE / MANAGEMENT_CHANGE / OTHER)';

    comment on column product.stock_adjustment_history.sku_id is
        'SKU 아이디 (FK: sku.id)';

    create table product.stock_alert_policy (
        sku_id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        threshold_quantity bigint not null,
        velocity_threshold_enabled boolean default false not null,
        primary key (sku_id),
        constraint ck_stock_alert_policy_threshold_quantity_non_negative check (threshold_quantity >= 0)
    );

    comment on table product.stock_alert_policy is
        'SKU별 품절 임박 기준. 행이 없으면 점검 제외';

    comment on column product.stock_alert_policy.sku_id is
        'SKU 아이디 (PK · FK: sku.id)';

    comment on column product.stock_alert_policy.created_at is
        '생성 시각';

    comment on column product.stock_alert_policy.updated_at is
        '수정 시각';

    comment on column product.stock_alert_policy.threshold_quantity is
        '품절 임박 기준 판매 가능 수량 (0 이상, 이하일 때 대상)';

    comment on column product.stock_alert_policy.velocity_threshold_enabled is
        '판매 속도 기준 opt-in. 켜면 적용 기준 = max(고정 기준, 신선한 재주문 추천 스냅숏의 재주문 시점 수량)';

    create table product.stock_reservation (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        active_order_id bigint,
        confirmed_at timestamp(6) with time zone,
        expires_at timestamp(6) with time zone not null,
        order_id bigint not null,
        release_reason varchar(20) check ((release_reason in ('EXPIRED','RELEASED_BY_CALLER','ORDER_EXPIRED','ORDER_CANCELED'))),
        released_at timestamp(6) with time zone,
        status varchar(20) not null check ((status in ('RESERVED','CONFIRMED','RELEASED'))),
        version bigint not null,
        primary key (id),
        constraint uk_stock_reservation_active_order_id unique (active_order_id)
    );

    comment on table product.stock_reservation is
        '재고 선점 (주문 하나에 한 행)';

    comment on column product.stock_reservation.id is
        '재고 선점 아이디 (Snowflake)';

    comment on column product.stock_reservation.created_at is
        '생성 시각';

    comment on column product.stock_reservation.updated_at is
        '수정 시각';

    comment on column product.stock_reservation.active_order_id is
        '활성 선점의 주문 아이디 — RESERVED · CONFIRMED 동안만 order_id 와 같고 RELEASED 면 null (주문당 활성 선점 1건)';

    comment on column product.stock_reservation.confirmed_at is
        '확정 시각 (CONFIRMED 일 때만)';

    comment on column product.stock_reservation.expires_at is
        '만료 시각 — RESERVED 로 이 시각이 지나면 스케줄러가 해제한다';

    comment on column product.stock_reservation.order_id is
        '주문 아이디 (외부 FK: order-service 주문 id)';

    comment on column product.stock_reservation.release_reason is
        '해제 사유 (EXPIRED / RELEASED_BY_CALLER / ORDER_EXPIRED / ORDER_CANCELED). RELEASED 일 때만';

    comment on column product.stock_reservation.released_at is
        '해제 시각 (RELEASED 일 때만)';

    comment on column product.stock_reservation.status is
        '선점 상태 (RESERVED / CONFIRMED / RELEASED)';

    comment on column product.stock_reservation.version is
        '낙관적 락 버전';

    create table product.stock_reservation_item (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        deducted boolean not null,
        quantity integer not null,
        reservation_id bigint not null,
        sku_id bigint not null,
        primary key (id),
        constraint uk_stock_reservation_item_reservation_id_sku_id unique (reservation_id, sku_id),
        constraint ck_stock_reservation_item_quantity_positive check (quantity > 0)
    );

    comment on table product.stock_reservation_item is
        '재고 선점 항목 (선점 × SKU)';

    comment on column product.stock_reservation_item.id is
        '재고 선점 항목 아이디 (Snowflake)';

    comment on column product.stock_reservation_item.created_at is
        '생성 시각';

    comment on column product.stock_reservation_item.updated_at is
        '수정 시각';

    comment on column product.stock_reservation_item.deducted is
        '선점 때 재고를 차감했는가. 무제한 SKU 는 false 이고 해제 · 만료 때 되돌리지 않는다';

    comment on column product.stock_reservation_item.quantity is
        '선점 수량 (1 이상)';

    comment on column product.stock_reservation_item.reservation_id is
        '재고 선점 아이디 (FK: stock_reservation.id)';

    comment on column product.stock_reservation_item.sku_id is
        'SKU 아이디 (FK: sku.id)';

    create table product.stock_restoration (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        claim_id bigint not null,
        order_id bigint not null,
        reason varchar(20) not null check ((reason in ('CANCELLATION','RETURN'))),
        reservation_id bigint not null,
        primary key (id),
        constraint uk_stock_restoration_claim_id unique (claim_id)
    );

    comment on table product.stock_restoration is
        '결제 후 재고 복원 (클레임 하나에 한 행, append-only)';

    comment on column product.stock_restoration.id is
        '재고 복원 아이디 (Snowflake)';

    comment on column product.stock_restoration.created_at is
        '생성 시각';

    comment on column product.stock_restoration.updated_at is
        '수정 시각';

    comment on column product.stock_restoration.claim_id is
        '클레임 아이디 (외부 FK: order-service 클레임 id). 클레임당 복원 1건 — 멱등 키';

    comment on column product.stock_restoration.order_id is
        '주문 아이디 (외부 FK: order-service 주문 id). 선점에서 복사한 운영 조회용 값';

    comment on column product.stock_restoration.reason is
        '복원 사유 (CANCELLATION / RETURN)';

    comment on column product.stock_restoration.reservation_id is
        '복원 대상 확정 선점 아이디 (FK: stock_reservation.id)';

    create table product.stock_restoration_item (
        id bigint not null,
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        quantity integer not null,
        restoration_id bigint not null,
        restored boolean not null,
        sku_id bigint not null,
        primary key (id),
        constraint uk_stock_restoration_item_restoration_id_sku_id unique (restoration_id, sku_id),
        constraint ck_stock_restoration_item_quantity_positive check (quantity > 0)
    );

    comment on table product.stock_restoration_item is
        '결제 후 재고 복원 항목 (복원 × SKU)';

    comment on column product.stock_restoration_item.id is
        '재고 복원 항목 아이디 (Snowflake)';

    comment on column product.stock_restoration_item.created_at is
        '생성 시각';

    comment on column product.stock_restoration_item.updated_at is
        '수정 시각';

    comment on column product.stock_restoration_item.quantity is
        '복원 수량 (1 이상). 재고를 되돌리지 않은 무제한 SKU 도 복원 상한 계산에 들어간다';

    comment on column product.stock_restoration_item.restoration_id is
        '재고 복원 아이디 (FK: stock_restoration.id)';

    comment on column product.stock_restoration_item.restored is
        '되돌릴 대상(선점 때 차감)이었는가 — 재고 행이 없으면 warn 만 남기고 수량은 늘지 않는다. 무제한 SKU 는 false(기록만)';

    comment on column product.stock_restoration_item.sku_id is
        'SKU 아이디 (FK: sku.id)';

    create index idx_look_item_product_id_look_id
       on product.look_item (product_id, look_id);

    create index idx_multipart_upload_session_status_expires_at
       on product.multipart_upload_session (status, expires_at);

    create index idx_multipart_upload_session_status_scan_status_release_final
       on product.multipart_upload_session (status, scan_status, quarantine_released_at, scan_finalized_at);

    create index idx_outbox_published_at_available_at
       on product.outbox (published_at, available_at);

    create index idx_processed_event_processed_at
       on product.processed_event (processed_at);

    create index idx_product_visible_sale_price_amount_id
       on product.product (visible, sale_price_amount, id);

    create index idx_product_created_by_member_id_deleted_at_created_at
       on product.product (created_by_member_id, deleted_at, created_at);

    create index idx_product_category_category_id_product_id
       on product.product_category (category_id, product_id);

    create index idx_product_content_block_image_image_id
       on product.product_content_block_image (image_id);

    create index idx_product_draft_status_expires_at
       on product.product_draft (status, expires_at);

    create index idx_product_option_value_product_id
       on product.product_option_value (product_id);

    create index idx_product_size_chart_template_id
       on product.product_size_chart (template_id);

    create index idx_restock_alert_subscription_sku_id
       on product.restock_alert_subscription (sku_id);

    create index idx_size_chart_draft_product_id_id
       on product.size_chart_draft (product_id, id);

    create index idx_size_chart_draft_requested_by_member_id_id
       on product.size_chart_draft (requested_by_member_id, id);

    create index idx_size_chart_draft_expires_at_id
       on product.size_chart_draft (expires_at, id);

    create index idx_size_chart_template_column_template_id_display_order
       on product.size_chart_template_column (template_id, display_order);

    create index idx_stock_adjustment_history_sku_id_id
       on product.stock_adjustment_history (sku_id, id);

    create index idx_stock_reservation_status_expires_at_id
       on product.stock_reservation (status, expires_at, id);

    create index idx_stock_reservation_order_id
       on product.stock_reservation (order_id);

    create index idx_stock_restoration_reservation_id
       on product.stock_restoration (reservation_id);
