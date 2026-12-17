import { Button, Checkbox, FieldError, TextField } from '@cf/ui';
import { useEffect, useId, useRef, useState, useSyncExternalStore } from 'react';
import { imageAltProblem } from '@/app/grid-preview-prototype/grid-preview-draft';
import type {
  ImageAlt,
  ImageAltLocale,
  ImageBlock,
} from '@/app/grid-preview-prototype/grid-preview-model';
import { createPageImageUploadSession } from '@/app/grid-preview-prototype/page-image-upload';
import { formatBytes, IMAGE_ACCEPT, IMAGE_MAX_BYTES } from '@/lib/upload/image-upload';

/** 이미지 편집(FE-2)을 켠 실제 페이지만 만든다. 없으면 이미지 추가·교체·대체 텍스트 편집을 그리지 않는다 */
export type PageImageUploadTarget = {
  pageId: string;
  fetchImpl: typeof fetch;
  /** 올리는(확정 포함) 중인지. 켜짐과 꺼짐이 짝을 이루므로 부르는 화면은 개수를 센다 */
  onUploadingChange: (uploading: boolean) => void;
};

const UPLOAD_HINT = `JPG · PNG · WebP, ${formatBytes(IMAGE_MAX_BYTES)} 이하. 고르면 바로 올립니다.`;
const DECORATIVE_LABEL = '장식 이미지(대체 텍스트 없음)';
const PHASE_TEXT = { uploading: '이미지를 올리는 중…', confirming: '마무리 확인 중…' } as const;

const ALT_FIELDS = [
  { locale: 'ko', label: '국문 대체 텍스트' },
  { locale: 'en', label: '영문 대체 텍스트' },
] as const satisfies readonly { locale: ImageAltLocale; label: string }[];

/**
 * 페이지 이미지 파일 고르기 한 칸. 고르면 곧바로 검사 → 발급 → 스토리지 업로드 → 확정까지 하고 자산 ID를 `onAsset`으로 넘긴다.
 * 확정만 실패하면 "다시 확인"으로 같은 키를 한 번 더 확정한다(키는 화면에 없다). 칸이 사라지면 진행 중인 업로드를 취소한다.
 */
export function PageImageUploadField({
  label,
  target,
  disabled,
  successMessage,
  onAsset,
}: {
  label: string;
  target: PageImageUploadTarget;
  disabled: boolean;
  /** 성공했을 때 알림 영역(polite)에 남길 문구. 칸이 그대로 남는 교체에서만 쓴다 */
  successMessage?: string;
  onAsset: (assetId: string) => void;
}) {
  const id = useId();
  const [notice, setNotice] = useState<string | null>(null);
  const handlers = {
    onAsset: (assetId: string) => {
      if (successMessage) setNotice(successMessage);
      onAsset(assetId);
    },
    onUploadingChange: target.onUploadingChange,
  };
  const [session] = useState(() =>
    createPageImageUploadSession({ pageId: target.pageId, fetchImpl: target.fetchImpl }, handlers),
  );
  // 끝난 뒤의 콜백은 그때의 것을 부른다(올리는 동안 부모가 다시 그려도 옛 칸을 고치지 않게)
  useEffect(() => {
    session.update(handlers);
  });
  useEffect(() => () => session.dispose(), [session]);
  const state = useSyncExternalStore(session.subscribe, session.getState, session.getState);
  const working = state.phase !== 'idle';
  const off = disabled || working || state.coolingDown;
  const describedBy = [`${id}-hint`, state.error ? `${id}-error` : null].filter(Boolean).join(' ');

  return (
    <div className="flex min-w-0 flex-col gap-1">
      <label htmlFor={`${id}-file`} className="text-sm font-medium">
        {label}
      </label>
      <input
        id={`${id}-file`}
        type="file"
        accept={IMAGE_ACCEPT}
        disabled={off}
        aria-describedby={describedBy}
        aria-invalid={state.error ? true : undefined}
        onChange={(event) => {
          const picked = event.currentTarget.files?.[0];
          // 같은 파일을 다시 고를 수 있게 비운다
          event.currentTarget.value = '';
          if (picked) {
            setNotice(null);
            void session.upload(picked);
          }
        }}
        className="w-full max-w-full text-sm file:mr-3 file:h-11 file:border file:border-border file:bg-bg file:px-3 file:text-sm disabled:opacity-50 sm:w-fit"
      />
      <p id={`${id}-hint`} aria-live="polite" className="text-sm text-muted-fg">
        {state.phase === 'idle' ? (notice ?? UPLOAD_HINT) : PHASE_TEXT[state.phase]}
      </p>
      <FieldError id={`${id}-error`} messages={state.error ? [state.error] : []} />
      {state.canRetry && !working && (
        <div>
          <Button
            variant="secondary"
            className="h-11! rounded-none!"
            aria-label={`${label} 다시 확인`}
            aria-describedby={state.error ? `${id}-error` : undefined}
            disabled={disabled || state.coolingDown}
            onClick={() => void session.retry()}
          >
            다시 확인
          </Button>
        </div>
      )}
    </div>
  );
}

