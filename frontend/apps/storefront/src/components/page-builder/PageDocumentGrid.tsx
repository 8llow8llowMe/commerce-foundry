import {
  cx,
  PageDocumentDetail,
  PageDocumentHero,
  PageDocumentSpacer,
  PageDocumentStory,
  PageDocumentText,
  type HomeMediaSlot,
  type Locale,
} from '@cf/ui';
import type { CSSProperties, ReactNode } from 'react';
import { ProductCard } from '@/components/product/ProductCard';
import type { ProductListItem } from '@/lib/catalog/types';
import { pageImageSrc } from '@/lib/page-document/image-path';
import {
  readPageDocumentBlocks,
  type PageDocumentBlock,
  type PageDocumentImageContent,
} from './page-document-grid';
import styles from './page-document-grid.module.css';
import { PageDocumentImage } from './PageDocumentImage';
import { PageDocumentLookMedia } from './PageDocumentLookMedia';

type ReferencePreviews = {
  productsById?: ReadonlyMap<string, ProductListItem>;
  looksById?: ReadonlyMap<string, HomeMediaSlot>;
  /** 게시 페이지 slug. 이미지 주소를 만든다 — 없으면(단독 미리보기) 이미지 블록을 그리지 않는다 */
  slug?: string;
  /** 페이지 콘텐츠와 이미지 대체 텍스트 언어. 없으면 이미지를 그리지 않는다 */
  locale?: Locale;
};

/** 한 번 그리는 동안의 상태. 문서 순서의 첫 이미지만 eager 로 읽는다 */
type RenderState = ReferencePreviews & { imageSeen: boolean };

/** 주입된 미리보기 자료로 페이지 문서를 서버에서 그린다. */
export function PageDocumentGrid({
  documentJson,
  ...previews
}: ReferencePreviews & { documentJson: string }) {
  return <PageDocumentBlocksGrid blocks={readPageDocumentBlocks(documentJson)} {...previews} />;
}

export function PageDocumentBlocksGrid({
  blocks,
  ...previews
}: ReferencePreviews & { blocks: PageDocumentBlock[] }) {
  const rendered = renderBlocks(blocks, { ...previews, imageSeen: false });
  if (!rendered.length) return null;

  return (
    <div className={`${styles.viewport} font-sans text-fg`} data-page-document-grid="">
      <div className={styles.grid} data-page-document-lanes="">
        {rendered}
      </div>
    </div>
  );
}

function renderBlocks(blocks: PageDocumentBlock[], previews: RenderState) {
  return blocks.flatMap((block, index) => {
    const content = renderContent(block, previews);
    if (content === null) return [];

    const spanStyle = {
      '--desktop-span': block.desktopSpan,
      '--mobile-span': block.mobileSpan,
    } as CSSProperties;
    const referenceId =
      block.type === 'product' ? block.productId : block.type === 'look' ? block.lookId : undefined;

    return (
      <div
        key={index}
        className={cx(styles.block, 'rounded-none')}
        data-block-type={block.type}
        data-reference-id={referenceId}
        style={spanStyle}
      >
        {content}
      </div>
    );
  });
}

function renderContent(block: PageDocumentBlock, previews: RenderState): ReactNode {
  switch (block.type) {
    case 'group': {
      const children = renderBlocks(block.children, previews);
      return children.length ? (
        <div className={styles.grid} data-page-document-lanes="">
          {children}
        </div>
      ) : null;
    }
    case 'text':
      return <PageDocumentText runs={block.runs} />;
    case 'spacer':
      return <PageDocumentSpacer size={block.size} />;
    case 'hero':
      return (
        <PageDocumentHero
          title={block.title}
          locale={previews.locale}
          media={block.image && renderPageImage(block.image, previews)}
        />
      );
    case 'story':
    case 'detail': {
      const Editorial = block.type === 'story' ? PageDocumentStory : PageDocumentDetail;
      return (
        <Editorial
          title={block.title}
          body={block.body}
          locale={previews.locale}
          media={block.image && renderPageImage(block.image, previews)}
        />
      );
    }
    case 'product': {
      const product = previews.productsById?.get(block.productId);
      return product?.productId === block.productId ? <ProductCard product={product} /> : null;
    }
    case 'look': {
      const look = previews.looksById?.get(block.lookId);
      return look ? <PageDocumentLookMedia slot={look} /> : null;
    }
    case 'image':
      return renderPageImage(block, previews);
  }
}

function renderPageImage(image: PageDocumentImageContent, previews: RenderState) {
  const { slug, locale } = previews;
  const src = slug && locale ? pageImageSrc(slug, image.assetId) : null;
  if (!src || !locale) return null;
  const eager = !previews.imageSeen;
  previews.imageSeen = true;
  return (
    <PageDocumentImage src={src} alt={image.decorative ? null : image.alt[locale]} eager={eager} />
  );
}
