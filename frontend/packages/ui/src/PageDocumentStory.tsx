import type { ReactNode } from 'react';
import type { PageDocumentHeroTitle } from './PageDocumentHero';

export const pageDocumentStoryBodyLimit = 2048;

export type PageDocumentStoryBody = { ko: string; en?: string };

export function isPageDocumentStoryBody(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    value.length <= pageDocumentStoryBodyLimit &&
    !/(?!\n)[<>\p{Cc}\p{Cf}\p{Cs}]/u.test(value) &&
    /[^\n\p{Z}\p{M}\u115f\u1160\u3164\uffa0\u2800]/u.test(value)
  );
}

export function readPageDocumentStoryBody(value: unknown): PageDocumentStoryBody | null {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return null;
  const keys = Object.keys(value);
  if (!keys.includes('ko') || keys.some((key) => key !== 'ko' && key !== 'en')) return null;

  const { ko, en } = value as Record<string, unknown>;
  if (!isPageDocumentStoryBody(ko)) return null;
  if (!keys.includes('en')) return { ko };
  return isPageDocumentStoryBody(en) ? { ko, en } : null;
}

/** 전시 스토리의 가운데 정렬 구성과 제목·본문 토큰을 페이지 그리드의 칸 너비에 맞춰 적용한다. */
export function PageDocumentStory({
  title,
  body,
  locale = 'ko',
  media,
}: {
  title: PageDocumentHeroTitle;
  body: PageDocumentStoryBody;
  locale?: string;
  media?: ReactNode;
}) {
  const titleLang = locale === 'en' && title.en ? 'en' : 'ko';
  const bodyLang = locale === 'en' && body.en ? 'en' : 'ko';

  return (
    <section data-page-document-story="" className="@container/page-story bg-bg text-fg">
      <div className="grid gap-6 px-[min(1rem,5cqi)] py-8 @min-[40rem]/page-story:gap-12 @min-[40rem]/page-story:px-8 @min-[40rem]/page-story:py-12">
        <div className="mx-auto grid w-full max-w-prose min-w-0 gap-4 text-center">
          <h2
            lang={titleLang}
            className="line-clamp-2 font-display text-[clamp(1rem,8cqi,1.75rem)] leading-tight font-light wrap-anywhere @min-[40rem]/page-story:text-5xl"
          >
            {title[titleLang]}
          </h2>
          <p
            lang={bodyLang}
            className="font-serif text-base leading-8 wrap-anywhere whitespace-pre-line"
          >
            {body[bodyLang]}
          </p>
        </div>
        {media && <div className="mx-auto w-full max-w-3xl min-w-0">{media}</div>}
      </div>
    </section>
  );
}
