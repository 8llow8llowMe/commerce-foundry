import { cx, PageDocumentText } from '@cf/ui';
import type { CSSProperties } from 'react';
import { isPositiveLong } from '@/app/grid-preview-prototype/grid-preview-draft';
import type { Block, EditorBlock } from '@/app/grid-preview-prototype/grid-preview-model';
import { PageImagePreview } from '@/app/grid-preview-prototype/PageImagePreview';
import styles from './grid-preview.module.css';

export function GridPreview({
  items,
  width,
  layout,
}: {
  items: EditorBlock[];
  width: number | null;
  layout?: 'desktop' | 'mobile';
}) {
  return (
    <div
      className={cx(styles.viewport, 'mx-auto w-full max-w-full bg-muted')}
      style={{ width: width ?? undefined }}
      data-preview-layout={layout}
      data-testid="grid-preview-viewport"
    >
      <div className={styles.grid} data-testid="grid-preview-grid">
        {items.map(({ key, block }) => (
          <PreviewBlock key={key} block={block} blockKey={key} />
        ))}
      </div>
    </div>
  );
}

function PreviewBlock({ block, blockKey }: { block: Block; blockKey?: string }) {
  const spanStyle = {
    '--desktop-span': block.desktopSpan,
    '--mobile-span': block.mobileSpan,
  } as CSSProperties;

  return (
    <div
      data-block-key={blockKey}
      data-block-type={block.type}
      style={spanStyle}
      className={cx(
        styles.block,
        'rounded-none',
        block.type === 'group' ? 'bg-accent text-accent-fg' : 'bg-bg',
      )}
    >
      <BlockContent block={block} />
    </div>
  );
}

function BlockContent({ block }: { block: Block }) {
  switch (block.type) {
    case 'group':
      return (
        <>
          <p className="sr-only">그룹</p>
          <div className={styles.grid} data-testid="grid-preview-group-grid">
            {block.children.map((child, index) => (
              <PreviewBlock key={index} block={child} />
            ))}
          </div>
        </>
      );
    case 'text':
      return <PageDocumentText runs={block.runs} />;
    case 'product':
    case 'look':
      return (
        <>
          <p className="font-semibold">{block.type === 'product' ? '상품' : '룩'}</p>
          <p className="font-mono text-xs text-muted-fg">
            {block.type === 'product'
              ? block.productId
              : isPositiveLong(block.lookId)
                ? block.lookId
                : '룩 ID 확인 필요'}
          </p>
        </>
      );
    case 'image':
      return <PageImagePreview block={block} />;
  }
}
