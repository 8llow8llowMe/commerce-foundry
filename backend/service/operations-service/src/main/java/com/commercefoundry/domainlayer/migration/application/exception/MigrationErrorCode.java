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
    DETAIL_IMAGE_DISABLED("MIGRATION_017", "카페24 상세 이미지 이관이 꺼져 있습니다.", HttpStatus.CONFLICT),
    DETAIL_IMAGE_TRANSFER_IN_PROGRESS("MIGRATION_018", "이 상품의 상세 이미지를 이미 가져오고 있습니다. 작업 목록에서 확인해 주세요.", HttpStatus.CONFLICT),
    /** product-service 의 {@code product-detail-image-migration.enabled} 가 꺼져 있다. */
    DETAIL_IMAGE_PRODUCT_DISABLED("MIGRATION_019", "상품 서비스의 상세 이미지 이관이 꺼져 있습니다.", HttpStatus.CONFLICT),
    DETAIL_IMAGE_PRODUCT_NOT_FOUND("MIGRATION_020", "상품을 찾을 수 없습니다. 삭제된 상품인지 확인해 주세요.", HttpStatus.NOT_FOUND),
    /** 없는 작업, 다른 종류의 작업, 끝나지 않았거나 실패한 작업을 구분하지 않는다. */
    DETAIL_IMAGE_TRANSFER_NOT_FOUND("MIGRATION_021", "성공한 상세 이미지 가져오기 작업을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    DETAIL_IMAGE_NOTHING_TO_APPLY("MIGRATION_022", "가져온 이미지가 없어 본문에 반영할 수 없습니다.", HttpStatus.CONFLICT),
    DETAIL_IMAGE_TRANSFER_RESULT_INVALID("MIGRATION_023", "가져오기 결과를 승인 자료로 쓸 수 없습니다. 이미지를 다시 가져와 주세요.", HttpStatus.CONFLICT),
    DETAIL_IMAGE_APPLY_IN_PROGRESS("MIGRATION_024", "이 상품의 상세 이미지를 이미 반영하고 있습니다. 작업 목록에서 확인해 주세요.", HttpStatus.CONFLICT),
    /** product-service 409 {@code PRODUCT_010}. 작업이 새 버전으로 재시도한다. */
    DETAIL_IMAGE_PRODUCT_CHANGED("MIGRATION_025", "반영하는 동안 상품이 수정되었습니다. 잠시 뒤 다시 요청해 주세요.", HttpStatus.CONFLICT),
    /** product-service 409 {@code PRODUCT_DETAIL_IMAGE_003}. 정제가 남은 이미지를 바꾸는 본문이 대부분이다. */
    DETAIL_IMAGE_BODY_REFUSED("MIGRATION_026", "본문의 이미지 주소를 바꿀 수 없습니다. 상품 본문을 확인해 한 번 저장한 뒤 이미지를 다시 가져와 주세요.", HttpStatus.CONFLICT),
    DETAIL_IMAGE_BODY_TOO_LONG("MIGRATION_027", "이미지 주소를 바꾸면 상품 본문이 길이 제한을 넘습니다. 본문을 줄인 뒤 다시 요청해 주세요.", HttpStatus.CONFLICT),
    /**
     * 이번 시도에서 바꾼 참조가 없고 product-service 가 공개 객체를 확인하지 못한 승인이 남았다. 두 서비스의 공개 버킷 설정이 다를 때가 대부분이다.
     * 앞 시도가 다른 참조를 바꿨을 수는 있다.
     */
    DETAIL_IMAGE_OBJECTS_UNCONFIRMED("MIGRATION_028", "저장소에서 확인되지 않는 이미지가 남아 본문을 더 바꾸지 못했습니다. 담당자에게 문의해 주세요.", HttpStatus.CONFLICT),
    /** 공개 키에도 비공개 준비 위치에도 객체가 없다. 준비 버킷의 수명 규칙이 먼저 지웠을 수 있다. */
    DETAIL_IMAGE_STAGED_OBJECT_MISSING("MIGRATION_029", "가져온 이미지가 저장소에 남아 있지 않습니다. 이미지를 다시 가져와 주세요.", HttpStatus.CONFLICT),
    /** {@code operations.cafe24-detail-image.staging-retention} 이 지났다. */
    DETAIL_IMAGE_STAGING_EXPIRED("MIGRATION_030", "가져온 이미지의 보관 기간이 지났습니다. 이미지를 다시 가져와 주세요.", HttpStatus.GONE),
    /** 비공개 원본이나 공개 키의 기존 객체가 키 이름의 해시 · 형식과 다르다. 이번 시도는 본문을 바꾸지 않았다. */
    DETAIL_IMAGE_STAGED_CONTENT_MISMATCH("MIGRATION_031", "저장된 이미지가 가져온 내용과 달라 반영을 멈췄습니다. 담당자에게 문의해 주세요.", HttpStatus.CONFLICT),
    /** 같은 요청자 · 같은 키의 활성 반영 작업이 있는데 취득 작업이나 고른 이미지가 다르다. */
    DETAIL_IMAGE_APPLY_REQUEST_CHANGED("MIGRATION_032",
        "방금 보낸 요청과 내용(가져오기 작업 · 고른 이미지)이 다릅니다. 먼저 보낸 반영 작업이 진행 중이니 작업 목록에서 확인하고, 끝난 뒤 다시 요청해 주세요.", HttpStatus.CONFLICT),
    /** 취득에 실패한 이미지, 다른 취득 작업의 이미지, 모르는 이미지를 구분하지 않는다. */
    DETAIL_IMAGE_SELECTION_NOT_STAGED("MIGRATION_033",
        "고른 이미지 중에 이 가져오기 작업이 저장하지 않은 이미지가 있습니다. 화면을 새로 고쳐 이미지를 다시 확인한 뒤 요청해 주세요.", HttpStatus.CONFLICT),
    /** 상세 이미지 작업 조회 전용. 없는 작업과 다른 종류의 작업을 구분하지 않는다. */
    DETAIL_IMAGE_JOB_NOT_FOUND("MIGRATION_034", "상세 이미지 작업을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    INVALID_REQUEST("MIGRATION_100", "요청 형식이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    PARAMETER_TYPE_INVALID("MIGRATION_198", "요청 파라미터 형식이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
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
    DETAIL_IMAGE_NOTHING_STAGED("MIGRATION_508", "이미지를 하나도 가져오지 못했습니다. 원본 서버와 저장소 연결을 확인해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** 등록할 수 없거나 등록된 입력을 읽을 수 없다. */
    DETAIL_IMAGE_APPLY_UNAVAILABLE("MIGRATION_509", "상세 이미지 반영 작업을 처리할 수 없습니다. 잠시 뒤 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** product-service 장애 · 타임아웃 · 응답 유실 · 서킷 열림. 본문이 이미 바뀌었을 수 있고, 작업이 버전부터 다시 읽어 재시도한다. */
    DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE("MIGRATION_510", "본문 반영 결과를 확인하지 못했습니다. 같은 가져오기 작업으로 다시 요청해도 안전합니다.",
        HttpStatus.SERVICE_UNAVAILABLE),
    /** product-service 가 요청을 거절했다. 다시 보내도 같아 재시도하지 않는다. */
    DETAIL_IMAGE_REPLACEMENT_REJECTED("MIGRATION_511", "상품 서비스가 이미지 반영을 거절했습니다. 담당자에게 문의해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** 200 인데 응답이 계약과 다르다. 저장 여부를 알 수 없어 재시도하지 않는다. */
    DETAIL_IMAGE_REPLACEMENT_UNVERIFIED("MIGRATION_512", "본문 반영 결과가 올바르지 않습니다. 본문이 이미 바뀌었을 수 있으니 상품 본문을 먼저 확인해 주세요.",
        HttpStatus.SERVICE_UNAVAILABLE),
    /** 승인한 이미지를 공개 키로 옮기는 중 저장소를 판정할 수 없다. 이번 시도는 본문을 바꾸지 않았고, 작업이 재시도하며 이미 옮긴 이미지는 건너뛴다. */
    DETAIL_IMAGE_PROMOTION_UNAVAILABLE("MIGRATION_513", "승인한 이미지를 공개 저장소로 옮기지 못했습니다. 잠시 뒤 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** 취득 결과를 읽지 못했거나 확인 주소에 서명하지 못했다. 확인 주소 발급 API 만 쓴다. */
    DETAIL_IMAGE_VIEW_UNAVAILABLE("MIGRATION_514", "저장된 이미지를 볼 수 있는 주소를 만들지 못했습니다. 잠시 뒤 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
