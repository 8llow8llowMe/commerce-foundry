'use client';

import { Button, cx, type Locale, type PageDocumentSpacerSize } from '@cf/ui';
import {
  closestCenter,
  DndContext,
  KeyboardSensor,
  PointerSensor,
  useSensor,
  useSensors,
  type Announcements,
  type UniqueIdentifier,
} from '@dnd-kit/core';
import {
  SortableContext,
  sortableKeyboardCoordinates,
  verticalListSortingStrategy,
} from '@dnd-kit/sortable';
import {
  Fragment,
  useCallback,
  useEffect,
  useId,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { AddBlockControls } from '@/app/grid-preview-prototype/AddBlockControls';
import {
  GroupLayoutFields,
  ImageBlockFields,
  TextRunFields,
} from '@/app/grid-preview-prototype/GridBlockFields';
import { GridDraftHistory } from '@/app/grid-preview-prototype/GridDraftHistory';
import { GridPublications } from '@/app/grid-preview-prototype/GridPublications';
import { GridPreview } from '@/app/grid-preview-prototype/GridPreview';
import {
  DRAFT_PAGE_ID,
  draftImageOptions,
  fitsDraftAddLimits,
  isAssetId,
  referenceProblem,
} from '@/app/grid-preview-prototype/grid-preview-draft';
import {
  appendGroupBlock,
  blockAt,
  childKeysOf,
  createProductPick,
  createTopLevelBlock,
  descendantCount,
  findChildPath,
  isLocalizedBlock,
  isReferenceType,
  referenceIdOf,
  removeBlock,
  reorderBlocks,
  toDocument,
  updateBlockSpan,
  updateImageAlt,
  updateImageAsset,
  updateImageDecorative,
  updateLocalizedBody,
  updateLocalizedImage,
  updateLocalizedTitle,
  updateReference,
  updateSpacerSize,
  updateTextMark,
  updateTextRun,
  type AddableBlockType,
  type Block,
  type EditorBlock,
  type ImageAlt,
  type ImageAltLocale,
  type ImageBlock,
  type LocalizedBlock,
  type SpanField,
  type TextMark,
} from '@/app/grid-preview-prototype/grid-preview-model';
import { LocalizedBlockFields } from '@/app/grid-preview-prototype/LocalizedBlockFields';
import { createPageImagePreviewStore } from '@/app/grid-preview-prototype/page-image-preview';
import {
  PageImageBlockFields,
  type PageImageUploadTarget,
} from '@/app/grid-preview-prototype/PageImageBlockFields';
import {
  PageImagePreviewContext,
  type PageImagePreviewSource,
} from '@/app/grid-preview-prototype/PageImagePreview';
import { ReferenceField } from '@/app/grid-preview-prototype/ReferenceField';
import { SortableBlockRow, type MoveControl } from '@/app/grid-preview-prototype/SortableBlockRow';
import { createSyntheticDraftFetch } from '@/app/grid-preview-prototype/synthetic-draft-fetch';
import { useGridPreviewDraft } from '@/app/grid-preview-prototype/use-grid-preview-draft';

const PRESETS = [
  { label: '전체 폭', width: null, layout: undefined },
  { label: '1440 px', width: 1440, layout: 'desktop' },
  { label: '768 px', width: 768, layout: 'desktop' },
  { label: '390 px', width: 390, layout: 'mobile' },
] as const;

const PREVIEW_LANGUAGES = [
  { locale: 'ko', label: '국문' },
  { locale: 'en', label: '영문' },
] as const;

const DRAG_INSTRUCTIONS =
  '손잡이를 끌어 순서를 바꿀 수 있습니다. 키보드로는 스페이스바나 Enter로 집고 위·아래 방향키로 이동한 뒤 스페이스바나 Enter로 놓습니다. 이동 중 Tab으로도 놓을 수 있으며 Esc로 취소합니다. 위로·아래로 버튼으로도 이동할 수 있습니다.';

const PANEL = 'mx-auto w-full max-w-4xl px-4 sm:px-6';

const EMPTY_ITEMS: EditorBlock[] = [];
const ADD_LIMIT = '초안의 블록 수 또는 문서 크기 제한에 도달했습니다.';
const IMAGE_NOT_UPLOADED = '이미지를 올린 뒤 추가해 주세요.';
/** 업로드 전 한도 검사용 자리표시 자산 ID. 실제 자산 ID와 길이가 같아 문서 크기 계산이 같다 */
const PLACEHOLDER_ASSET = '00000000-0000-0000-0000-000000000000';
const LOCKED = '편집을 다시 시작할 수 있을 때 추가해 주세요.';
const GROUP_GONE = '하위 블록을 더할 그룹이 없습니다.';
const UPLOADING = '이미지를 올리는 중입니다. 다 올린 뒤 저장·조회·게시할 수 있습니다.';

/** 삭제 알림. 블록 이름을 넣어(추가·이동 알림과 같은 꼴) 이어지는 알림이 서로 다르게 읽히게 한다 */
function deletedMessage(label: string, block: Block) {
  const descendants = descendantCount(block);
  return descendants > 0
    ? `‘${label}’ 블록을 하위 블록 ${descendants}개와 함께 삭제했습니다.`
    : `‘${label}’ 블록을 삭제했습니다.`;
}

function hasLocalizedBlock(block: Block): boolean {
  return (
    isLocalizedBlock(block) || (block.type === 'group' && block.children.some(hasLocalizedBlock))
  );
}

export function GridPreviewPrototype() {
  const [fetchImpl] = useState(createSyntheticDraftFetch);
  return <GridDraftEditor fetchImpl={fetchImpl} />;
}

/** `imageEditing`은 `ADMIN_PAGE_IMAGE_BLOCK_ENABLED`다. 꺼져 있으면 이미지는 읽기 전용 정보와 미리보기만 보인다 */
export function GridPublicationEditor({
  pageId,
  imageEditing = false,
}: {
  pageId: string;
  imageEditing?: boolean;
}) {
  return (
    <GridDraftEditor fetchImpl={fetch} publicationPageId={pageId} imageEditing={imageEditing} />
  );
}

export function GridDraftEditor({
  fetchImpl,
  publicationPageId,
  imageEditing = false,
}: {
  fetchImpl: typeof fetch;
  publicationPageId?: string;
  /** 실제 페이지에서만 쓴다. 합성 프로토타입은 페이지 ID가 없어 업로드를 부르지 않는다 */
  imageEditing?: boolean;
}) {
  const dndId = useId();
  const canEditImages = !!publicationPageId && imageEditing;
  const {
    view,
    generation,
    operation,
    schemaVersion,
    dirty,
    writeProblem,
    cooldownMessage,
    editItems,
    reread,
    save,
    applyLatest,
    publications,
    latestPublication,
    loadPublications,
    restorationPreview,
    reviewRestoration,
    cancelRestoration,
    changePublication,
  } = useGridPreviewDraft(
    fetchImpl,
    publicationPageId ?? DRAFT_PAGE_ID,
    !publicationPageId,
    canEditImages,
  );
  const items = view.kind === 'unopened' ? EMPTY_ITEMS : view.items;
  const draftImages = useMemo(
    () => (canEditImages && schemaVersion === 2 ? draftImageOptions(items) : null),
    [canEditImages, items, schemaVersion],
  );
  // 이미지 미리보기는 실제 페이지에서만 부른다. 편집기가 사라지면 진행 중 요청과 Blob URL을 모두 해제한다
  const [imageStore] = useState(() => createPageImagePreviewStore({ fetchImpl }));
  useEffect(() => () => imageStore.dispose(), [imageStore]);
  const imageSource = useMemo<PageImagePreviewSource | null>(
    () => (publicationPageId ? { store: imageStore, pageId: publicationPageId } : null),
    [imageStore, publicationPageId],
  );
  // 올리는 칸 수. 업로드가 끝나 자산 ID가 들어올 때 다른 요청이 편집을 잠그고 있지 않게, 그동안 저장·조회·게시를 막는다
  const [uploadCount, setUploadCount] = useState(0);
  const uploading = uploadCount > 0;
  const changeUploading = useCallback(
    (next: boolean) => setUploadCount((count) => Math.max(0, count + (next ? 1 : -1))),
    [],
  );
  const imageUpload = useMemo<PageImageUploadTarget | null>(
    () =>
      canEditImages && publicationPageId
        ? { pageId: publicationPageId, fetchImpl, onUploadingChange: changeUploading }
        : null,
    [canEditImages, publicationPageId, fetchImpl, changeUploading],
  );
  const editLocked = operation !== null || view.kind !== 'ready';
  const [isDragging, setIsDragging] = useState(false);
  const fieldsLocked = editLocked || isDragging;
  const [preview, setPreview] = useState<(typeof PRESETS)[number]>(PRESETS[0]);
  const [previewLocale, setPreviewLocale] = useState<Locale>('ko');
  const [announcement, setAnnouncement] = useState('');
  /** 같은 문구가 이어지면(같은 자리의 하위 블록을 연달아 지울 때) 끝에 공백 하나를 번갈아 붙여 상태 영역이 다시 읽게 한다 */
  const announce = (message: string) =>
    setAnnouncement((current) => (current === message ? `${message}\u00a0` : message));
  const list = useRef<HTMLOListElement>(null);
  const addArea = useRef<HTMLDivElement>(null);
  const draftActions = useRef<HTMLDivElement>(null);
  const hasMovedOverAnotherBlock = useRef(false);
  // 마지막 위쪽 블록을 지우면 `key`가 없고 블록 추가 버튼으로 간다
  const pendingFocus = useRef<{ key: string | null; control: MoveControl }>(null);
  const sensors = useSensors(
    useSensor(PointerSensor, { activationConstraint: { distance: 4 } }),
    useSensor(KeyboardSensor, { coordinateGetter: sortableKeyboardCoordinates }),
  );

  useLayoutEffect(() => {
    const target = pendingFocus.current;
    if (!target) return;
    pendingFocus.current = null;
    if (target.key === null) {
      addArea.current?.querySelector('button')?.focus();
      return;
    }
    list.current
      ?.querySelector<HTMLButtonElement>(
        `[data-block-key="${target.key}"] [data-move-control="${target.control}"]`,
      )
      ?.focus();
  }, [items]);

  const indexOf = (id: UniqueIdentifier) => items.findIndex(({ key }) => key === id);
  const nameOf = (id: UniqueIdentifier) => items[indexOf(id)]?.label ?? '블록';
  const announcements: Announcements = {
    onDragStart: ({ active }) => `‘${nameOf(active.id)}’ 블록을 집었습니다.`,
    onDragOver: ({ active, over }) => {
      if (!over) return;
      const position = indexOf(over.id) + 1;
      if (over.id === active.id) {
        if (!hasMovedOverAnotherBlock.current) return;
        return `‘${nameOf(active.id)}’ 블록이 원래 위치인 ${position}번째로 돌아왔습니다.`;
      }
      hasMovedOverAnotherBlock.current = true;
      return `‘${nameOf(active.id)}’ 블록을 ${position}번째 위치로 이동 중입니다.`;
    },
    onDragEnd: ({ active, over }) =>
      over && active.id !== over.id
        ? `‘${nameOf(active.id)}’ 블록을 ${indexOf(over.id) + 1}번째로 옮겼습니다.`
        : `‘${nameOf(active.id)}’ 블록의 순서를 유지했습니다.`,
    onDragCancel: ({ active }) => `‘${nameOf(active.id)}’ 블록 이동을 취소했습니다.`,
  };

  function addProblem(type: AddableBlockType, referenceId: string | undefined) {
    if (type === 'image') return imageUpload && isAssetId(referenceId) ? null : IMAGE_NOT_UPLOADED;
    return publicationPageId && isReferenceType(type)
      ? referenceProblem(type, referenceId ?? '')
      : null;
  }

  /**
   * 추가 잠금. 업로드를 마친 이미지는 끌기 중이어도 넣는다(교체와 같다). 업로드 중에는 다른 요청이 시작되지 않아
   * `editLocked`는 업로드를 시작할 때와 같다. 검사(`check`)는 "이미지 추가"를 누를 때라 다른 추가와 같이 끌기도 막는다
   */
  function addLocked(type: AddableBlockType, check: boolean) {
    return type === 'image' && !check ? editLocked : fieldsLocked;
  }

  /** `check`면 문서를 바꾸지 않고 추가할 수 있는지만 본다(이미지 업로드 전 한도 검사) */
  function addBlock(type: AddableBlockType, referenceId?: string, check = false) {
    if (addLocked(type, check)) return LOCKED;
    const error = addProblem(type, referenceId);
    if (error) return error;
    const item = createTopLevelBlock(items, type, referenceId, !publicationPageId);
    const next = [...items, item];
    if (!fitsDraftAddLimits(toDocument(next, schemaVersion))) {
      return ADD_LIMIT;
    }
    if (check) return null;
    commitAddedBlock(item, next);
    return null;
  }

  function addProductPick(productIds: readonly string[]) {
    if (fieldsLocked) return LOCKED;
    if (productIds.length === 0) return '상품을 한 개 이상 선택해 주세요.';
    for (const id of productIds) {
      const error = referenceProblem('product', id);
      if (error) return error;
    }
    const item = createProductPick(items, productIds);
    const next = [...items, item];
    if (!fitsDraftAddLimits(toDocument(next, schemaVersion))) return ADD_LIMIT;
    commitAddedBlock(item, next);
    return null;
  }

  function commitAddedBlock(item: EditorBlock, next: EditorBlock[]) {
    // 끌기 중에 들어온 이미지는 손잡이로 포커스를 옮기지 않는다(키보드 끌기를 끊지 않게)
    if (!isDragging) pendingFocus.current = { key: item.key, control: 'handle' };
    editItems(() => next);
    setAnnouncement(`‘${item.label}’ 블록을 ${next.length}번째에 추가했습니다.`);
  }

  function move(from: number, to: number, control: MoveControl) {
    if (editLocked) return;
    const item = items[from];
    const next = reorderBlocks(items, from, to);
    if (!item || next === items) return;
    // 목록 끝에서 같은 버튼을 쓸 수 없으면 옮긴 블록의 반대 버튼으로 돌아간다.
    let focusControl = control;
    if (control === 'up' && to === 0) focusControl = 'down';
    if (control === 'down' && to === items.length - 1) focusControl = 'up';
    pendingFocus.current = { key: item.key, control: focusControl };
    if (control !== 'handle') setAnnouncement(`‘${item.label}’ 블록을 ${to + 1}번째로 옮겼습니다.`);
    editItems(() => next);
  }

  /** 그룹은 키 경로로 찾는다. 이미지는 업로드가 끝날 때 더하므로 그 사이 앞 형제가 지워져도 같은 그룹에 넣는다 */
  function addGroupBlock(
    key: string,
    keyPath: readonly string[],
    type: AddableBlockType,
    referenceId?: string,
    check = false,
  ) {
    if (addLocked(type, check)) return LOCKED;
    const error = addProblem(type, referenceId);
    if (error) return error;
    const path = findChildPath(items, key, keyPath);
    if (!path) return GROUP_GONE;
    const next = appendGroupBlock(items, key, path, type, referenceId);
    if (next === items || !fitsDraftAddLimits(toDocument(next, schemaVersion))) return ADD_LIMIT;
    if (check) return null;
    editItems(() => next);
    return null;
  }

  /**
   * 위쪽 블록 삭제(FE-3). 끌기·편집 잠금 중에는 막는다. 업로드 중에도 지울 수 있고, 지운 블록 안에서 올리던 업로드는
   * 칸이 사라지며 취소되고 결과를 버린다. 포커스는 다음 블록(없으면 이전 블록, 없으면 블록 추가)으로 옮긴다.
   */
  function deleteBlock(key: string) {
    if (fieldsLocked) return;
    const index = indexOf(key);
    const item = items[index];
    if (!item || removeBlock(items, key) === items) return;
    const near = items[index + 1] ?? items[index - 1];
    pendingFocus.current = { key: near?.key ?? null, control: 'handle' };
    editItems((current) => removeBlock(current, key));
    announce(deletedMessage(item.label, item.block));
  }

  /**
   * 그룹 하위 블록 삭제. 그룹의 마지막 하위 블록은 버튼에서 막고(서버는 빈 그룹을 거절한다),
   * 그 사이 형제가 지워져 지울 수 없게 됐으면 알리지 않고 `false`를 돌려준다
   */
  function deleteGroupBlock(key: string, label: string, path: readonly number[]) {
    if (fieldsLocked) return false;
    const block = blockAt(items, key, path);
    if (!block || removeBlock(items, key, path) === items) return false;
    editItems((current) => removeBlock(current, key, path));
    announce(deletedMessage(label, block));
    return true;
  }

  function changeSpan(key: string, field: SpanField, span: number, path?: readonly number[]) {
    if (fieldsLocked) return;
    editItems((current) => updateBlockSpan(current, key, field, span, path));
  }

  function changeSpacerSize(key: string, size: PageDocumentSpacerSize, path?: readonly number[]) {
    if (fieldsLocked) return;
    editItems((current) => updateSpacerSize(current, key, size, path));
  }

  function changeText(key: string, index: number, text: string, path?: readonly number[]) {
    if (fieldsLocked) return;
    editItems((current) => updateTextRun(current, key, index, text, path));
  }

  function changeMark(
    key: string,
    index: number,
    mark: TextMark,
    checked: boolean,
    path?: readonly number[],
  ) {
    if (fieldsLocked) return;
    editItems((current) => updateTextMark(current, key, index, mark, checked, path));
  }

  function changeReference(key: string, referenceId: string, path?: readonly number[]) {
    if (fieldsLocked) return;
    editItems((current) => updateReference(current, key, referenceId, path));
  }

  /**
   * 이미지 블록 편집은 하위 블록을 키 경로로 찾는다. 바꾸는 순간의 목록에서 위치를 다시 구하므로, 교체 업로드 중에
   * 앞 형제를 지워도 다른 이미지에 들어가지 않는다. 그 블록이 지워졌으면 아무것도 바꾸지 않는다.
   */
  function editImage(
    key: string,
    keyPath: readonly string[] | undefined,
    edit: (current: EditorBlock[], path: readonly number[]) => EditorBlock[],
  ) {
    editItems((current) => {
      const path = findChildPath(current, key, keyPath);
      return path ? edit(current, path) : current;
    });
  }

  // 확정이 끝난 자산은 끌기 중이어도 넣는다. 업로드 중에는 다른 요청이 시작되지 않아 편집이 잠겨 있지 않다
  function changeImageAsset(key: string, assetId: string, keyPath?: readonly string[]) {
    if (!isAssetId(assetId)) return;
    editImage(key, keyPath, (current, path) => updateImageAsset(current, key, assetId, path));
  }

  function changeImageDecorative(
    key: string,
    decorative: boolean,
    alt?: ImageAlt,
    keyPath?: readonly string[],
  ) {
    if (fieldsLocked) return;
    editImage(key, keyPath, (current, path) =>
      updateImageDecorative(current, key, decorative, alt, path),
    );
  }

  function changeImageAlt(
    key: string,
    locale: ImageAltLocale,
    text: string,
    keyPath?: readonly string[],
  ) {
    if (fieldsLocked) return;
    editImage(key, keyPath, (current, path) => updateImageAlt(current, key, locale, text, path));
  }

  function imageFields(
    target: PageImageUploadTarget,
    key: string,
    label: string,
    block: ImageBlock,
    keyPath?: readonly string[],
  ) {
    return (
      <PageImageBlockFields
        key={key}
        label={label}
        block={block}
        target={target}
        disabled={fieldsLocked}
        onAssetChange={(assetId) => changeImageAsset(key, assetId, keyPath)}
        onDecorativeChange={(decorative, alt) =>
          changeImageDecorative(key, decorative, alt, keyPath)
        }
        onAltChange={(locale, text) => changeImageAlt(key, locale, text, keyPath)}
      />
    );
  }

  function localizedFields(
    key: string,
    label: string,
    block: LocalizedBlock,
    path?: readonly number[],
  ) {
    return (
      <LocalizedBlockFields
        key={key}
        label={label}
        block={block}
        disabled={fieldsLocked}
        images={draftImages}
        onTitleChange={(locale, title) => {
          if (!fieldsLocked)
            editItems((current) => updateLocalizedTitle(current, key, locale, title, path));
        }}
        onBodyChange={(locale, body) => {
          if (!fieldsLocked)
            editItems((current) => updateLocalizedBody(current, key, locale, body, path));
        }}
        onImageChange={(image) => {
          if (!fieldsLocked && draftImages) {
            editItems((current) => updateLocalizedImage(current, key, image, path));
          }
        }}
      />
    );
  }

  if (publicationPageId && view.kind === 'unopened' && view.denied) {
    return <AccessNotice denied={view.denied} />;
  }

  const Content = publicationPageId ? 'div' : 'main';
  const content = (
    <Content className="min-w-0 space-y-8 py-8">
      <header className={PANEL}>
        <h1 className="text-2xl font-semibold">
          {publicationPageId ? '페이지 그리드 편집' : '페이지 그리드 미리보기'}
        </h1>
        {!publicationPageId && (
          <p className="mt-2 text-sm text-muted-fg">
            개발용 합성 초안입니다. 새로고침하면 합성 초안의 초깃값으로 돌아갑니다.
          </p>
        )}
        <div className="mt-3 space-y-2">
          {view.kind !== 'unopened' && <p className="font-medium">{view.base.title}</p>}
          <div role="status" className="space-y-1 text-sm">
            {view.kind !== 'unopened' && <p>초안 버전 {view.base.version}</p>}
            {(operation || view.message) && <p>{operation ?? view.message}</p>}
            {dirty && <p>저장되지 않은 편집이 있습니다.</p>}
            {view.kind === 'review' && view.latest && <p>최신 버전 {view.latest.version}</p>}
            {!operation && writeProblem && <p>{writeProblem}</p>}
            {uploading && <p>{UPLOADING}</p>}
            {!operation && cooldownMessage !== null && <p>{cooldownMessage}</p>}
          </div>
          <div ref={draftActions} className="flex flex-wrap gap-2">
            <Button
              disabled={
                editLocked ||
                isDragging ||
                uploading ||
                !dirty ||
                !!writeProblem ||
                cooldownMessage !== null
              }
              onClick={save}
            >
              초안 저장
            </Button>
            <Button
              data-draft-reread
              variant="secondary"
              disabled={operation !== null || isDragging || uploading}
              onClick={reread}
            >
              최신 초안 조회
            </Button>
            {view.kind === 'review' && view.latest && (
              <Button
                variant="secondary"
                disabled={operation !== null || uploading}
                onClick={() => {
                  draftActions.current
                    ?.querySelector<HTMLButtonElement>('[data-draft-reread]')
                    ?.focus();
                  applyLatest();
                }}
              >
                최신 초안 적용
              </Button>
            )}
          </div>
        </div>
      </header>

      {publicationPageId && view.kind !== 'unopened' && (
        <div className={PANEL}>
          <GridPublications
            draftVersion={view.base.version}
            preview={restorationPreview}
            history={publications}
            latest={latestPublication}
            loading={operation !== null || isDragging || uploading}
            reviewBlocked={editLocked || isDragging || uploading}
            writeBlocked={
              editLocked || isDragging || uploading || dirty || cooldownMessage !== null
            }
            onRead={loadPublications}
            onPublish={() => changePublication()}
            onReview={reviewRestoration}
            onCancel={cancelRestoration}
            onRestore={changePublication}
          />
        </div>
      )}

      <section className={cx(PANEL, 'space-y-3')} hidden={view.kind === 'unopened'}>
        <h2 className="text-lg font-semibold">최상위 블록 편집</h2>
        {items.length > 0 ? (
          <p className="text-sm text-muted-fg">{DRAG_INSTRUCTIONS}</p>
        ) : (
          <p className="text-sm text-muted-fg">초안에 블록이 없습니다.</p>
        )}
        <div ref={addArea}>
          <AddBlockControls
            editLocked={editLocked}
            isDragging={isDragging}
            allowSampleReferences={!publicationPageId}
            fetchImpl={fetchImpl}
            imageUpload={imageUpload}
            onCheckImage={() => addBlock('image', PLACEHOLDER_ASSET, true)}
            onAdd={addBlock}
            onAddProductPick={publicationPageId ? addProductPick : undefined}
          />
        </div>
        <DndContext
          id={dndId}
          sensors={sensors}
          collisionDetection={closestCenter}
          onDragStart={() => {
            setIsDragging(true);
            hasMovedOverAnotherBlock.current = false;
            setAnnouncement('');
          }}
          onDragEnd={({ active, over }) => {
            setIsDragging(false);
            if (over) move(indexOf(active.id), indexOf(over.id), 'handle');
          }}
          onDragCancel={() => setIsDragging(false)}
          accessibility={{
            announcements,
            screenReaderInstructions: { draggable: DRAG_INSTRUCTIONS },
          }}
        >
          <SortableContext
            items={items.map(({ key }) => key)}
            strategy={verticalListSortingStrategy}
          >
            <ol
              ref={list}
              role="list"
              aria-label="최상위 블록 순서"
              className="flex flex-col gap-2"
            >
              {items.map((item, index) => (
                <SortableBlockRow
                  key={`${generation}:${item.key}`}
                  item={item}
                  position={index + 1}
                  total={items.length}
                  disabled={editLocked}
                  spanLocked={fieldsLocked}
                  onMove={(direction) =>
                    move(index, index + (direction === 'up' ? -1 : 1), direction)
                  }
                  onSpanChange={(field, span) => changeSpan(item.key, field, span)}
                  onSpacerSizeChange={(size) => changeSpacerSize(item.key, size)}
                  deleteLocked={fieldsLocked}
                  onDelete={() => deleteBlock(item.key)}
                />
              ))}
            </ol>
          </SortableContext>
        </DndContext>
        <p role="status" className="sr-only">
          {announcement}
        </p>
        {/* 문서를 새로 열면 편집 칸을 다시 마운트한다(`generation`). 이전 문서의 업로드 상태가 같은 키의 다른 블록으로 넘어가지 않게 */}
        <Fragment key={generation}>
          {items.map((item) => {
            const { key, label, block } = item;
            return block.type === 'text' ? (
              <TextRunFields
                key={key}
                label={label}
                runs={block.runs}
                readOnly={fieldsLocked}
                onTextChange={(index, text) => changeText(key, index, text)}
                onMarkChange={(index, mark, checked) => changeMark(key, index, mark, checked)}
              />
            ) : block.type === 'group' ? (
              <GroupLayoutFields
                key={key}
                label={label}
                blocks={block.children}
                childKeys={childKeysOf(item)}
                draftItems={items}
                draftVersion={view.kind === 'unopened' ? 0 : view.base.version}
                disabled={fieldsLocked}
                allowSampleReferences={!publicationPageId}
                fetchImpl={fetchImpl}
                onAdd={(keyPath, type, referenceId) =>
                  addGroupBlock(key, keyPath, type, referenceId)
                }
                onCheckImage={(keyPath) =>
                  addGroupBlock(key, keyPath, 'image', PLACEHOLDER_ASSET, true)
                }
                onDelete={(path, childLabel) => deleteGroupBlock(key, childLabel, path)}
                onSpanChange={(path, field, span) => changeSpan(key, field, span, path)}
                onSpacerSizeChange={(path, size) => changeSpacerSize(key, size, path)}
                onTextChange={(path, index, text) => changeText(key, index, text, path)}
                onMarkChange={(path, index, mark, checked) =>
                  changeMark(key, index, mark, checked, path)
                }
                onReferenceChange={(path, referenceId) => changeReference(key, referenceId, path)}
                renderLocalizedBlock={(path, childLabel, child) =>
                  localizedFields(key, childLabel, child, path)
                }
                imageUpload={imageUpload}
                renderImage={
                  imageUpload
                    ? (keyPath, childLabel, child) =>
                        imageFields(imageUpload, key, childLabel, child, keyPath)
                    : undefined
                }
              />
            ) : block.type === 'image' ? (
              imageUpload ? (
                imageFields(imageUpload, key, label, block)
              ) : (
                <ImageBlockFields key={key} label={label} block={block} />
              )
            ) : isLocalizedBlock(block) ? (
              localizedFields(key, label, block)
            ) : block.type === 'product' || (block.type === 'look' && publicationPageId) ? (
              <div key={key} className="min-w-0 bg-muted p-3">
                <ReferenceField
                  label={`${label} ID`}
                  referenceType={block.type}
                  referenceId={referenceIdOf(block)}
                  readOnly={fieldsLocked}
                  onChange={(referenceId) => changeReference(key, referenceId)}
                />
              </div>
            ) : null;
          })}
        </Fragment>
      </section>

      <section className="min-w-0 space-y-3" hidden={view.kind === 'unopened'}>
        <div className={cx(PANEL, 'space-y-2')}>
          <h2 className="text-lg font-semibold">미리보기</h2>
          <div role="group" aria-label="미리보기 폭" className="flex flex-wrap gap-2">
            {PRESETS.map((preset) => (
              <Button
                key={preset.label}
                aria-pressed={preview === preset}
                variant={preview === preset ? 'primary' : 'secondary'}
                className="rounded-none"
                onClick={() => setPreview(preset)}
              >
                {preset.label}
              </Button>
            ))}
          </div>
          {items.some(({ block }) => hasLocalizedBlock(block)) && (
            <div role="group" aria-label="미리보기 언어" className="flex flex-wrap gap-2">
              {PREVIEW_LANGUAGES.map(({ locale, label }) => (
                <Button
                  key={locale}
                  aria-pressed={previewLocale === locale}
                  variant={previewLocale === locale ? 'primary' : 'secondary'}
                  className="rounded-none"
                  onClick={() => setPreviewLocale(locale)}
                >
                  {label}
                </Button>
              ))}
            </div>
          )}
          <p className="text-sm text-muted-fg">
            전체 폭은 768px부터 PC 칸 수를 적용합니다. 1440px·768px는 PC, 390px는 모바일 칸 수로
            보여주며 미리보기는 화면 너비에 맞게 줄어듭니다.
          </p>
        </div>
        <GridPreview
          items={items}
          width={preview.width}
          layout={preview.layout}
          locale={previewLocale}
        />
      </section>

      {view.kind !== 'unopened' && (
        <div className={PANEL}>
          <GridDraftHistory
            fetchImpl={fetchImpl}
            slug={view.base.slug}
            pageId={publicationPageId}
          />
        </div>
      )}

      <div className={PANEL} hidden={view.kind === 'unopened'}>
        <details>
          <summary className="cursor-pointer text-sm font-medium">documentJson</summary>
          <pre
            className="mt-2 bg-muted p-3 text-xs break-all whitespace-pre-wrap"
            data-testid="grid-preview-document-json"
          >
            {JSON.stringify(toDocument(items, schemaVersion), null, 2)}
          </pre>
        </details>
      </div>
    </Content>
  );
  return <PageImagePreviewContext value={imageSource}>{content}</PageImagePreviewContext>;
}
