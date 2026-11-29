'use client';

import { Button, FieldError } from '@cf/ui';
import { useEffect, useId, useState, useSyncExternalStore } from 'react';
import type { AccessDenied } from '@/lib/api-errors';
import {
  confirmDisplayImage,
  formatBytes,
  IMAGE_ACCEPT,
  IMAGE_MAX_BYTES,
  UPLOAD_UNAVAILABLE,
  uploadDisplayImageFile,
} from '@/lib/upload/image-upload';
import {
  createMediaUploadSession,
  type MediaUploadState,
  type MediaUploadSteps,
} from '@/lib/upload/media-upload-session';
import {
  confirmDisplayVideo,
  uploadVideo,
  VIDEO_ACCEPT,
  VIDEO_MAX_BYTES,
  VIDEO_UPLOAD_UNAVAILABLE,
} from '@/lib/upload/video-upload';

export type DisplayMediaKind = 'image' | 'video';

type KindConfig = MediaUploadSteps & {
  accept: string;
  hint: string;
};

// 영상 진행률(%)은 보이지 않는다 — fetch 는 올린 양을 알려 주지 않고, XHR 로 바꾸면 업로드 규칙(쿠키 없음 · 리다이렉트 금지)을 따로 지켜야 해서
// 단계(올리는 중 · 마무리 확인 중)만 나눈다. 이미지는 작아 한 문구 그대로다.
/** 종류별 설정. `fetchImpl` 은 시험용 주입이다(기본은 전역 fetch) */
export function mediaKindConfig(kind: DisplayMediaKind, fetchImpl?: typeof fetch): KindConfig {
  if (kind === 'video') {
    return {
      accept: VIDEO_ACCEPT,
      hint: `MP4, ${formatBytes(VIDEO_MAX_BYTES)} 이하. 올리면 영상 주소 칸이 채워집니다.`,
      put: (file, options) => uploadVideo(file, options, fetchImpl),
      confirm: (uploadKey, options) => confirmDisplayVideo(uploadKey, options, fetchImpl),
      unexpected: VIDEO_UPLOAD_UNAVAILABLE,
      putting: (file) =>
        `영상(${formatBytes(file.size)})을 올리는 중… 파일이 크면 몇 분 걸릴 수 있습니다. 다 올라갈 때까지 이 화면을 닫지 마세요.`,
      confirming: '다 올렸습니다. 마무리 확인 중…',
    };
  }
  return {
    accept: IMAGE_ACCEPT,
    hint: `JPG · PNG · WebP, ${formatBytes(IMAGE_MAX_BYTES)} 이하. 올리면 주소 칸이 채워집니다.`,
    put: (file, options) => uploadDisplayImageFile(file, options, fetchImpl),
    confirm: (uploadKey, options) => confirmDisplayImage(uploadKey, options, fetchImpl),
    unexpected: UPLOAD_UNAVAILABLE,
    putting: () => '올리는 중…',
    confirming: '올리는 중…',
  };
}

export type DisplayMediaUploadButtonProps = {
  /** 이미지(전시 · 룩 공용, BE #508) · 영상(메인 전시, BE #796). 기본은 이미지 */
  kind?: DisplayMediaKind;
  /** 어느 칸에 올리는지 — 파일 고르기 칸의 이름이 된다(예: "1번째 이미지 PC 파일 올리기") */
  label: string;
  /** 확정까지 끝난 공개 주소 — 부르는 화면이 주소 칸에 넣는다 */
  onUploaded: (publicUrl: string) => void;
  /** 올리는(확정 포함) 중인지 — 부르는 화면은 그동안 저장을 막는다(주소 없이 저장되면 그 칸이 빠진다) */
  onUploadingChange?: (uploading: boolean) => void;
  /** 403 — 화면이 `AccessNotice` 를 그린다 */
  onAccessDenied?: (denied: AccessDenied) => void;
  disabled?: boolean;
  /** 이 칸만의 추가 검사(예: AI 상품 초안의 장당 5MB). 문구를 돌려주면 올리지 않고 그 문구를 보인다 */
  checkFile?: (file: File) => string | null;
  /** 형식 · 용량 안내를 바꾼다(기본: 종류별 형식 · 용량 · 주소 칸 안내) */
  hint?: string;
};

