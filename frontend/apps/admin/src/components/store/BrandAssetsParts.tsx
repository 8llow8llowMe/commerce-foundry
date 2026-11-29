'use client';

import { Button, cx, FieldError, type ButtonProps } from '@cf/ui';
import { useEffect, useId, useRef } from 'react';
import type { FormErrors } from '@/lib/api-errors';
import {
  SLOTS,
  safePreviewUrl,
  type BrandForm,
  type SlotKey,
  type SlotValue,
} from '@/lib/brand-assets/form';
import { PNG_ACCEPT } from '@/lib/brand-assets/upload';
import { LIMITS, type BrandAssets, type BrandPublication } from '@/lib/brand-assets/types';
import { formatDateTime } from '@/lib/display/text';

/** 미리보기 배경 — 투명한 부분을 확인하는 체커보드, 밝은 배경, 어두운 배경 */
export type Backdrop = 'checker' | 'light' | 'dark';

export const BACKDROP_LABELS: Record<Backdrop, string> = {
  checker: '투명 확인',
  light: '밝은 배경',
  dark: '어두운 배경',
};

// 색은 테마 토큰만 쓴다 — 체커보드도 토큰 변수로 그린다(styling-theme.md)
const BACKDROP_CLASS: Record<Backdrop, string> = {
  checker:
    'bg-bg text-fg bg-[conic-gradient(var(--color-border)_25%,var(--color-bg)_0_50%,var(--color-border)_0_75%,var(--color-bg)_0)] bg-[length:16px_16px]',
  light: 'bg-bg text-fg',
  dark: 'bg-fg text-bg',
};

export const backdropClass = (backdrop: Backdrop) => BACKDROP_CLASS[backdrop];

/** 관리자 미리보기 이미지. 주소가 미리보기 경로가 아니면 그리지 않는다 */
function PreviewImage({ src, alt, className }: { src: string; alt: string; className: string }) {
  const url = safePreviewUrl(src);
  if (!url) return <span className="text-xs text-muted-fg">미리보기를 열 수 없습니다</span>;
  // eslint-disable-next-line @next/next/no-img-element
  return <img src={url} alt={alt} className={className} />;
}

/** 헤더 띠의 메뉴 · 계정 · 장바구니 자리(모양만) */
function HeaderMarks({ side }: { side: 'left' | 'right' }) {
  return side === 'left' ? (
    <span aria-hidden className="flex w-5 flex-col gap-1">
      <span className="h-0.5 rounded-md bg-current opacity-60" />
      <span className="h-0.5 rounded-md bg-current opacity-60" />
      <span className="h-0.5 rounded-md bg-current opacity-60" />
    </span>
  ) : (
    <span aria-hidden className="flex justify-end gap-3">
      <span className="size-5 rounded-md border-2 border-current opacity-60" />
      <span className="size-5 rounded-md border-2 border-current opacity-60" />
    </span>
  );
}

/**
 * 스토어프론트 헤더와 같은 크기의 띠 두 개(PC 높이 64px · 로고 높이 40px · 폭 상한 320px,
 * 모바일 폭 375px · 높이 56px · 로고 높이 32px · 폭 상한 화면의 45%). 값은 스토어프론트 `BrandWordmark` 와 같다.
 */
export function BrandHeaderPreview({
  value,
  backdrop,
  label,
}: {
  value: SlotValue | null;
  backdrop: Backdrop;
  label: string;
}) {
  const logo = (className: string) =>
    value ? (
      <PreviewImage src={value.previewUrl} alt={value.altText} className={className} />
    ) : (
      <span className="text-sm whitespace-nowrap">쇼핑몰 이름(글자)</span>
    );
  return (
    <div className="flex flex-col gap-3" data-backdrop={backdrop}>
      <figure className="flex flex-col gap-1">
        <figcaption className="text-xs text-muted-fg">{label} · PC 헤더</figcaption>
        <div
          className={cx(
            'grid h-16 w-full max-w-3xl grid-cols-[minmax(max-content,1fr)_auto_minmax(max-content,1fr)] items-center rounded-md border border-border px-8',
            backdropClass(backdrop),
          )}
        >
          <HeaderMarks side="left" />
          <span className="justify-self-center">
            {logo('block h-10 w-auto max-w-80 object-contain')}
          </span>
          <HeaderMarks side="right" />
        </div>
      </figure>
      <figure className="flex flex-col gap-1">
        <figcaption className="text-xs text-muted-fg">{label} · 모바일 헤더 (폭 375px)</figcaption>
        <div
          className={cx(
            'grid h-14 w-[375px] max-w-full grid-cols-[minmax(max-content,1fr)_auto_minmax(max-content,1fr)] items-center rounded-md border border-border px-4',
            backdropClass(backdrop),
          )}
        >
          <HeaderMarks side="left" />
          <span className="justify-self-center">
            {logo('block h-8 w-auto max-w-[169px] object-contain')}
          </span>
          <HeaderMarks side="right" />
        </div>
      </figure>
    </div>
  );
}

