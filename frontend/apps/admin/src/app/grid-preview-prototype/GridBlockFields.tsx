import {
  Button,
  Checkbox,
  cx,
  isPageDocumentSpacerSize,
  type PageDocumentSpacerSize,
} from '@cf/ui';
import {
  useId,
  useLayoutEffect,
  useRef,
  useState,
  type KeyboardEvent,
  type ReactNode,
} from 'react';
import { AddBlockControls } from '@/app/grid-preview-prototype/AddBlockControls';
import { textRunProblem } from '@/app/grid-preview-prototype/grid-preview-draft';
import {
  descendantCount,
  isLocalizedBlock,
  MAX_BLOCK_DEPTH,
  referenceIdOf,
  SPANS,
  type AddableBlockType,
  type Block,
  type ChildKey,
  type EditorBlock,
  type ImageBlock,
  type LocalizedBlock,
  type SpanField,
  type TextMark,
} from '@/app/grid-preview-prototype/grid-preview-model';
import {
  focusControlAfterMove,
  SortableBlockList,
  SortableRow,
  type MoveControl,
} from '@/app/grid-preview-prototype/SortableBlockList';
import type { PageImageUploadTarget } from '@/app/grid-preview-prototype/PageImageBlockFields';
import { ReferenceField } from '@/app/grid-preview-prototype/ReferenceField';

const SPAN_CONTROLS = [
  { field: 'desktopSpan', label: 'PC 칸 수' },
  { field: 'mobileSpan', label: '모바일 칸 수' },
] as const;

const TEXT_MARK_CONTROLS = [
  { mark: 'bold', label: '굵게' },
  { mark: 'italic', label: '기울임' },
] as const;

const BLOCK_TYPES = {
  text: '텍스트',
  product: '상품 참조',
  look: '룩 참조',
  group: '그룹',
  spacer: '여백',
  hero: '히어로',
  story: '스토리',
  detail: '디테일',
  image: '이미지',
} satisfies Record<Block['type'], string>;

const SPACER_SIZE_LABELS = {
  sm: '작게',
  md: '보통',
  lg: '크게',
} satisfies Record<PageDocumentSpacerSize, string>;

export function BlockLayoutFields({
  block,
  label,
  descriptionId,
  disabled,
  onSpanChange,
  onSpacerSizeChange,
}: {
  block: Block;
  label: string;
  descriptionId: string;
  disabled: boolean;
  onSpanChange: (field: SpanField, value: number) => void;
  onSpacerSizeChange: (size: PageDocumentSpacerSize) => void;
}) {
  return (
    <div className="flex flex-wrap items-center gap-3">
      {SPAN_CONTROLS.map(({ field, label: fieldLabel }) => (
        <label key={field} className="flex items-center gap-2 text-sm">
          {fieldLabel}
          <select
            aria-label={`${label} ${fieldLabel}`}
            aria-describedby={descriptionId}
            className="h-11 border border-border bg-bg px-2"
            value={block[field]}
            disabled={disabled}
            onChange={(event) => onSpanChange(field, Number(event.currentTarget.value))}
          >
            {SPANS.map((span) => (
              <option key={span} value={span}>
                {span}
              </option>
            ))}
          </select>
        </label>
      ))}
      {block.type === 'spacer' && (
        <label className="flex items-center gap-2 text-sm">
          여백 크기
          <select
            aria-label="여백 크기"
            aria-describedby={descriptionId}
            className="h-11 border border-border bg-bg px-2"
            value={block.size}
            disabled={disabled}
            onChange={(event) => {
              const size = event.currentTarget.value;
              if (isPageDocumentSpacerSize(size)) onSpacerSizeChange(size);
            }}
          >
            {Object.entries(SPACER_SIZE_LABELS).map(([size, sizeLabel]) => (
              <option key={size} value={size}>
                {sizeLabel}
              </option>
            ))}
          </select>
        </label>
      )}
    </div>
  );
}

const SOLE_CHILD =
  '그룹에는 하위 블록이 하나 이상 있어야 해 지울 수 없습니다. 그룹째 지우려면 그룹을 삭제해 주세요.';

