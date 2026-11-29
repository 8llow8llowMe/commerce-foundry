import { sanitizeProductHtml } from '@cf/sanitize';
import { cx } from '@cf/ui';
import { PRODUCT_HTML_CLASS } from '@/lib/catalog/product-html';
import type { ContentBlockFit, ProductContentBlock, ProductImage } from '@/lib/catalog/types';
import { fill } from '@/lib/i18n/format';
import type { Dictionary } from '@/lib/i18n/dictionaries';

/**
 * 상품 상세 콘텐츠 블록(#60 · BE #810) — 제작 공정 · 소재 · 체형별 착용 정보. 서버 순서 그대로 한 블록씩 섹션으로 그린다.
 * 상세 구성은 가격이 아니라 블록 유무로 갈린다: 블록이 없으면(빈 배열 · 필드 없는 구버전 응답) 아무것도 그리지 않는다.
 *
 * - 유형 이름(`type.name`)은 서버가 로케일로 고른 값을 제목 위 작은 글씨로, 블록 `title` 은 섹션 제목(h2)이다. 둘 다 평문이다.
 * - `bodyHtml` 은 서버가 정제해 저장했지만 상세 설명과 같이 서버 컴포넌트에서 `sanitizeProductHtml` 을 다시 거쳐 넣는다.
 * - 착용 정보(`fit`)는 유형 코드가 아니라 값이 있는지로 그린다. 모델 키 · 착용 사이즈를 사실 줄로, 메모는 그 아래에 둔다.
 * - 이미지는 고정 4:5 · 각진 모서리(갤러리와 같다). 영상은 계약상 오지 않지만 오면 거른다. 이미지는 블록 제목이 문맥을 주므로
 *   대체 텍스트가 없으면 빈 alt(장식)로 둔다.
 * - 모바일은 세로로 쌓고, PC 는 글(5열) | 이미지(7열) 두 칸이다. 이미지가 없는 블록은 상세 설명처럼 가운데 한 칸이다.
 */
export function ProductContentBlocks({
  blocks,
  labels,
}: {
  blocks: readonly ProductContentBlock[] | undefined;
  labels: Dictionary['product']['contentBlocks'];
}) {
  if (!blocks || blocks.length === 0) return null;

  return (
    <div className="mt-24 flex flex-col gap-20 lg:mt-32 lg:gap-28">
      {blocks.map((block, index) => (
        <ContentBlock
          key={index}
          block={block}
          headingId={`content-block-${index}`}
          labels={labels}
        />
      ))}
    </div>
  );
}

function ContentBlock({
  block,
  headingId,
  labels,
}: {
  block: ProductContentBlock;
  headingId: string;
  labels: Dictionary['product']['contentBlocks'];
}) {
  const images = (block.images ?? []).filter((image) => image.mediaType !== 'VIDEO');
  const body = block.bodyHtml ? sanitizeProductHtml(block.bodyHtml) : '';
  const hasBody = body.trim().length > 0;

  return (
    <section
      aria-labelledby={headingId}
      className={
        images.length > 0
          ? 'lg:grid lg:grid-cols-12 lg:items-start lg:gap-x-12'
          : 'mx-auto max-w-3xl'
      }
    >
      <div className={images.length > 0 ? 'lg:col-span-5' : undefined}>
        <p className="text-sm text-muted-fg">{block.type.name}</p>
        <h2 id={headingId} className="mt-2 font-serif text-2xl leading-snug">
          {block.title}
        </h2>
        {block.fit && <FitFacts fit={block.fit} labels={labels} />}
        {hasBody && (
          <div
            className={cx('mt-6', PRODUCT_HTML_CLASS)}
            // 서버에서 허용 목록으로 거른 HTML 만 넣는다 (@cf/sanitize)
            dangerouslySetInnerHTML={{ __html: body }}
          />
        )}
      </div>

      {images.length > 0 && (
        <div
          className={cx(
            'mt-8 grid gap-2 lg:col-span-7 lg:mt-0',
            images.length > 1 && 'grid-cols-2',
          )}
        >
          {images.map((image) => (
            <BlockImage key={image.imageId} image={image} />
          ))}
        </div>
      )}
    </section>
  );
}

/** 모델 키 · 착용 사이즈를 사실 줄로, 메모는 그 아래 평문으로 */
function FitFacts({
  fit,
  labels,
}: {
  fit: ContentBlockFit;
  labels: Dictionary['product']['contentBlocks'];
}) {
  return (
    <div className="mt-6">
      <dl className="flex flex-wrap gap-x-10 gap-y-3 border-y border-border py-4">
        <div>
          <dt className="text-xs text-muted-fg">{labels.modelHeight}</dt>
          <dd className="mt-1 font-serif text-xl">
            {fill(labels.heightValue, { height: fit.modelHeightCm })}
          </dd>
        </div>
        <div>
          <dt className="text-xs text-muted-fg">{labels.wornSize}</dt>
          <dd className="mt-1 font-serif text-xl">{fit.wornSize}</dd>
        </div>
      </dl>
      {fit.note && <p className="mt-4 text-sm leading-7 whitespace-pre-line">{fit.note}</p>}
    </div>
  );
}

function BlockImage({ image }: { image: ProductImage }) {
  return (
    <div className="aspect-[4/5] overflow-hidden bg-muted">
      {/* 이미지 CDN 이 정해지지 않아 next/image 를 아직 쓰지 않는다 (상품 화면과 같다) */}
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img
        src={image.url}
        alt={image.altText ?? ''}
        width={image.width ?? undefined}
        height={image.height ?? undefined}
        loading="lazy"
        decoding="async"
        className="size-full object-cover"
      />
    </div>
  );
}