/** 사이트 아이콘 — 브라우저 탭(16px) · 32px · 휴대폰 홈 화면(둥근 사각 180px 을 절반으로 줄여 표시) */
export function IconPreview({ value, backdrop }: { value: SlotValue | null; backdrop: Backdrop }) {
  if (!value)
    return (
      <p className="text-sm text-muted-fg">아이콘이 없으면 브라우저 탭에 기본 아이콘이 보입니다.</p>
    );
  return (
    <div className="flex flex-wrap items-end gap-6" data-backdrop={backdrop}>
      <figure className="flex flex-col gap-1">
        <figcaption className="text-xs text-muted-fg">브라우저 탭 (16px)</figcaption>
        <div className="flex w-56 items-center gap-2 rounded-t-md border border-b-0 border-border bg-muted px-3 py-2">
          <PreviewImage src={value.previewUrl} alt="" className="size-4 shrink-0 object-contain" />
          <span className="truncate text-xs">쇼핑몰 이름</span>
        </div>
      </figure>
      <figure className="flex flex-col gap-1">
        <figcaption className="text-xs text-muted-fg">32px</figcaption>
        <div className={cx('rounded-md border border-border p-2', backdropClass(backdrop))}>
          <PreviewImage src={value.previewUrl} alt="" className="size-8 object-contain" />
        </div>
      </figure>
      <figure className="flex flex-col gap-1">
        <figcaption className="text-xs text-muted-fg">홈 화면 아이콘 (절반 크기)</figcaption>
        <div className={cx('rounded-md border border-border p-3', backdropClass(backdrop))}>
          <PreviewImage
            src={value.previewUrl}
            alt=""
            className="size-[90px] rounded-[20px] object-cover"
          />
        </div>
      </figure>
    </div>
  );
}

export type SlotUpload = { uploading: boolean; error: string | null };

/**
 * 칸 하나 — 안내, 파일 고르기(고르면 곧바로 검사 · 업로드), 미리보기, 대체 텍스트, 교체 · 지우기.
 * 업로드는 초안을 바꾸지 않는다 — 저장해야 초안이 되고, 게시해야 쇼핑몰에 보인다.
 */
export function SlotEditor({
  slot,
  value,
  upload,
  errors,
  locked,
  backdrop,
  onPick,
  onAltText,
  onRemove,
}: {
  slot: SlotKey;
  value: SlotValue | null;
  upload: SlotUpload;
  errors: FormErrors;
  locked: boolean;
  backdrop: Backdrop;
  onPick: (file: File) => void;
  onAltText: (altText: string) => void;
  onRemove: () => void;
}) {
  const id = useId();
  const input = useRef<HTMLInputElement>(null);
  const meta = SLOTS[slot];
  const altErrors = errors[`${slot}.altText`] ?? [];
  return (
    <section
      aria-labelledby={`${id}-title`}
      data-slot={slot}
      className="flex flex-col gap-3 rounded-md border border-border p-4"
    >
      <div className="flex flex-col gap-1">
        <h2 id={`${id}-title`} className="font-semibold">
          {meta.title}
        </h2>
        <p className="text-sm text-muted-fg">{meta.usage}</p>
        <p id={`${id}-file`} className="text-xs text-muted-fg">
          {meta.file}
        </p>
      </div>

      <div className="flex flex-wrap items-center gap-2">
        <input
          ref={input}
          type="file"
          accept={PNG_ACCEPT}
          className="sr-only"
          tabIndex={-1}
          aria-hidden
          onChange={(event) => {
            const file = event.currentTarget.files?.[0];
            // 같은 파일을 다시 골라도 change 가 오게 비운다
            event.currentTarget.value = '';
            if (file) onPick(file);
          }}
        />
        <GuardedButton
          variant="secondary"
          aria-describedby={`${id}-file`}
          data-focus={`pick-${slot}`}
          blocked={locked || upload.uploading}
          onPress={() => input.current?.click()}
        >
          {upload.uploading ? '올리는 중…' : value ? '이미지 교체' : '이미지 올리기'}
        </GuardedButton>
        {value && (
          <GuardedButton
            variant="secondary"
            blocked={locked || upload.uploading}
            onPress={onRemove}
          >
            지우기
          </GuardedButton>
        )}
      </div>
      {upload.error && (
        <p role="alert" className="text-sm text-danger">
          {upload.error}
        </p>
      )}

      {value && (
        <div className="flex flex-col gap-1">
          <label htmlFor={`${id}-alt`} className="text-sm font-medium">
            대체 텍스트{meta.altRequired ? ' (필수)' : ' (선택)'}
          </label>
          <input
            id={`${id}-alt`}
            value={value.altText}
            maxLength={LIMITS.altText}
            readOnly={locked}
            aria-invalid={altErrors.length > 0 || undefined}
            aria-describedby={`${id}-alt-hint${altErrors.length > 0 ? ` ${id}-alt-error` : ''}`}
            onChange={(event) => onAltText(event.currentTarget.value)}
            className={cx(
              'rounded-md border border-border bg-bg px-3 py-2 text-sm',
              altErrors.length > 0 && 'border-danger',
            )}
          />
          <p id={`${id}-alt-hint`} className="text-xs text-muted-fg">
            {meta.altHint} {LIMITS.altText}자 이내.
          </p>
          <FieldError id={`${id}-alt-error`} messages={altErrors} />
        </div>
      )}

      {slot === 'icon' ? (
        <IconPreview value={value} backdrop={backdrop} />
      ) : (
        <BrandHeaderPreview
          value={value ?? null}
          backdrop={slot === 'darkLogo' ? 'dark' : backdrop}
          label={slot === 'darkLogo' ? '어두운 배경' : '쇼핑몰'}
        />
      )}
    </section>
  );
}