/**
 * 블록 삭제 버튼(FE-3). 하위 블록이 있는 그룹은 함께 사라질 개수를 보이는 확인 단계를 한 번 거친다(Esc·삭제 취소로 돌아간다).
 * 지운 편집은 저장 전까지 초안에만 있고, 저장한 뒤에는 버전 이력·게시본 복원으로 되돌린다.
 * `blockedReason`이 있으면 누를 수 없고 이유를 버튼 설명으로 잇는다(그룹의 마지막 하위 블록).
 * 확인 단계를 연 사이에 형제가 지워져 막히면 확인을 닫는다. 포커스가 확인 단계에 있었으면 삭제 버튼으로 돌려놓고,
 * 형제 삭제의 포커스 이동(`GroupLayoutFields`, 다음·이전 형제 = 이 블록의 PC 칸 수)이 뒤따르면 그쪽이 이긴다.
 */
export function DeleteBlockButton({
  label,
  block,
  disabled,
  blockedReason,
  onDelete,
}: {
  label: string;
  block: Block;
  disabled: boolean;
  blockedReason?: string;
  onDelete: () => void;
}) {
  const id = useId();
  const box = useRef<HTMLDivElement>(null);
  const [confirming, setConfirming] = useState(false);
  const moveFocus = useRef<'confirm' | 'trigger' | null>(null);
  const descendants = descendantCount(block);
  // 확인 중에 막히면(이전 렌더의 상태를 고치는 렌더 중 갱신) 확인을 닫는다
  if (confirming && blockedReason) setConfirming(false);
  const wasConfirming = useRef(false);

  useLayoutEffect(() => {
    const closed = wasConfirming.current && !confirming;
    wasConfirming.current = confirming;
    const target = moveFocus.current ?? (closed ? 'trigger' : null);
    if (!target) return;
    moveFocus.current = null;
    // 막혀서 닫혔을 때는 사라진 확인 단계에 포커스가 있던 경우만 돌려놓는다(다른 블록을 지운 포커스 이동을 지키게)
    const active = document.activeElement;
    if (
      target === 'trigger' &&
      active &&
      active !== document.body &&
      !box.current?.contains(active)
    ) {
      return;
    }
    box.current?.querySelector<HTMLButtonElement>(`[data-delete-control="${target}"]`)?.focus();
  }, [confirming]);

  function cancel(event?: KeyboardEvent) {
    if (event && (event.key !== 'Escape' || event.defaultPrevented)) return;
    event?.preventDefault();
    event?.stopPropagation();
    moveFocus.current = 'trigger';
    setConfirming(false);
  }

  return (
    <div
      ref={box}
      className="flex flex-wrap items-center gap-2"
      onKeyDown={confirming ? cancel : undefined}
    >
      {confirming ? (
        <>
          <p id={`${id}-warning`} className="text-sm font-medium text-danger">
            {label}의 하위 블록 {descendants}개도 함께 삭제됩니다.
          </p>
          <Button
            data-delete-control="confirm"
            aria-describedby={`${id}-warning`}
            className="h-11! rounded-none!"
            disabled={disabled}
            onClick={() => {
              if (blockedReason) return;
              setConfirming(false);
              onDelete();
            }}
          >
            {label} 삭제 확인
          </Button>
          <Button variant="secondary" className="h-11! rounded-none!" onClick={() => cancel()}>
            삭제 취소
          </Button>
        </>
      ) : (
        <>
          <Button
            data-delete-control="trigger"
            aria-label={`${label} 삭제`}
            aria-disabled={blockedReason ? true : undefined}
            aria-describedby={blockedReason ? `${id}-reason` : undefined}
            variant="secondary"
            className="h-11! rounded-none! aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
            disabled={disabled}
            onClick={() => {
              if (blockedReason) return;
              if (descendants > 0) {
                moveFocus.current = 'confirm';
                setConfirming(true);
              } else {
                onDelete();
              }
            }}
          >
            삭제
          </Button>
          {blockedReason && (
            <p id={`${id}-reason`} className="text-sm text-muted-fg">
              {blockedReason}
            </p>
          )}
        </>
      )}
    </div>
  );
}

