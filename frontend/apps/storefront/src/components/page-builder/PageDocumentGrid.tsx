import { cx, type HomeMediaSlot } from '@cf/ui';
import { Fragment, type CSSProperties, type ReactNode } from 'react';
import { MediaFrame } from '@/components/home/MediaFrame';
import { ProductCard } from '@/components/product/ProductCard';
import type { ProductListItem } from '@/lib/catalog/types';
import { readPageDocumentBlocks, type PageDocumentBlock } from './page-document-grid';
import styles from './page-document-grid.module.css';

type ReferencePreviews = {
  productsById?: ReadonlyMap<string, ProductListItem>;
  looksById?: ReadonlyMap<string, HomeMediaSlot>;
};

type TextRuns = Extract<PageDocumentBlock, { type: 'text' }>['runs'];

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
      return <p className="text-base leading-normal">{renderTextRuns(block.runs)}</p>;
    case 'product': {
      const product = previews.productsById?.get(block.productId);
      return product?.productId === block.productId ? <ProductCard product={product} /> : null;
    }
    case 'look': {
      const look = previews.looksById?.get(block.lookId);
      return look ? <MediaFrame slot={look} className="aspect-[3/4]" /> : null;
    }
  }
}

function renderTextRuns(runs: TextRuns) {
  // 굵기가 바뀌어도 연속된 기울임꼴 구간을 한 구절로 판단한다(#57).
  const segments: { italic: boolean; runs: TextRuns }[] = [];
  for (const run of runs) {
    const italic = run.marks.includes('italic');
    const previous = segments.at(-1);
    if (previous?.italic === italic) {
      previous.runs.push(run);
    } else {
      segments.push({ italic, runs: [run] });
    }
  }

  return segments.map(({ italic, runs }, index) => {
    const emphasize =
      italic &&
      runs
        .map(({ text }) => text)
        .join('')
        .split(/\s+/)
        .filter((word) => /[\p{L}\p{N}]/u.test(word)).length >= 2;
    const content = runs.map(({ text, marks }, runIndex) =>
      marks.includes('bold') ? <strong key={runIndex}>{text}</strong> : text,
    );
    return <Fragment key={index}>{emphasize ? <em>{content}</em> : content}</Fragment>;
  });
}