/**
 * 처리 중 · 잠긴 버튼 — `disabled` 대신 `aria-disabled` + 클릭 무시(누른 버튼이 막혀도 포커스가 body 로 빠지지 않게,
 * 카테고리 · 상품 삭제와 같은 규칙). 모양은 `GUARDED_CLASS` 로 흐리게 한다.
 */
export const GUARDED_CLASS = 'aria-disabled:cursor-not-allowed aria-disabled:opacity-50';

export function GuardedButton({
  blocked,
  onPress,
  className,
  ...rest
}: Omit<ButtonProps, 'onClick' | 'disabled'> & { blocked: boolean; onPress: () => void }) {
  return (
    <Button
      {...rest}
      className={cx(GUARDED_CLASS, className)}
      aria-disabled={blocked || undefined}
      onClick={() => {
        if (!blocked) onPress();
      }}
    />
  );
}

/** 확인 상자가 열리면 그 안의 "취소" 로 포커스를 옮긴다 */
function useFocusCancel() {
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    box.current?.querySelector<HTMLButtonElement>('[data-cancel]')?.focus();
  }, []);
  return box;
}

/** 게시 확인 — 공개되는 칸을 다시 알린다. 열리면 "취소" 로 포커스 */
export function PublishConfirm({
  form,
  pending,
  onCancel,
  onPublish,
}: {
  form: BrandForm;
  pending: boolean;
  onCancel: () => void;
  onPublish: () => void;
}) {
  const id = useId();
  const box = useFocusCancel();
  const parts = [
    form.logo ? '메인 로고' : '메인 로고 없음(쇼핑몰 이름 글자)',
    form.icon ? '사이트 아이콘' : '사이트 아이콘 없음(기본 아이콘)',
  ];
  return (
    <div
      ref={box}
      role="alertdialog"
      aria-labelledby={`${id}-title`}
      className="flex flex-col gap-3 rounded-md border border-primary px-4 py-3"
    >
      <p id={`${id}-title`} className="text-sm font-medium">
        저장한 초안을 게시할까요? 쇼핑몰 헤더와 브라우저 탭에 다음에 여는 화면부터 반영됩니다(
        {parts.join(' · ')}).
      </p>
      <p className="text-xs text-muted-fg">
        이미 열어 둔 쇼핑몰 화면은 새로 고쳐야 바뀝니다. 탭 아이콘은 브라우저에 따라 조금 늦게 바뀔
        수 있습니다.
      </p>
      <div className="flex gap-2">
        <GuardedButton blocked={pending} onPress={onPublish}>
          {pending ? '게시 중…' : '게시'}
        </GuardedButton>
        <GuardedButton variant="secondary" data-cancel blocked={pending} onPress={onCancel}>
          취소
        </GuardedButton>
      </div>
    </div>
  );
}

