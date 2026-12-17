import { Button, Checkbox, cx } from '@cf/ui';
import { useId, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { AddBlockControls } from '@/app/grid-preview-prototype/AddBlockControls';
import { textRunProblem } from '@/app/grid-preview-prototype/grid-preview-draft';
import {
  MAX_BLOCK_DEPTH,
  referenceIdOf,
  SPANS,
  type AddableBlockType,
  type Block,
  type EditorBlock,
  type ImageBlock,
  type SpanField,
  type TextMark,
} from '@/app/grid-preview-prototype/grid-preview-model';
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
  image: '이미지',
} satisfies Record<Block['type'], string>;

export function BlockSpanFields({
  block,
  label,
  descriptionId,
  disabled,
  onSpanChange,
}: {
  block: Block;
  label: string;
  descriptionId: string;
  disabled: boolean;
  onSpanChange: (field: SpanField, value: number) => void;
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
    </div>
  );
}

type BlockPath = readonly number[];
type GroupLayoutProps = {
  label: string;
  blocks: Block[];
  path?: BlockPath;
  draftItems: readonly EditorBlock[];
  draftVersion: number;
  disabled: boolean;
  allowSampleReferences: boolean;
  fetchImpl: typeof fetch;
  onAdd: (path: BlockPath, type: AddableBlockType, referenceId?: string) => string | null;
  onSpanChange: (path: BlockPath, field: SpanField, span: number) => void;
  onTextChange: (path: BlockPath, run: number, text: string) => void;
  onMarkChange: (path: BlockPath, run: number, mark: TextMark, checked: boolean) => void;
  onReferenceChange: (path: BlockPath, referenceId: string) => void;
  /** 이미지 편집(FE-2)을 켠 실제 페이지만 준다. 없으면 하위 이미지는 읽기 전용이고 이미지 추가가 없다 */
  imageUpload?: PageImageUploadTarget | null;
  /** "이미지 추가"를 누를 때(업로드 전) 그 그룹에 더할 수 있는지 본다 */
  onCheckImage?: (path: BlockPath) => string | null;
  renderImage?: (path: BlockPath, label: string, block: ImageBlock) => ReactNode;
};

export function GroupLayoutFields({ label, blocks, path = [], ...props }: GroupLayoutProps) {
  const {
    draftItems,
    disabled,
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

  useLayoutEffect(() => {
    if (!focusNewChild.current) return;
    focusNewChild.current = false;
    const row = list.current?.lastElementChild;
    (row?.querySelector<HTMLElement>('textarea, input') ?? row?.querySelector('select'))?.focus();
  }, [blocks.length]);

  function add(type: AddableBlockType, referenceId?: string) {
    const error = onAdd(path, type, referenceId);
    // 끌기 중에 업로드를 마친 이미지가 들어오면(잠긴 동안) 포커스를 옮기지 않는다
    focusNewChild.current = !error && !disabled;
    return error;
  }

  return (
    <fieldset className="min-w-0 space-y-3 border border-border p-3">
      <legend className="px-1 text-sm font-semibold">{label} 레이아웃</legend>
      <ol ref={list} role="list" className="space-y-2">
        {blocks.map((block, index) => {
          const childPath = [...path, index];
          const childLabel = `${label} 하위 블록 ${index + 1}`;
          const childId = `${id}-child-${index}`;
          return (
            <li key={index} className="min-w-0 space-y-2 bg-muted p-3">
              <p id={childId} className="text-sm font-medium">
                {index + 1}. {BLOCK_TYPES[block.type]}
              </p>
              <BlockSpanFields
                block={block}
                label={childLabel}
                descriptionId={childId}
                disabled={disabled}
                onSpanChange={(field, span) => props.onSpanChange(childPath, field, span)}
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
                  renderImage(childPath, childLabel, block)
                ) : (
                  <ImageBlockFields label={childLabel} block={block} />
                ))}
              {block.type === 'group' && (
                <GroupLayoutFields
                  {...props}
                  label={childLabel}
                  blocks={block.children}
                  path={childPath}
                />
              )}
            </li>
          );
        })}
      </ol>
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
        onCheckImage={props.onCheckImage && (() => props.onCheckImage!(path))}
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
