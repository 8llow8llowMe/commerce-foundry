import { Button } from '@cf/ui';
import { createContext, useContext, useEffect, useSyncExternalStore } from 'react';
import type { ImageBlock } from '@/app/grid-preview-prototype/grid-preview-model';
import type { PageImagePreviewStore } from '@/app/grid-preview-prototype/page-image-preview';

/** 실제 페이지 편집기만 제공한다. 없으면(합성 프로토타입) 이미지를 부르지 않고 자리만 표시한다 */
export type PageImagePreviewSource = { store: PageImagePreviewStore; pageId: string };

export const PageImagePreviewContext = createContext<PageImagePreviewSource | null>(null);

/** 어드민은 한국어 화면이라 의미 있는 이미지는 국문 대체 텍스트를 쓴다. 장식 이미지는 빈 alt다 */
/** 편집 중 국문 대체 텍스트가 아직 비어 있는 의미 있는 이미지를 가리키는 이름 */
const UNNAMED_IMAGE = '대체 텍스트 미입력 이미지';

export function previewAltOf(block: ImageBlock): string {
  if (block.decorative) return '';
  return block.alt.ko.trim() === '' ? UNNAMED_IMAGE : block.alt.ko;
}

const BOX = 'flex min-h-24 flex-col items-start justify-center gap-2 p-3 text-sm';

/** 미리보기 그리드의 이미지 칸. 칸 수와 순서는 감싸는 블록이 맡는다 */
export function PageImagePreview({ block }: { block: ImageBlock }) {
  const source = useContext(PageImagePreviewContext);
  if (!source) {
    return (
      <div className={BOX} data-image-state="placeholder">
        <p className="font-semibold">이미지</p>
        <ImageCaption block={block} />
        <p className="text-muted-fg">합성 초안에서는 이미지를 불러오지 않습니다.</p>
      </div>
    );
  }
  return <StoredImage source={source} block={block} />;
}

function StoredImage({
  source: { store, pageId },
  block,
}: {
  source: PageImagePreviewSource;
  block: ImageBlock;
}) {
  const { assetId } = block;
  const getState = () => store.getState(pageId, assetId);
  const state = useSyncExternalStore(store.subscribe, getState, getState);
  useEffect(() => store.retain(pageId, assetId), [store, pageId, assetId]);

  if (state.status === 'ready') {
    return (
      // Blob URL은 Next 이미지 최적화 대상이 아니다
      // eslint-disable-next-line @next/next/no-img-element
      <img
        src={state.url}
        alt={previewAltOf(block)}
        className="block h-auto w-full"
        data-image-state="ready"
      />
    );
  }
  if (state.status === 'loading') {
    return (
      <div className={BOX} data-image-state="loading">
        <p className="text-muted-fg">이미지 불러오는 중…</p>
        <ImageCaption block={block} />
      </div>
    );
  }
  return (
    <div className={BOX} data-image-state="error">
      <p className="text-danger" role="status">
        {state.message}
      </p>
      <ImageCaption block={block} />
      <Button
        variant="secondary"
        aria-label={
          block.decorative ? '장식 이미지 다시 불러오기' : `${previewAltOf(block)} 다시 불러오기`
        }
        onClick={() => store.reload(pageId, assetId)}
      >
        다시 불러오기
      </Button>
    </div>
  );
}

function ImageCaption({ block }: { block: ImageBlock }) {
  return (
    <p className="text-muted-fg">
      {block.decorative
        ? '장식 이미지'
        : block.alt.ko.trim() === ''
          ? '대체 텍스트: (미입력)'
          : `대체 텍스트: ${block.alt.ko}`}
    </p>
  );
}