type BlockPath = readonly number[];
/** 하위 블록의 고정 키 경로(`ChildKey`). 위치와 달리 앞 형제를 지워도 바뀌지 않는다 */
type BlockKeyPath = readonly string[];
type GroupLayoutProps = {
  label: string;
  blocks: Block[];
  path?: BlockPath;
  /** 이 그룹의 하위 키(`blocks`와 같은 순서) */
  childKeys: readonly ChildKey[];
  keyPath?: BlockKeyPath;
  draftItems: readonly EditorBlock[];
  draftVersion: number;
  disabled: boolean;
  /** 손잡이·이동 버튼은 `disabled` 대신 이것을 본다. 자기 목록을 끄는 중에 막으면 키보드 끌기의 초점이 끊긴다 */
  editLocked: boolean;
  /** 끄는 중인 목록의 id */
  dragOwner: string | null;
  onDragOwnerChange: (owner: string | null) => void;
  /** 이 그룹 안 순서 바꾸기. `label`은 옮기기 전 하위 블록 이름이다. 옮기지 않았으면 `false` */
  onMove: (
    keyPath: BlockKeyPath,
    from: number,
    to: number,
    control: MoveControl,
    label: string,
  ) => boolean;
  allowSampleReferences: boolean;
  fetchImpl: typeof fetch;
  /** 이미지는 업로드가 끝날 때 더하므로, 그 사이 앞 형제가 지워져도 같은 그룹을 찾게 키 경로를 함께 준다 */
  onAdd: (keyPath: BlockKeyPath, type: AddableBlockType, referenceId?: string) => string | null;
  /** 하위 블록 삭제. `label`은 알림용 하위 블록 이름이다. 잠기거나 지울 수 없어 그대로면 `false` */
  onDelete: (path: BlockPath, label: string) => boolean;
  onSpanChange: (path: BlockPath, field: SpanField, span: number) => void;
  onSpacerSizeChange: (path: BlockPath, size: PageDocumentSpacerSize) => void;
  onTextChange: (path: BlockPath, run: number, text: string) => void;
  onMarkChange: (path: BlockPath, run: number, mark: TextMark, checked: boolean) => void;
  onReferenceChange: (path: BlockPath, referenceId: string) => void;
  /** 이미지 편집(FE-2)을 켠 실제 페이지만 준다. 없으면 하위 이미지는 읽기 전용이고 이미지 추가가 없다 */
  imageUpload?: PageImageUploadTarget | null;
  /** "이미지 추가"를 누를 때(업로드 전) 그 그룹에 더할 수 있는지 본다 */
  onCheckImage?: (keyPath: BlockKeyPath) => string | null;
  renderImage?: (keyPath: BlockKeyPath, label: string, block: ImageBlock) => ReactNode;
  renderLocalizedBlock: (path: BlockPath, label: string, block: LocalizedBlock) => ReactNode;
};

