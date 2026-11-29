package com.commercefoundry.domainlayer.product.domain.model;

import java.util.Objects;

/**
 * FIT 블록의 착용 정보 (#810). 운영자가 공개할 목적으로 입력하는 모델 정보다.
 *
 * <p>착용 사이즈는 옵션 아이디가 아니라 표시 문자열로 둔다 — 옵션 값이 은퇴해도 블록 문구는 그대로 남아야 한다.
 * 요청 검증({@code PRODUCT_EDIT_121~123})이 먼저 막고, 여기의 예외는 그 검증을 비켜 온 값(프로그래밍 오류)에 대한 안전망이다.
 *
 * @param modelHeightCm 모델 키(cm, 100~250)
 * @param wornSize 모델이 입은 사이즈 표시 문자열(1~20자)
 * @param note 한국어 메모(200자 이하). 없으면 null
 * @param noteEn 영문 메모(200자 이하). 없으면 null — 고객 영문 요청에서 비면 한국어 메모를 쓴다
 */
public record ProductContentBlockFit(int modelHeightCm, String wornSize, String note, String noteEn) {

    public static final int MIN_MODEL_HEIGHT_CM = 100;
    public static final int MAX_MODEL_HEIGHT_CM = 250;
    public static final int WORN_SIZE_MAX_LENGTH = 20;
    public static final int NOTE_MAX_LENGTH = 200;

    public ProductContentBlockFit {
        if (modelHeightCm < MIN_MODEL_HEIGHT_CM || modelHeightCm > MAX_MODEL_HEIGHT_CM) {
            throw new IllegalArgumentException("modelHeightCm must be between 100 and 250: " + modelHeightCm);
        }
        Objects.requireNonNull(wornSize, "wornSize");
        if (wornSize.isBlank() || wornSize.length() > WORN_SIZE_MAX_LENGTH) {
            throw new IllegalArgumentException("wornSize must be 1~20 characters");
        }
        if (note != null && note.length() > NOTE_MAX_LENGTH || noteEn != null && noteEn.length() > NOTE_MAX_LENGTH) {
            throw new IllegalArgumentException("note must be 200 characters or less");
        }
    }
}
