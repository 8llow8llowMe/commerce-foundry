package com.commercefoundry.domainlayer.multipartupload.application.exception;

public final class MultipartUploadValidationMessage {
    public static final String CONTENT_TYPE = "MULTIPART_UPLOAD_101:파일 MIME을 입력하세요.";
    public static final String CONTENT_LENGTH = "MULTIPART_UPLOAD_102:파일 크기는 1바이트 이상이어야 합니다.";
    public static final String CHECKSUM = "MULTIPART_UPLOAD_103:조각 SHA-256 체크섬은 Base64 44자로 입력하세요.";
    public static final String PARTS = "MULTIPART_UPLOAD_104:완료할 조각을 1~128개 입력하세요.";
    public static final String PART_NUMBER = "MULTIPART_UPLOAD_105:조각 번호는 1 이상이어야 합니다.";
    public static final String ETAG = "MULTIPART_UPLOAD_106:조각 ETag를 128자 이내로 입력하세요.";
    public static final String PART = "MULTIPART_UPLOAD_107:조각 번호와 ETag를 입력하세요.";

    private MultipartUploadValidationMessage() {
    }
}