export function GroupLayoutFields({
  label,
  blocks,
  path = [],
  childKeys,
  keyPath = [],
  ...props
}: GroupLayoutProps) {
  const {
    draftItems,
    disabled,
    editLocked,
    dragOwner,
    onDragOwnerChange,
    onMove,
    allowSampleReferences,
    fetchImpl,
    onAdd,
    imageUpload,
    renderImage,
  } = props;
  const [rejectedAdd, setRejectedAdd] = useState<{
    items: readonly EditorBlock[];
    message: string;
  } | null>(null);
  const problem = rejectedAdd?.items === draftItems ? rejectedAdd.message : null;
  const id = useId();
  const errorId = `${id}-error`;
  const list = useRef<HTMLOListElement>(null);
  const focusNewChild = useRef(false);
  /** 하위 블록을 지운 뒤 포커스를 둘 형제의 키(다음, 없으면 이전) */
  const focusAfterDelete = useRef<string | null>(null);
  /** 순서를 바꾼 뒤 포커스를 둘 블록의 키와 조작 */
  const focusAfterMove = useRef<{ key: string; control: MoveControl }>(null);
  const moveLocked = editLocked || (dragOwner !== null && dragOwner !== id);
  const rows = blocks.map((_, index) => ({
    key: childKeys[index]?.key ?? `c${index}`,
    label: `${label} 하위 블록 ${index + 1}`,
  }));

  useLayoutEffect(() => {
    const rowOf = (key: string) =>
      [...(list.current?.children ?? [])].find((row) => row.getAttribute('data-child-key') === key);
    const moved = focusAfterMove.current;
    if (moved) {
      focusAfterMove.current = null;
      rowOf(moved.key)
        ?.querySelector<HTMLButtonElement>(`[data-move-control="${moved.control}"]`)
        ?.focus();
      return;
    }
    const deletedNear = focusAfterDelete.current;
    if (deletedNear !== null) {
      focusAfterDelete.current = null;
      rowOf(deletedNear)?.querySelector('select')?.focus();
      return;
    }
    if (!focusNewChild.current) return;
    focusNewChild.current = false;
    const row = list.current?.lastElementChild;
    (row?.querySelector<HTMLElement>('textarea, input') ?? row?.querySelector('select'))?.focus();
  }, [blocks]);

  function move(from: number, to: number, control: MoveControl) {
    const row = rows[from];
    if (!row || !onMove(keyPath, from, to, control, row.label)) return;
    focusAfterMove.current = {
      key: row.key,
      control: focusControlAfterMove(control, to, blocks.length),
    };
  }

  function add(type: AddableBlockType, referenceId?: string) {
    const error = onAdd(keyPath, type, referenceId);
    // 끌기 중에 업로드를 마친 이미지가 들어오면(잠긴 동안) 포커스를 옮기지 않는다
    focusNewChild.current = !error && !disabled;
    return error;
  }

  return (
    <fieldset className="min-w-0 space-y-3 border border-border p-3">
      <legend className="px-1 text-sm font-semibold">{label} 레이아웃</legend>
      <SortableBlockList
        id={id}
        items={rows}
        onMove={(from, to) => move(from, to, 'handle')}
        onDraggingChange={(dragging) => onDragOwnerChange(dragging ? id : null)}
      >
        <ol ref={list} role="list" aria-label={`${label} 하위 블록 순서`} className="space-y-2">
          {blocks.map((block, index) => {
            const childPath = [...path, index];
            const { key: childKey, label: childLabel } = rows[index]!;
            const childKeyPath = [...keyPath, childKey];
            const childId = `${id}-child-${index}`;
            return (
              <SortableRow
                key={childKey}
                sortableId={childKey}
                data-child-key={childKey}
                label={childLabel}
                positionId={`${childId}-position`}
                position={index + 1}
                total={blocks.length}
                disabled={moveLocked}
                onMove={(direction) =>
                  move(index, index + (direction === 'up' ? -1 : 1), direction)
                }
                className="space-y-2"
              >
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <p id={childId} className="text-sm font-medium">
                    {index + 1}. {BLOCK_TYPES[block.type]}
                  </p>
                  <DeleteBlockButton
                    label={childLabel}
                    block={block}
                    disabled={disabled}
                    blockedReason={blocks.length === 1 ? SOLE_CHILD : undefined}
                    onDelete={() => {
                      if (props.onDelete(childPath, childLabel)) {
                        focusAfterDelete.current =
                          childKeys[index + 1]?.key ?? childKeys[index - 1]?.key ?? null;
                      }
                    }}
                  />
                </div>
                <BlockLayoutFields
                  block={block}
                  label={childLabel}
                  descriptionId={childId}
                  disabled={disabled}
                  onSpanChange={(field, span) => props.onSpanChange(childPath, field, span)}
                  onSpacerSizeChange={(size) => props.onSpacerSizeChange(childPath, size)}
                />
                {block.type === 'text' && (
                  <TextRunFields
                    label={childLabel}
                    runs={block.runs}
                    readOnly={disabled}
                    onTextChange={(run, text) => props.onTextChange(childPath, run, text)}
                    onMarkChange={(run, mark, checked) =>
                      props.onMarkChange(childPath, run, mark, checked)
                    }
                  />
                )}
                {(block.type === 'product' || block.type === 'look') && (
                  <ReferenceField
                    label={`${childLabel} ${BLOCK_TYPES[block.type]} ID`}
                    referenceType={block.type}
                    referenceId={referenceIdOf(block)}
                    readOnly={disabled}
                    onChange={(referenceId) => props.onReferenceChange(childPath, referenceId)}
                  />
                )}
                {block.type === 'image' &&
                  (renderImage ? (
                    renderImage(childKeyPath, childLabel, block)
                  ) : (
                    <ImageBlockFields label={childLabel} block={block} />
                  ))}
                {isLocalizedBlock(block) &&
                  props.renderLocalizedBlock(childPath, childLabel, block)}
                {block.type === 'group' && (
                  <GroupLayoutFields
                    {...props}
                    label={childLabel}
                    blocks={block.children}
                    path={childPath}
                    childKeys={childKeys[index]?.children ?? []}
                    keyPath={childKeyPath}
                  />
                )}
              </SortableRow>
            );
          })}
        </ol>
      </SortableBlockList>
      <Button
        aria-label={`${label}에 하위 텍스트 추가`}
        aria-describedby={problem ? errorId : undefined}
        variant="secondary"
        className="h-11! rounded-none!"
        disabled={disabled}
        onClick={() => {
          const error = add('text');
          setRejectedAdd(error ? { items: draftItems, message: error } : null);
        }}
      >
        하위 텍스트 추가
      </Button>
      <AddBlockControls
        key={props.draftVersion}
        editLocked={disabled}
        isDragging={false}
        allowSampleReferences={allowSampleReferences}
        fetchImpl={fetchImpl}
        group={{ label, canAddGroup: path.length + 2 < MAX_BLOCK_DEPTH }}
        imageUpload={imageUpload}
        onCheckImage={props.onCheckImage && (() => props.onCheckImage!(keyPath))}
        onAdd={add}
      />
      <p id={errorId} role="status" className="text-sm text-danger">
        {problem}
      </p>
    </fieldset>
  );
}

