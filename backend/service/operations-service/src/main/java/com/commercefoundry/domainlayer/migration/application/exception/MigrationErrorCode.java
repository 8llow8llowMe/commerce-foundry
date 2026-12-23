package com.commercefoundry.domainlayer.migration.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 데이터 이관 오류 코드 ({@code coding-conventions.md} §8). 칸 하나의 값 규칙 위반은 오류가 아니라 이슈({@code MigrationIssueCode})다 —
 * 파일 또는 사전 검증 작업 전체를 처리할 수 없는 경우 어드민 응답이나 작업 실패 코드로 번역한다.
 */
@Getter
@RequiredArgsConstructor
public enum MigrationErrorCode {

    /** 머리글이 없거나 같은 컬럼명이 둘 이상이거나 CSV 형식이 깨졌다. 셀 값은 메시지에 싣지 않는다. */
    SOURCE_UNREADABLE("MIGRATION_001", "이관 원본 파일을 읽을 수 없습니다.", HttpStatus.BAD_REQUEST),
    /** 설정한 필수 컬럼이 머리글에 없다 — 원본 형식이 바뀌었거나 컬럼 설정이 틀렸다. */
    SOURCE_COLUMN_MISSING("MIGRATION_002", "이관 원본에 필요한 컬럼이 없습니다.", HttpStatus.BAD_REQUEST),
    /** 이관 원본의 데이터 레코드 수가 허용 상한을 초과했다. */
    SOURCE_ROW_LIMIT_EXCEEDED("MIGRATION_003", "이관 원본의 데이터 행이 허용 한도를 초과했습니다.", HttpStatus.BAD_REQUEST),
    SOURCE_ID_INVALID("MIGRATION_004", "올바른 입력 파일 아이디가 필요합니다.", HttpStatus.BAD_REQUEST),
    SOURCE_EXPIRED("MIGRATION_005", "검증할 입력 파일의 사용 시간이 지났습니다.", HttpStatus.GONE),
    SOURCE_NOT_FOUND("MIGRATION_006", "검증할 입력 파일을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    SOURCE_SIZE_INVALID("MIGRATION_007", "검증할 입력 파일 크기는 1바이트 이상 1MiB 이하여야 합니다.", HttpStatus.BAD_REQUEST),
    SOURCE_CHANGED("MIGRATION_008", "입력 파일이 확인한 내용과 다릅니다.", HttpStatus.CONFLICT),
    REQUEST_KEY_CONFLICT("MIGRATION_009", "같은 요청 키로 등록한 사전 검증의 입력이 다릅니다.", HttpStatus.CONFLICT),
    IMPORT_PLAN_UNAPPROVED("MIGRATION_010", "이관 계획에 필요한 승인이 없습니다.", HttpStatus.CONFLICT),
    IMPORT_PLAN_STALE("MIGRATION_011", "승인한 입력 또는 매핑이 변경되었습니다.", HttpStatus.CONFLICT),
    IMPORT_PLAN_REJECTED("MIGRATION_012", "이관할 상품이 없거나 사전 검증에서 거절된 행이 있습니다.", HttpStatus.CONFLICT),
    IMPORT_PLAN_MAPPING_INVALID("MIGRATION_013", "승인된 카테고리 또는 이미지 매핑을 확인할 수 없습니다.", HttpStatus.CONFLICT),
    PREFLIGHT_NOT_FOUND("MIGRATION_014", "사전 검증 작업을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    TARGET_CATEGORY_PLAN_MISMATCH("MIGRATION_015", "이관 계획의 원본 또는 대상 카테고리 연결이 변경되었습니다.", HttpStatus.CONFLICT),
    TARGET_CATEGORY_MISSING("MIGRATION_016", "이관 계획의 대상 카테고리가 존재하지 않습니다.", HttpStatus.CONFLICT),
    /** operations 의 {@code operations.cafe24-detail-image.enabled} 가 꺼져 있다. */
    DETAIL_IMAGE_DISABLED("MIGRATION_017", "카페24 상세 이미지 가져오기가 꺼져 있습니다.", HttpStatus.CONFLICT),
    DETAIL_IMAGE_TRANSFER_IN_PROGRESS("MIGRATION_018", "이 상품의 상세 이미지를 이미 가져오고 있습니다. 작업 목록에서 확인해 주세요.", HttpStatus.CONFLICT),
    /** product-service 의 {@code product-detail-image-migration.enabled} 가 꺼져 있다. */
    DETAIL_IMAGE_PRODUCT_DISABLED("MIGRATION_019", "상품 서비스의 상세 이미지 이관이 꺼져 있습니다.", HttpStatus.CONFLICT),
    DETAIL_IMAGE_PRODUCT_NOT_FOUND("MIGRATION_020", "상품을 찾을 수 없습니다. 삭제된 상품인지 확인해 주세요.", HttpStatus.NOT_FOUND),
    INVALID_REQUEST("MIGRATION_100", "요청 형식이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    SOURCE_STORAGE_UNAVAILABLE("MIGRATION_501", "비공개 입력 파일을 읽을 수 없습니다. 잠시 뒤 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    REGISTER_UNAVAILABLE("MIGRATION_502", "사전 검증 작업을 처리할 수 없습니다. 잠시 뒤 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    SOURCE_STORAGE_REJECTED("MIGRATION_503", "비공개 입력 파일의 저장소 설정과 접근 권한을 확인해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    TARGET_CATEGORY_LOOKUP_UNAVAILABLE("MIGRATION_504", "대상 카테고리 존재 여부를 확인할 수 없습니다. 잠시 뒤 다시 시도해 주세요.",
        HttpStatus.SERVICE_UNAVAILABLE),
    /** 등록할 수 없거나 등록된 입력을 읽을 수 없다. */
    DETAIL_IMAGE_TRANSFER_UNAVAILABLE("MIGRATION_505", "상세 이미지 가져오기 작업을 처리할 수 없습니다. 잠시 뒤 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** product-service 장애 · 타임아웃 · 서킷 열림. 작업이 재시도한다. */
    DETAIL_IMAGE_SOURCES_UNAVAILABLE("MIGRATION_506", "상품 본문의 이미지 목록을 읽을 수 없습니다. 잠시 뒤 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** product-service 가 요청을 거절했거나 응답이 계약과 다르다. 다시 불러도 같아 재시도하지 않는다. */
    DETAIL_IMAGE_SOURCES_REJECTED("MIGRATION_507", "상품 본문의 이미지 목록을 확인할 수 없습니다. 담당자에게 문의해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** 하나도 준비하지 못했고 실패가 모두 일시적이다. 작업이 재시도한다. */
    DETAIL_IMAGE_NOTHING_STAGED("MIGRATION_508", "이미지를 하나도 가져오지 못했습니다. 원본 서버와 저장소 연결을 확인해 주세요.", HttpStatus.SERVICE_UNAVAILABLE);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