/**
 * 이미지 블록 편집(FE-2). 이미지 교체, 장식 이미지 여부, 의미 있는 이미지의 국문·영문 대체 텍스트를 바꾼다.
 * 장식 이미지면 대체 텍스트 칸을 숨기고 문서에 `alt`를 두지 않는다. 다시 의미 있는 이미지로 돌리면 직전에 쓴 값을 되살린다.
 * 대체 텍스트 검사는 판독과 같은 `imageAltProblem`이다. 입력은 그대로 두고 칸을 떠날 때 앞뒤 공백만 다듬는다.
 * 입력 중 표시는 앞뒤 공백을 다듬은 값으로 보고(칸을 떠나면 다듬어지므로), "비어 있음"은 칸을 한 번 떠난 뒤부터 보인다.
 * 저장 막기는 다듬지 않은 원래 규칙(`draftContentProblem`)이 맡는다.
 */
export function PageImageBlockFields({
  label,
  block,
  target,
  disabled,
  onAssetChange,
  onDecorativeChange,
  onAltChange,
}: {
  label: string;
  block: ImageBlock;
  target: PageImageUploadTarget;
  disabled: boolean;
  onAssetChange: (assetId: string) => void;
  onDecorativeChange: (decorative: boolean, alt?: ImageAlt) => void;
  onAltChange: (locale: ImageAltLocale, text: string) => void;
}) {
  const id = useId();
  const lastAlt = useRef<ImageAlt | null>(null);
  const [touched, setTouched] = useState<Record<ImageAltLocale, boolean>>({
    ko: false,
    en: false,
  });

  return (
    <fieldset aria-label={`${label} 이미지 편집`} className="grid min-w-0 gap-3 bg-muted p-3">
      <PageImageUploadField
        label={`${label} 이미지 교체`}
        target={target}
        disabled={disabled}
        successMessage="이미지를 교체했습니다."
        onAsset={onAssetChange}
      />
      <div className="grid gap-1">
        <Checkbox
          label={DECORATIVE_LABEL}
          aria-label={`${label} ${DECORATIVE_LABEL}`}
          aria-describedby={`${id}-decorative`}
          checked={block.decorative}
          disabled={disabled}
          onChange={(event) => {
            if (event.currentTarget.checked) {
              if (!block.decorative) lastAlt.current = block.alt;
              onDecorativeChange(true);
            } else {
              onDecorativeChange(false, lastAlt.current ?? undefined);
            }
          }}
        />
        <p id={`${id}-decorative`} className="text-sm text-muted-fg">
          꾸밈용 이미지만 장식으로 표시합니다. 내용을 전하는 이미지라면 국문·영문 대체 텍스트를 모두
          입력해 주세요.
        </p>
      </div>
      {!block.decorative &&
        ALT_FIELDS.map(({ locale, label: fieldLabel }) => {
          const value = block.alt[locale];
          const trimmed = value.trim();
          const problem =
            trimmed === ''
              ? touched[locale]
                ? imageAltProblem(trimmed)
                : null
              : imageAltProblem(trimmed);
          return (
            <TextField
              key={locale}
              label={`${label} ${fieldLabel}`}
              lang={locale}
              value={value}
              readOnly={disabled}
              errors={problem ? [problem] : []}
              onChange={(event) => onAltChange(locale, event.currentTarget.value)}
              onBlur={(event) => {
                setTouched((current) =>
                  current[locale] ? current : { ...current, [locale]: true },
                );
                const next = event.currentTarget.value.trim();
                if (next !== value) onAltChange(locale, next);
              }}
            />
          );
        })}
      <p className="min-w-0 text-sm text-muted-fg">
        자산 ID <span className="font-mono text-xs break-all">{block.assetId}</span>
      </p>
    </fieldset>
  );
}
