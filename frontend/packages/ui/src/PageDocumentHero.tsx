import type { ReactNode } from 'react';
import { cx } from './cx';

export const pageDocumentHeroTitleLimit = 100;

export type PageDocumentHeroTitle = { ko: string; en?: string };

export function isPageDocumentHeroHeading(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    value.length <= pageDocumentHeroTitleLimit &&
    !/[<>\p{Cc}\p{Cf}\p{Cs}]/u.test(value) &&
    /[^\p{Z}\p{M}\u115f\u1160\u3164\uffa0\u2800]/u.test(value)
  );
}

export function readPageDocumentHeroTitle(value: unknown): PageDocumentHeroTitle | null {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return null;

  const keys = Object.keys(value);
  if (!keys.includes('ko') || keys.some((key) => key !== 'ko' && key !== 'en')) return null;

  const { ko, en } = value as Record<string, unknown>;
  if (!isPageDocumentHeroHeading(ko)) return null;
  if (!keys.includes('en')) return { ko };
  return isPageDocumentHeroHeading(en) ? { ko, en } : null;
}

/** 전시 히어로의 고정 색·타이포를 사용하고, 페이지 그리드에 배정된 폭으로 배치를 선택한다. */
export function PageDocumentHero({
  title,
  locale = 'ko',
  media,
}: {
  title: PageDocumentHeroTitle;
  locale?: string;
  media?: ReactNode;
}) {
  const language = locale === 'en' && title.en ? 'en' : 'ko';
  const heading = language === 'en' ? title.en : title.ko;

  return (
    <div data-page-document-hero="" className="@container/page-hero bg-accent text-accent-fg">
      <div
        className={cx('grid items-center', Boolean(media) && '@min-[40rem]/page-hero:grid-cols-2')}
      >
        {media && <div className="min-w-0 @min-[40rem]/page-hero:order-2">{media}</div>}
        <div className="min-w-0 px-[min(1rem,5cqi)] py-8 @min-[40rem]/page-hero:px-8 @min-[40rem]/page-hero:py-12">
          <h2
            lang={language}
            className="line-clamp-2 font-display text-[clamp(0.875rem,6cqi,1.5rem)] leading-tight font-light wrap-anywhere tracking-tight @min-[40rem]/page-hero:text-4xl"
          >
            {heading}
          </h2>
        </div>
      </div>
    </div>
  );
}
