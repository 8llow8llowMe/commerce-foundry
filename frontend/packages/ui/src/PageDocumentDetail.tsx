import type { ReactNode } from 'react';
import type { PageDocumentHeroTitle } from './PageDocumentHero';
import type { PageDocumentStoryBody } from './PageDocumentStory';

/** 전시 디테일의 정적 클로즈업과 제작 설명을 페이지 그리드에 표시한다. */
export function PageDocumentDetail({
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
  const copy = (
    <p
      lang={bodyLang}
      data-page-document-detail-copy=""
      className="font-serif text-base leading-7 wrap-anywhere whitespace-pre-line"
    >
      {body[bodyLang]}
    </p>
  );

  return (
    <section data-page-document-detail="" className="@container/page-detail bg-bg text-fg">
      <div className="grid gap-6 px-[min(1rem,5cqi)] py-8 @min-[40rem]/page-detail:gap-10 @min-[40rem]/page-detail:px-8 @min-[40rem]/page-detail:py-12">
        <h2
          lang={titleLang}
          className="mx-auto line-clamp-2 w-full max-w-4xl text-center font-display text-[clamp(1rem,12cqi,2.5rem)] leading-none font-light wrap-anywhere @min-[40rem]/page-detail:text-[clamp(4.5rem,6cqi,6rem)]"
        >
          {title[titleLang]}
        </h2>
        {media ? (
          <figure className="mx-auto grid w-full min-w-0 max-w-5xl items-center gap-5 @min-[40rem]/page-detail:grid-cols-[minmax(0,4fr)_minmax(0,3fr)] @min-[40rem]/page-detail:gap-10">
            <div
              data-page-document-detail-media=""
              className="relative aspect-[3/4] min-w-0 bg-muted"
            >
              <div className="absolute inset-0 overflow-auto [&>div]:min-h-full [&>div]:content-center [&_img]:absolute [&_img]:inset-0 [&_img]:size-full [&_img]:object-cover">
                {media}
              </div>
            </div>
            <figcaption className="min-w-0">{copy}</figcaption>
          </figure>
        ) : (
          <div className="mx-auto w-full min-w-0 max-w-prose">{copy}</div>
        )}
      </div>
    </section>
  );
}
