'use client';

import { FieldError, TextField } from '@cf/ui';
import Link from 'next/link';
import { useId } from 'react';
import {
  BLOCK_BODY_MAX,
  BLOCK_IMAGES_MAX,
  BLOCK_TITLE_MAX,
  BLOCK_TYPE_LABELS,
  BLOCK_TYPES,
  FIT_NOTE_MAX,
  MODEL_HEIGHT_MAX,
  MODEL_HEIGHT_MIN,
  WORN_SIZE_MAX,
  toggleBlockImage,
  type ContentBlockFitForm,
  type ContentBlockForm,
  type ContentBlockType,
} from '@/lib/product/content-blocks';
import type { AdminProductMedia } from '@/lib/product/detail';
import { productSectionHref } from '@/lib/product/section';

const linkButton = 'w-fit text-sm text-muted-fg underline underline-offset-4 disabled:opacity-50';

/** 본문 입력(HTML 허용) — 글자 수를 보이고, 저장할 때 서버가 허용 목록으로 정제한다 */
function BodyField({
  label,
  value,
  onChange,
  errors,
  lang,
}: {
  label: string;
  value: string;
  onChange: (value: string) => void;
  errors: readonly string[];
  lang?: string;
}) {
  const id = useId();
  const invalid = errors.length > 0;
  return (
    <div className="flex flex-col gap-1">
      <label htmlFor={id} className="text-sm font-medium">
        {label}
      </label>
      <textarea
        id={id}
        lang={lang}
        rows={6}
        value={value}
        aria-invalid={invalid || undefined}
        aria-describedby={`${id}-count${invalid ? ` ${id}-error` : ''}`}
        onChange={(event) => onChange(event.currentTarget.value)}
        className="rounded-md border border-border bg-bg px-3 py-2 font-mono text-sm text-fg outline-none focus:ring-2 focus:ring-primary"
      />
      <p id={`${id}-count`} className="text-xs text-muted-fg">
        {value.length.toLocaleString('ko-KR')} / {BLOCK_BODY_MAX.toLocaleString('ko-KR')}자
      </p>
      <FieldError id={`${id}-error`} messages={errors} />
    </div>
  );
}

/** 이미지 고르기 — 이 상품의 추가 이미지 썸네일을 체크한다. 고른 순서가 고객 화면 순서다 */
function ImagePicker({
  productId,
  gallery,
  selected,
  onChange,
  errors,
}: {
  productId: string;
  gallery: readonly AdminProductMedia[];
  selected: readonly string[];
  onChange: (imageIds: string[]) => void;
  errors: readonly string[];
}) {
  const full = selected.length >= BLOCK_IMAGES_MAX;
  return (
    <fieldset className="flex min-w-0 flex-col gap-2">
      <legend className="mb-1 text-sm font-medium">
        이미지 (선택, {selected.length} / {BLOCK_IMAGES_MAX}장 — 고른 순서대로 보입니다)
      </legend>
      {gallery.length === 0 ? (
        <p className="text-sm text-muted-fg">
          고를 수 있는 추가 이미지가 없습니다. 먼저{' '}
          <Link
            href={productSectionHref(productId, 'images')}
            className="text-fg underline underline-offset-4"
          >
            이미지 수정
          </Link>
          에서 추가 이미지를 올려 주세요.
        </p>
      ) : (
        <ul className="flex flex-wrap gap-3">
          {gallery.map((media, galleryIndex) => {
            const order = selected.indexOf(media.imageId) + 1;
            return (
              <li key={media.imageId}>
                <label className="flex w-24 cursor-pointer flex-col gap-1 text-xs">
                  {/* 이미지 CDN 이 정해지지 않아 next/image 를 쓰지 않는다(상세와 같다) */}
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img
                    src={media.url}
                    alt={media.altText ?? `추가 이미지 ${galleryIndex + 1}`}
                    loading="lazy"
                    decoding="async"
                    className={
                      order > 0
                        ? 'aspect-square w-24 rounded-md bg-muted object-cover ring-2 ring-primary'
                        : 'aspect-square w-24 rounded-md bg-muted object-cover'
                    }
                  />
                  <span className="flex items-center gap-1.5">
                    <input
                      type="checkbox"
                      checked={order > 0}
                      disabled={order === 0 && full}
                      onChange={() => onChange(toggleBlockImage(selected, media.imageId))}
                      className="size-4 shrink-0 cursor-pointer accent-primary"
                    />
                    {order > 0 ? `${order}번째` : '고르기'}
                  </span>
                </label>
              </li>
            );
          })}
        </ul>
      )}
      <FieldError messages={errors} />
    </fieldset>
  );
}

