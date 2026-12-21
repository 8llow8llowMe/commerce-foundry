import { TextField, type PageDocumentHeroTitle } from '@cf/ui';
import { useState } from 'react';
import { heroTitleProblem } from '@/app/grid-preview-prototype/grid-preview-draft';
import type { HeroBlock, ManagedImage } from '@/app/grid-preview-prototype/grid-preview-model';

const TITLE_FIELDS = [
  { locale: 'ko', label: '국문 제목' },
  { locale: 'en', label: '영문 제목' },
] as const;

export function HeroBlockFields({
  label,
  block,
  disabled,
  images,
  onTitleChange,
  onImageChange,
}: {
  label: string;
  block: HeroBlock;
  disabled: boolean;
  images: ManagedImage[] | null;
  onTitleChange: (locale: keyof PageDocumentHeroTitle, title: string) => void;
  onImageChange: (image: ManagedImage | undefined) => void;
}) {
  const [touchedKorean, setTouchedKorean] = useState(false);
  const selected = block.image;
  const options =
    images && selected
      ? [selected, ...images.filter(({ assetId }) => assetId !== selected.assetId)]
      : images;

  return (
    <fieldset aria-label={`${label} 편집`} className="grid min-w-0 gap-3 bg-muted p-3">
      {TITLE_FIELDS.map(({ locale, label: fieldLabel }) => {
        const required = locale === 'ko';
        const value = block.title[locale] ?? '';
        const problem =
          value !== '' || (required && touchedKorean) ? heroTitleProblem(value, required) : null;
        return (
          <TextField
            key={locale}
            label={`${label} ${fieldLabel}`}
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
