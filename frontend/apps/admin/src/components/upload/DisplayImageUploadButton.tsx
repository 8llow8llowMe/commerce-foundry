'use client';

import {
  DisplayMediaUploadButton,
  type DisplayMediaUploadButtonProps,
} from './DisplayMediaUploadButton';

export type DisplayImageUploadButtonProps = Omit<DisplayMediaUploadButtonProps, 'kind'>;

/**
 * 전시 · 룩 이미지 파일 올리기(#71 · BE #508) — `DisplayMediaUploadButton` 의 이미지 칸이다.
 * 메인 전시 미디어 칸 · 룩 대표 이미지 · AI 상품 초안 사진이 쓴다. 영상은 같은 버튼을 `kind="video"` 로 쓴다.
 */
export function DisplayImageUploadButton(props: DisplayImageUploadButtonProps) {
  return <DisplayMediaUploadButton {...props} kind="image" />;
}