function FitFields({
  fit,
  onChange,
  errorsOf,
}: {
  fit: ContentBlockFitForm;
  onChange: (patch: Partial<ContentBlockFitForm>) => void;
  errorsOf: (name: string) => string[];
}) {
  return (
    <fieldset className="flex min-w-0 flex-col gap-3 rounded-md bg-muted p-4">
      <legend className="px-1 text-sm font-medium">착용 정보 (모델이 입은 모습)</legend>
      <div className="flex flex-col gap-3 sm:flex-row sm:items-start">
        <TextField
          label={`모델 키 (cm, ${MODEL_HEIGHT_MIN}~${MODEL_HEIGHT_MAX})`}
          inputMode="numeric"
          value={fit.modelHeightCm}
          onChange={(event) => onChange({ modelHeightCm: event.currentTarget.value })}
          errors={errorsOf('fit.modelHeightCm')}
          className="sm:w-48"
        />
        <TextField
          label={`착용 사이즈 (${WORN_SIZE_MAX}자 이하, 예: M)`}
          value={fit.wornSize}
          onChange={(event) => onChange({ wornSize: event.currentTarget.value })}
          errors={errorsOf('fit.wornSize')}
          className="sm:w-56"
        />
      </div>
      <TextField
        label={`착용 메모 (선택, ${FIT_NOTE_MAX}자 이하)`}
        value={fit.note}
        onChange={(event) => onChange({ note: event.currentTarget.value })}
        errors={errorsOf('fit.note')}
      />
      <TextField
        label={`영문 착용 메모 (선택, ${FIT_NOTE_MAX}자 이하 — 비우면 영문 고객에게도 한국어 메모가 보입니다)`}
        lang="en"
        value={fit.noteEn}
        onChange={(event) => onChange({ noteEn: event.currentTarget.value })}
        errors={errorsOf('fit.noteEn')}
      />
    </fieldset>
  );
}

/**
 * 상세 콘텐츠 한 개의 칸(#826) — 유형 · 한/영 제목 · 한/영 본문 · 이미지 · (체형별 착용 정보면) 착용 정보 · 순서 · 지우기.
 * 유형을 바꿔도 입력한 착용 정보는 남지만, 체형별 착용 정보가 아닌 유형이면 보내지 않는다(`contentBlocksRequest`).
 */
export function ContentBlockFields({
  productId,
  block,
  index,
  count,
  gallery,
  errorsOf,
  onPatch,
  onMove,
  onRemove,
}: {
  productId: string;
  block: ContentBlockForm;
  index: number;
  count: number;
  gallery: readonly AdminProductMedia[];
  errorsOf: (key: string) => string[];
  onPatch: (patch: Partial<ContentBlockForm>) => void;
  onMove: (offset: -1 | 1) => void;
  onRemove: () => void;
}) {
  const id = useId();
  const at = (name: string) => errorsOf(`blocks.${index}.${name}`);
  const number = index + 1;
  return (
    <div
      role="group"
      aria-label={`상세 콘텐츠 ${number}`}
      className="flex flex-col gap-4 rounded-md border border-border p-4"
    >
      <div className="flex flex-col gap-3 sm:flex-row sm:items-start">
        <p className="text-sm font-semibold sm:pt-2.5">{number}번째</p>
        <div className="flex flex-col gap-1">
          <label htmlFor={`${id}-type`} className="text-sm font-medium">
            유형
          </label>
          <select
            id={`${id}-type`}
            value={block.type}
            onChange={(event) => onPatch({ type: event.currentTarget.value as ContentBlockType })}
            className="h-10 rounded-md border border-border bg-bg px-3"
          >
            {BLOCK_TYPES.map((type) => (
              <option key={type} value={type}>
                {BLOCK_TYPE_LABELS[type]}
              </option>
            ))}
          </select>
          <FieldError messages={at('type')} />
        </div>
      </div>
      <div className="flex flex-col gap-3 sm:flex-row sm:items-start">
        <TextField
          label={`제목 (${BLOCK_TITLE_MAX}자 이하)`}
          value={block.title}
          onChange={(event) => onPatch({ title: event.currentTarget.value })}
          errors={at('title')}
          className="sm:flex-1"
        />
        <TextField
          label={`영문 제목 (선택, ${BLOCK_TITLE_MAX}자 이하)`}
          lang="en"
          value={block.titleEn}
          onChange={(event) => onPatch({ titleEn: event.currentTarget.value })}
          errors={at('titleEn')}
          className="sm:flex-1"
        />
      </div>
      <BodyField
        label="본문 (선택, HTML 로 적을 수 있습니다)"
        value={block.bodyHtml}
        onChange={(bodyHtml) => onPatch({ bodyHtml })}
        errors={at('bodyHtml')}
      />
      <BodyField
        label="영문 본문 (선택 — 비우면 영문 고객에게도 한국어 본문이 보입니다)"
        lang="en"
        value={block.bodyHtmlEn}
        onChange={(bodyHtmlEn) => onPatch({ bodyHtmlEn })}
        errors={at('bodyHtmlEn')}
      />
      <ImagePicker
        productId={productId}
        gallery={gallery}
        selected={block.imageIds}
        onChange={(imageIds) => onPatch({ imageIds })}
        errors={at('imageIds')}
      />
      {block.type === 'FIT' && (
        <FitFields
          fit={block.fit}
          onChange={(patch) => onPatch({ fit: { ...block.fit, ...patch } })}
          errorsOf={at}
        />
      )}
      <div className="flex flex-wrap gap-4">
        <button
          type="button"
          disabled={index === 0}
          onClick={() => onMove(-1)}
          className={linkButton}
          aria-label={`상세 콘텐츠 ${number} 위로 옮기기`}
        >
          위로
        </button>
        <button
          type="button"
          disabled={index === count - 1}
          onClick={() => onMove(1)}
          className={linkButton}
          aria-label={`상세 콘텐츠 ${number} 아래로 옮기기`}
        >
          아래로
        </button>
        <button
          type="button"
          onClick={onRemove}
          className={linkButton}
          aria-label={`상세 콘텐츠 ${number} 지우기`}
        >
          지우기
        </button>
      </div>
    </div>
  );
}
