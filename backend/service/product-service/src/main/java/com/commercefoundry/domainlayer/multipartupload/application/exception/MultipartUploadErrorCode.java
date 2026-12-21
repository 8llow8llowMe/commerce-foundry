package com.commercefoundry.domainlayer.multipartupload.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum MultipartUploadErrorCode {
    DISABLED("MULTIPART_UPLOAD_001", "멀티파트 업로드를 사용할 수 없습니다.", HttpStatus.SERVICE_UNAVAILABLE),
    NOT_FOUND("MULTIPART_UPLOAD_002", "업로드 세션을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    MEDIA_TYPE("MULTIPART_UPLOAD_003", "지원하는 업로드 형식은 JPEG, PNG, WebP, MP4입니다.", HttpStatus.BAD_REQUEST),
    SIZE("MULTIPART_UPLOAD_004", "파일 크기가 업로드 허용 범위를 벗어났습니다.", HttpStatus.BAD_REQUEST),
    QUOTA("MULTIPART_UPLOAD_005", "업로드 사용량 또는 진행 중 세션 한도에 도달했습니다.", HttpStatus.CONFLICT),
    IDEMPOTENCY("MULTIPART_UPLOAD_006", "동일한 멱등 키로 다른 업로드를 만들 수 없습니다.", HttpStatus.CONFLICT),
    STATE("MULTIPART_UPLOAD_007", "업로드 상태가 이 작업을 허용하지 않습니다. 세션 상태를 확인하세요.", HttpStatus.CONFLICT),
    PART_NUMBER("MULTIPART_UPLOAD_008", "유효한 업로드 조각 번호가 아닙니다.", HttpStatus.BAD_REQUEST),
    CHECKSUM("MULTIPART_UPLOAD_009", "조각의 SHA-256 체크섬이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    CHECKSUM_CHANGED("MULTIPART_UPLOAD_010", "이미 발급한 조각의 체크섬은 변경할 수 없습니다.", HttpStatus.CONFLICT),
    PART_ISSUE_LIMIT("MULTIPART_UPLOAD_011", "조각 업로드 주소 발급 한도에 도달했습니다.", HttpStatus.TOO_MANY_REQUESTS),
    PARTS_MISMATCH("MULTIPART_UPLOAD_012", "저장소 조각의 번호, 크기, ETag 또는 체크섬이 일치하지 않습니다.", HttpStatus.CONFLICT),
    STORAGE("MULTIPART_UPLOAD_013", "격리 저장소를 처리하지 못했습니다. 세션 상태를 확인한 뒤 다시 시도하세요.", HttpStatus.SERVICE_UNAVAILABLE),
    IDEMPOTENCY_KEY("MULTIPART_UPLOAD_014", "Idempotency-Key는 UUID 형식이어야 합니다.", HttpStatus.BAD_REQUEST),
    PROCESSING("MULTIPART_UPLOAD_015", "업로드 작업을 처리 중입니다. 잠시 뒤 다시 시도하세요.", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
