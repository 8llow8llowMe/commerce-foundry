package com.commercefoundry.domainlayer.migration.application.exception;

public final class MigrationValidationMessage {

    public static final String REQUEST_KEY_PATTERN = "MIGRATION_101:요청 키는 16~80자의 영문·숫자·하이픈·밑줄이어야 합니다.";
    public static final String SOURCE_ID_REQUIRED = "MIGRATION_102:입력 파일 아이디가 필요합니다.";
    public static final String ENCODING_REQUIRED = "MIGRATION_103:입력 인코딩을 선택해 주세요.";

    private MigrationValidationMessage() {
    }
}
