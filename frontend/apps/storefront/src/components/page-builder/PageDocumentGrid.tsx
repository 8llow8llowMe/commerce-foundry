import { cx, PageDocumentText, type HomeMediaSlot } from '@cf/ui';
import type { CSSProperties, ReactNode } from 'react';
import { ProductCard } from '@/components/product/ProductCard';
import type { ProductListItem } from '@/lib/catalog/types';
import { readPageDocumentBlocks, type PageDocumentBlock } from './page-document-grid';
import styles from './page-document-grid.module.css';
import { PageDocumentLookMedia } from './PageDocumentLookMedia';

type ReferencePreviews = {
  productsById?: ReadonlyMap<string, ProductListItem>;
  looksById?: ReadonlyMap<string, HomeMediaSlot>;
};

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
  const rendered = renderBlocks(blocks, previews);
  if (!rendered.length) return null;

  return (
    <div className={`${styles.viewport} font-sans text-fg`} data-page-document-grid="">
      <div className={styles.grid} data-page-document-lanes="">
        {rendered}
      </div>
    </div>
  );
}

function renderBlocks(blocks: PageDocumentBlock[], previews: ReferencePreviews) {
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

function renderContent(block: PageDocumentBlock, previews: ReferencePreviews): ReactNode {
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
    case 'product': {
      const product = previews.productsById?.get(block.productId);
      return product?.productId === block.productId ? <ProductCard product={product} /> : null;
    }
    case 'look': {
      const look = previews.looksById?.get(block.lookId);
      return look ? <PageDocumentLookMedia slot={look} /> : null;
    }
  }
}