/** 되돌리기 확인. 열리면 "취소" 로 포커스 */
function RestoreConfirm({
  row,
  pending,
  onCancel,
  onRestore,
}: {
  row: BrandPublication;
  pending: boolean;
  onCancel: () => void;
  onRestore: (row: BrandPublication) => void;
}) {
  const box = useFocusCancel();
  return (
    <div
      ref={box}
      role="alertdialog"
      aria-label="되돌리기 확인"
      className="flex flex-col gap-2 rounded-md border border-primary px-3 py-2"
    >
      <p className="text-sm">
        {formatDateTime(row.createdAt)} 게시본을 다시 게시할까요? 쇼핑몰 헤더와 브라우저 탭이 다음에
        여는 화면부터 이 이미지로 바뀝니다. 편집 중인 초안은 바뀌지 않습니다.
      </p>
      <div className="flex gap-2">
        <GuardedButton blocked={pending} onPress={() => onRestore(row)}>
          {pending ? '되돌리는 중…' : '되돌리기'}
        </GuardedButton>
        <GuardedButton variant="secondary" data-cancel blocked={pending} onPress={onCancel}>
          취소
        </GuardedButton>
      </div>
    </div>
  );
}

/** 이력 한 줄의 작은 미리보기 */
function Thumbs({ assets }: { assets: BrandAssets }) {
  return (
    <span className="flex items-center gap-2">
      {assets.logo ? (
        <span className={cx('rounded-md border border-border px-2 py-1', backdropClass('checker'))}>
          <PreviewImage
            src={assets.logo.previewUrl}
            alt={`메인 로고: ${assets.logo.altText}`}
            className="block h-6 w-auto max-w-40 object-contain"
          />
        </span>
      ) : (
        <span className="text-xs text-muted-fg">로고 없음</span>
      )}
      {assets.icon ? (
        <span className={cx('rounded-md border border-border p-1', backdropClass('checker'))}>
          <PreviewImage
            src={assets.icon.previewUrl}
            alt="사이트 아이콘"
            className="block size-6 object-contain"
          />
        </span>
      ) : (
        <span className="text-xs text-muted-fg">아이콘 없음</span>
      )}
    </span>
  );
}

/** 되돌린 게시본이면 원래 게시 시각을 찾아 알린다(불러온 이력에 없으면 시각 없이) */
export function restoredText(
  row: BrandPublication,
  rows: readonly BrandPublication[],
): string | null {
  if (row.restoredFromVersion === null) return null;
  const source = rows.find((item) => item.version === row.restoredFromVersion);
  return source
    ? `${formatDateTime(source.createdAt)} 게시본으로 되돌림`
    : '이전 게시본으로 되돌림';
}

/**
 * 게시 이력 — 최신순. 지금 공개 중인 줄은 표시하고, 다른 줄은 "이 게시본으로 되돌리기" → 확인 뒤 다시 게시한다.
 * 되돌려도 초안은 그대로다. 관리자 식별자 원문은 보이지 않는다.
 */
export function PublicationHistory({
  rows,
  currentVersion,
  confirming,
  pending,
  locked,
  onAsk,
  onCancel,
  onRestore,
}: {
  rows: readonly BrandPublication[];
  currentVersion: string | null;
  confirming: string | null;
  pending: boolean;
  locked: boolean;
  onAsk: (version: string) => void;
  onCancel: () => void;
  onRestore: (row: BrandPublication) => void;
}) {
  if (rows.length === 0) return <p className="text-sm text-muted-fg">아직 게시한 적이 없습니다.</p>;
  return (
    <ol className="flex flex-col gap-2">
      {rows.map((row) => {
        const current = row.version === currentVersion;
        const restored = restoredText(row, rows);
        return (
          <li
            key={row.version}
            data-version={row.version}
            className="flex flex-col gap-2 rounded-md border border-border px-4 py-3"
          >
            <div className="flex flex-wrap items-center gap-x-4 gap-y-2">
              <span className="text-sm font-medium">{formatDateTime(row.createdAt)} 게시</span>
              {current && <span className="text-xs font-medium">지금 공개 중</span>}
              {restored && <span className="text-xs text-muted-fg">{restored}</span>}
              <Thumbs assets={row.assets} />
              {!current && confirming !== row.version && (
                <button
                  type="button"
                  data-restore-open={row.version}
                  className={cx('text-sm underline underline-offset-4', GUARDED_CLASS)}
                  aria-disabled={locked || undefined}
                  onClick={() => {
                    if (!locked) onAsk(row.version);
                  }}
                >
                  이 게시본으로 되돌리기
                </button>
              )}
            </div>
            {!current && confirming === row.version && (
              <RestoreConfirm
                row={row}
                pending={pending}
                onCancel={onCancel}
                onRestore={onRestore}
              />
            )}
          </li>
        );
      })}
    </ol>
  );
}
