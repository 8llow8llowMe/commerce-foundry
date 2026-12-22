import { cx, FieldError, TextField, type Locale } from '@cf/ui';
import { useId, useState } from 'react';
import {
  heroTitleProblem,
  localizedBodyProblem,
} from '@/app/grid-preview-prototype/grid-preview-draft';
import type { LocalizedBlock, ManagedImage } from '@/app/grid-preview-prototype/grid-preview-model';

const LANGUAGES = [
  { locale: 'ko', label: '국문' },
  { locale: 'en', label: '영문' },
] as const;

export function LocalizedBlockFields({
  label,
  block,
  disabled,
  images,
  onTitleChange,
  onBodyChange,
  onImageChange,
}: {
  label: string;
  block: LocalizedBlock;
  disabled: boolean;
  images: ManagedImage[] | null;
  onTitleChange: (locale: Locale, title: string) => void;
  onBodyChange: (locale: Locale, body: string) => void;
  onImageChange: (image: ManagedImage | undefined) => void;
}) {
  const [touchedKorean, setTouchedKorean] = useState(false);
  const [touchedKoreanBody, setTouchedKoreanBody] = useState(false);
  const bodyId = useId();
  const selected = block.image;
  const options =
    images && selected
      ? [selected, ...images.filter(({ assetId }) => assetId !== selected.assetId)]
      : images;

  return (
    <fieldset aria-label={`${label} 편집`} className="grid min-w-0 gap-3 bg-muted p-3">
      {LANGUAGES.map(({ locale, label: language }) => {
        const required = locale === 'ko';
        const value = block.title[locale] ?? '';
        const problem =
          value !== '' || (required && touchedKorean) ? heroTitleProblem(value, required) : null;
        return (
          <TextField
            key={locale}
            label={`${label} ${language} 제목`}
            lang={locale}
            value={value}
            required={required}
            readOnly={disabled}
            errors={problem ? [problem] : []}
            onBlur={required ? () => setTouchedKorean(true) : undefined}
            onChange={(event) => onTitleChange(locale, event.currentTarget.value)}
          />
        );
      })}
      {block.type !== 'hero' &&
        LANGUAGES.map(({ locale, label: language }) => {
          const required = locale === 'ko';
          const value = block.body[locale] ?? '';
          const problem =
            value !== '' || (required && touchedKoreanBody)
              ? localizedBodyProblem(value, required)
              : null;
          const id = `${bodyId}-${locale}`;
          return (
            <div key={locale} className="grid min-w-0 gap-1">
              <label htmlFor={id} className="text-sm font-medium">
                {label} {language} 본문
              </label>
              <textarea
                id={id}
                lang={locale}
                value={value}
                rows={4}
                required={required}
                readOnly={disabled}
                aria-invalid={!!problem || undefined}
                aria-describedby={problem ? `${id}-error` : undefined}
                className={cx(
                  'w-full resize-y border bg-bg px-2 py-1 text-sm',
                  problem ? 'border-danger' : 'border-border',
                )}
                onBlur={required ? () => setTouchedKoreanBody(true) : undefined}
                onChange={(event) => onBodyChange(locale, event.currentTarget.value)}
              />
              <FieldError id={`${id}-error`} messages={problem ? [problem] : []} />
            </div>
          );
        })}
      {options && (
        <label className="grid gap-1 text-sm font-medium">
          {label} 이미지
          <select
            aria-label={`${label} 이미지`}
            value={selected?.assetId ?? ''}
            disabled={disabled || options.length === 0}
            className="h-11 min-w-0 border border-border bg-bg px-2"
            onChange={(event) => {
              const { value } = event.currentTarget;
              const image = options.find(({ assetId }) => assetId === value);
              if (image || value === '') onImageChange(image);
            }}
          >
            <option value="">이미지 없음</option>
            {options.map((image) => (
              <option key={image.assetId} value={image.assetId}>
                {image.decorative ? '장식 이미지' : image.alt.ko} · {image.assetId}
              </option>
            ))}
          </select>
        </label>
      )}
    </fieldset>
  );
}
