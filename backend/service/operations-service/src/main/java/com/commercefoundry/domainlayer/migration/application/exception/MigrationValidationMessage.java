package com.commercefoundry.domainlayer.migration.application.exception;

public final class MigrationValidationMessage {

    public static final String REQUEST_KEY_PATTERN = "MIGRATION_101:요청 키는 16~80자의 영문·숫자·하이픈·밑줄이어야 합니다.";
    public static final String SOURCE_ID_REQUIRED = "MIGRATION_102:입력 파일 아이디가 필요합니다.";
    public static final String ENCODING_REQUIRED = "MIGRATION_103:입력 인코딩을 선택해 주세요.";
    public static final String PRODUCT_ID_REQUIRED = "MIGRATION_104:상품 아이디가 필요합니다.";
    public static final String PRODUCT_ID_POSITIVE = "MIGRATION_105:상품 아이디는 1 이상이어야 합니다.";
    public static final String TRANSFER_JOB_ID_REQUIRED = "MIGRATION_106:상세 이미지 가져오기 작업 아이디가 필요합니다.";
    public static final String TRANSFER_JOB_ID_POSITIVE = "MIGRATION_107:상세 이미지 가져오기 작업 아이디는 1 이상이어야 합니다.";
    public static final String PRIVACY_REVIEW_REQUIRED = "MIGRATION_108:가져온 이미지에 고객 개인정보가 없는지 확인한 뒤 요청해 주세요.";
    public static final String SOURCE_SHA256S_REQUIRED = "MIGRATION_109:반영할 이미지를 하나 이상 골라 주세요.";
    public static final String SOURCE_SHA256S_SIZE_MAX = "MIGRATION_110:한 번에 반영할 수 있는 이미지는 60장까지입니다.";
    public static final String SOURCE_SHA256_FORMAT = "MIGRATION_111:고른 이미지를 알아볼 수 없습니다. 화면을 새로 고쳐 다시 골라 주세요.";
    public static final String SOURCE_SHA256_DUPLICATED = "MIGRATION_112:같은 이미지를 두 번 골랐습니다. 화면을 새로 고쳐 다시 골라 주세요.";

    private MigrationValidationMessage() {
    }
}
