import {
  cx,
  isPageDocumentHeroHeading,
  isPageDocumentStoryBody,
  PageDocumentDetail,
  PageDocumentHero,
  PageDocumentSpacer,
  PageDocumentStory,
  PageDocumentText,
  type Locale,
} from '@cf/ui';
import type { CSSProperties } from 'react';
import { isPositiveLong } from '@/app/grid-preview-prototype/grid-preview-draft';
import {
  childKeysOf,
  type Block,
  type ChildKey,
  type EditorBlock,
} from '@/app/grid-preview-prototype/grid-preview-model';
import { PageImagePreview } from '@/app/grid-preview-prototype/PageImagePreview';
import styles from './grid-preview.module.css';

export function GridPreview({
  items,
  width,
  layout,
  locale = 'ko',
}: {
  items: EditorBlock[];
  width: number | null;
  layout?: 'desktop' | 'mobile';
  locale?: Locale;
}) {
  return (
    <div
      className={cx(styles.viewport, 'mx-auto w-full max-w-full bg-muted')}
      style={{ width: width ?? undefined }}
      data-preview-layout={layout}
      data-testid="grid-preview-viewport"
    >
      <div className={styles.grid} data-testid="grid-preview-grid">
        {items.map((item) => (
          <PreviewBlock
            key={item.key}
            block={item.block}
            blockKey={item.key}
            childKeys={childKeysOf(item)}
            locale={locale}
          />
        ))}
      </div>
    </div>
  );
}

/** `childKeys`는 하위 블록의 고정 키다. 앞 형제를 지워도 이미지 미리보기를 다시 부르지 않게 위치 대신 키로 그린다 */
function PreviewBlock({
  block,
  blockKey,
  childKeys,
  locale,
}: {
  block: Block;
  blockKey?: string;
  childKeys: readonly ChildKey[];
  locale: Locale;
}) {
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
        block.type !== 'spacer' && (block.type === 'group' ? 'bg-accent text-accent-fg' : 'bg-bg'),
      )}
    >
      <BlockContent block={block} childKeys={childKeys} locale={locale} />
    </div>
  );
}

function BlockContent({
  block,
  childKeys,
  locale,
}: {
  block: Block;
  childKeys: readonly ChildKey[];
  locale: Locale;
}) {
  switch (block.type) {
    case 'group':
      return (
        <>
          <p className="sr-only">그룹</p>
          <div className={styles.grid} data-testid="grid-preview-group-grid">
            {block.children.map((child, index) => (
              <PreviewBlock
                key={childKeys[index]?.key ?? index}
                block={child}
                childKeys={childKeys[index]?.children ?? []}
                locale={locale}
              />
            ))}
          </div>
        </>
      );
    case 'text':
      return <PageDocumentText runs={block.runs} />;
    case 'spacer':
      return <PageDocumentSpacer size={block.size} />;
    case 'hero':
      return (
        <PageDocumentHero
          title={isPageDocumentHeroHeading(block.title.en) ? block.title : { ko: block.title.ko }}
          locale={locale}
          media={block.image ? <PageImagePreview block={block.image} locale={locale} /> : undefined}
        />
      );
    case 'story':
    case 'detail': {
      const LocalizedSection = block.type === 'detail' ? PageDocumentDetail : PageDocumentStory;
      return (
        <LocalizedSection
          title={isPageDocumentHeroHeading(block.title.en) ? block.title : { ko: block.title.ko }}
          body={isPageDocumentStoryBody(block.body.en) ? block.body : { ko: block.body.ko }}
          locale={locale}
          media={block.image ? <PageImagePreview block={block.image} locale={locale} /> : undefined}
        />
      );
    }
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