/**
 * 전시 파일 올리기(#71 · BE #508 · #796). 고르면 곧바로 검사 → 발급 → 스토리지 업로드 → 확정까지 하고 공개 주소를 `onUploaded` 로 넘긴다.
 * 미리보기 · 권장 비율 안내는 주소 칸 쪽(공개 주소로 그린다)이 맡는다 — 이 칸은 올리기 · 진행 · 실패 안내만 한다.
 * 확정만 실패하면(결과 모름 · 409 · 401 · 저장소 장애) 파일을 다시 고르지 않고 "다시 확인"으로 같은 키를 다시 확정한다. 키는 화면에 보이지 않는다.
 * 칸이 사라지거나 다른 파일을 고르면 진행 중인 업로드를 취소한다.
 * 진행 상태는 `createMediaUploadSession` 이 갖고, 이 컴포넌트는 그것을 그린다(`DisplayMediaUploadView`).
 */
export function DisplayMediaUploadButton({
  kind = 'image',
  label,
  onUploaded,
  onUploadingChange,
  onAccessDenied,
  disabled = false,
  checkFile,
  hint,
}: DisplayMediaUploadButtonProps) {
  const config = mediaKindConfig(kind);
  const handlers = { onUploaded, onUploadingChange, onAccessDenied };
  const [session] = useState(() => createMediaUploadSession(config, handlers));
  // 끝난 뒤의 콜백은 그때의 것을 부른다(올리는 동안 부모가 다시 그려도 옛 칸을 고치지 않게)
  useEffect(() => {
    session.update(config, handlers);
  });
  const state = useSyncExternalStore(session.subscribe, session.getState, session.getState);
  useEffect(() => () => session.dispose(), [session]);

  return (
    <DisplayMediaUploadView
      label={label}
      accept={config.accept}
      hint={hint ?? config.hint}
      state={state}
      disabled={disabled}
      onPick={(file) => {
        const invalid = checkFile?.(file) ?? null;
        if (invalid) session.reject(invalid);
        else void session.upload(file);
      }}
      onRetry={() => void session.retry()}
    />
  );
}

/** 올리기 칸의 화면 — 상태(`MediaUploadState`)를 그리고 고른 파일 · "다시 확인"을 넘긴다 */
export function DisplayMediaUploadView({
  label,
  accept,
  hint,
  state,
  disabled = false,
  onPick,
  onRetry,
}: {
  label: string;
  accept: string;
  hint: string;
  state: MediaUploadState;
  disabled?: boolean;
  onPick: (file: File) => void;
  onRetry: () => void;
}) {
  const id = useId();
  const { uploading, status, error, retryKey } = state;
  const off = disabled || uploading;
  const describedBy = [`${id}-hint`, error ? `${id}-error` : null].filter(Boolean).join(' ');

  return (
    <div className="flex min-w-0 flex-col gap-1">
      <label htmlFor={`${id}-file`} className="text-xs text-muted-fg">
        {label}
      </label>
      <input
        id={`${id}-file`}
        type="file"
        accept={accept}
        disabled={off}
        aria-describedby={describedBy}
        aria-invalid={error ? true : undefined}
        onChange={(event) => {
          const picked = event.currentTarget.files?.[0];
          // 같은 파일을 다시 고를 수 있게 비운다
          event.currentTarget.value = '';
          if (picked) onPick(picked);
        }}
        className="w-full max-w-full text-sm file:mr-3 file:rounded-md file:border file:border-border file:bg-bg file:px-3 file:py-1.5 file:text-sm disabled:opacity-50 sm:w-fit"
      />
      {/* 올리는 중 · 마무리 확인 중을 화면 낭독기에도 알린다(완료는 주소 칸 · 미리보기, 실패는 오류의 role="alert") */}
      <p id={`${id}-hint`} aria-live="polite" className="text-xs text-muted-fg">
        {uploading ? status : hint}
      </p>
      <FieldError id={`${id}-error`} messages={error ? [error] : []} />
      {retryKey && !uploading && (
        <div>
          <Button variant="secondary" disabled={disabled} onClick={onRetry}>
            다시 확인
          </Button>
        </div>
      )}
    </div>
  );
}
