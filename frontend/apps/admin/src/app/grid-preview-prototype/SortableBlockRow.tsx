import { Button, cx } from '@cf/ui';
import { useSortable } from '@dnd-kit/sortable';
import { CSS } from '@dnd-kit/utilities';
import { useId } from 'react';
import {
  SPANS,
  type EditorBlock,
  type SpanField,
} from '@/app/grid-preview-prototype/grid-preview-model';

type Direction = 'up' | 'down';
export type MoveControl = Direction | 'handle';

const SPAN_CONTROLS = [
  { field: 'desktopSpan', label: 'PC 칸 수' },
  { field: 'mobileSpan', label: '모바일 칸 수' },
] as const;

type SortableBlockRowProps = {
  item: EditorBlock;
  position: number;
  total: number;
  disabled: boolean;
  onMove: (direction: Direction) => void;
  onSpanChange: (field: SpanField, value: number) => void;
};

const MOVE_BUTTON = 'h-11! w-11 rounded-none! px-0!';

export function SortableBlockRow({
  item,
  position,
  total,
  disabled,
  onMove,
  onSpanChange,
}: SortableBlockRowProps) {
  const positionId = useId();
  const {
    attributes,
    listeners,
    setNodeRef,
    setActivatorNodeRef,
    transform,
    transition,
    isDragging,
  } = useSortable({
    id: item.key,
    disabled,
    attributes: { roleDescription: '순서 바꾸기 손잡이' },
  });

  return (
    <li
      ref={setNodeRef}
      data-block-key={item.key}
      style={{ transform: CSS.Translate.toString(transform), transition }}
      className={cx(
        'relative flex min-w-0 flex-wrap items-center gap-x-4 gap-y-2 bg-muted p-3',
        isDragging && 'z-10 ring-2 ring-primary',
      )}
    >
      <div className="flex items-center gap-1">
        <button
          type="button"
          ref={setActivatorNodeRef}
          {...attributes}
          {...listeners}
          aria-label={`${item.label} 순서 바꾸기`}
          aria-describedby={`${attributes['aria-describedby']} ${positionId}`}
          disabled={disabled}
          data-move-control="handle"
          className="size-11 cursor-grab touch-none bg-accent text-sm text-accent-fg hover:opacity-90 active:cursor-grabbing"
        >
          <span aria-hidden="true">⠿</span>
        </button>
        <Button
          aria-label={`${item.label} 위로`}
          aria-describedby={positionId}
          data-move-control="up"
          variant="secondary"
          className={MOVE_BUTTON}
          disabled={disabled || position === 1}
          onClick={() => onMove('up')}
        >
          <span aria-hidden="true">↑</span>
        </Button>
        <Button
          aria-label={`${item.label} 아래로`}
          aria-describedby={positionId}
          data-move-control="down"
          variant="secondary"
          className={MOVE_BUTTON}
          disabled={disabled || position === total}
          onClick={() => onMove('down')}
        >
          <span aria-hidden="true">↓</span>
        </Button>
      </div>
      <p className="min-w-0 flex-1 text-sm font-medium">{item.label}</p>
      <span id={positionId} className="sr-only">
        {position}번째 블록, 전체 {total}개
      </span>
      <div className="flex flex-wrap items-center gap-3">
        {SPAN_CONTROLS.map(({ field, label }) => (
          <label key={field} className="flex items-center gap-2 text-sm">
            {label}
            <select
              aria-label={`${item.label} ${label}`}
              aria-describedby={positionId}
              className="h-11 border border-border bg-bg px-2"
              value={item.block[field]}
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
    </li>
  );
}