export function TextRunFields({
  label,
  runs,
  readOnly,
  onTextChange,
  onMarkChange,
}: {
  label: string;
  runs: Extract<Block, { type: 'text' }>['runs'];
  readOnly: boolean;
  onTextChange: (index: number, text: string) => void;
  onMarkChange: (index: number, mark: TextMark, checked: boolean) => void;
}) {
  const idPrefix = useId();
  return (
    <fieldset aria-label={`${label} 편집`} className="grid min-w-0 gap-2 bg-muted p-3">
      {runs.map(({ text, marks }, index) => {
        const runLabel = `${label} 텍스트 ${index + 1}`;
        const id = `${idPrefix}-text-${index}`;
        const error = textRunProblem(text);
        return (
          <div key={id} className="grid min-w-0 gap-1">
            <label htmlFor={id} className="text-sm font-medium">
              {runLabel}
            </label>
            <textarea
              id={id}
              rows={2}
              value={text}
              readOnly={readOnly}
              aria-invalid={!!error || undefined}
              aria-describedby={error ? `${id}-error` : undefined}
              className={cx(
                'w-full resize-y border bg-bg px-2 py-1 text-sm',
                error ? 'border-danger' : 'border-border',
              )}
              onChange={(event) => onTextChange(index, event.currentTarget.value)}
            />
            {error && (
              <p id={`${id}-error`} className="text-sm text-danger">
                {error}
              </p>
            )}
            <div className="flex flex-wrap gap-x-4 gap-y-1">
              {TEXT_MARK_CONTROLS.map(({ mark, label: markLabel }) => (
                <Checkbox
                  key={mark}
                  label={markLabel}
                  aria-label={`${runLabel} ${markLabel}`}
                  checked={marks.includes(mark)}
                  disabled={readOnly}
                  onChange={(event) => onMarkChange(index, mark, event.currentTarget.checked)}
                />
              ))}
            </div>
          </div>
        );
      })}
    </fieldset>
  );
}

/**
 * 이미지 블록의 읽기 전용 정보(FE-1b). 서버가 저장한 장식 여부와 대체 텍스트를 보여 주기만 한다.
 * 칸 수와 순서는 다른 블록처럼 바꿀 수 있다. 이미지 편집 플래그가 켜진 실제 페이지는 `PageImageBlockFields`를 쓴다.
 */
export function ImageBlockFields({ label, block }: { label: string; block: ImageBlock }) {
  return (
    <section aria-label={`${label} 정보`} className="grid min-w-0 gap-2 bg-muted p-3 text-sm">
      <dl className="grid min-w-0 gap-1">
        <div className="flex flex-wrap gap-x-2">
          <dt className="font-medium">종류</dt>
          <dd>{block.decorative ? '장식 이미지(대체 텍스트 없음)' : '의미 있는 이미지'}</dd>
        </div>
        {!block.decorative && (
          <>
            <div className="flex min-w-0 flex-wrap gap-x-2">
              <dt className="font-medium">국문 대체 텍스트</dt>
              <dd lang="ko" className="min-w-0">
                {block.alt.ko}
              </dd>
            </div>
            <div className="flex min-w-0 flex-wrap gap-x-2">
              <dt className="font-medium">영문 대체 텍스트</dt>
              <dd lang="en" className="min-w-0">
                {block.alt.en}
              </dd>
            </div>
          </>
        )}
        <div className="flex min-w-0 flex-wrap gap-x-2">
          <dt className="font-medium">자산 ID</dt>
          <dd className="min-w-0 font-mono text-xs">{block.assetId}</dd>
        </div>
      </dl>
      <p className="text-muted-fg">
        이 화면에서는 이미지와 대체 텍스트를 바꿀 수 없습니다. 칸 수와 순서는 바꿀 수 있습니다.
      </p>
    </section>
  );
}
