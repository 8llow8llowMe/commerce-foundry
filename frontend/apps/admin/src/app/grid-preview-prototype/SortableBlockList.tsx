import { Button, cx } from '@cf/ui';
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
  useSortable,
  verticalListSortingStrategy,
} from '@dnd-kit/sortable';
import { CSS } from '@dnd-kit/utilities';
import { useRef, type ReactNode } from 'react';

export const DRAG_INSTRUCTIONS =
  '손잡이를 끌어 순서를 바꿀 수 있습니다. 키보드로는 스페이스바나 Enter로 집고 위·아래 방향키로 이동한 뒤 스페이스바나 Enter로 놓습니다. 이동 중 Tab으로도 놓을 수 있으며 Esc로 취소합니다. 위로·아래로 버튼으로도 이동할 수 있습니다.';

type Direction = 'up' | 'down';
export type MoveControl = Direction | 'handle';

/** 목록 끝에서 같은 버튼을 쓸 수 없으면 옮긴 블록의 반대 버튼으로 돌아간다 */
export function focusControlAfterMove(
  control: MoveControl,
  to: number,
  total: number,
): MoveControl {
  if (control === 'up' && to === 0) return 'down';
  if (control === 'down' && to === total - 1) return 'up';
  return control;
}

/** 순서 바꾸기 목록. 최상위와 그룹마다 따로 두어 끌기가 자기 목록 밖으로 나가지 않는다 */
export function SortableBlockList({
  id,
  items,
  onMove,
  onDraggingChange,
  children,
}: {
  id: string;
  items: readonly { key: string; label: string }[];
  onMove: (from: number, to: number) => void;
  onDraggingChange: (dragging: boolean) => void;
  children: ReactNode;
}) {
  const hasMovedOverAnotherBlock = useRef(false);
  const sensors = useSensors(
    useSensor(PointerSensor, { activationConstraint: { distance: 4 } }),
    useSensor(KeyboardSensor, { coordinateGetter: sortableKeyboardCoordinates }),
  );
  const indexOf = (itemId: UniqueIdentifier) => items.findIndex(({ key }) => key === itemId);
  const nameOf = (itemId: UniqueIdentifier) => items[indexOf(itemId)]?.label ?? '블록';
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

  return (
    <DndContext
      id={id}
      sensors={sensors}
      collisionDetection={closestCenter}
      onDragStart={() => {
        hasMovedOverAnotherBlock.current = false;
        onDraggingChange(true);
      }}
      onDragEnd={({ active, over }) => {
        onDraggingChange(false);
        if (over) onMove(indexOf(active.id), indexOf(over.id));
      }}
      onDragCancel={() => onDraggingChange(false)}
      accessibility={{
        announcements,
        screenReaderInstructions: { draggable: DRAG_INSTRUCTIONS },
      }}
    >
      <SortableContext items={items.map(({ key }) => key)} strategy={verticalListSortingStrategy}>
        {children}
      </SortableContext>
    </DndContext>
  );
}

const MOVE_BUTTON = 'h-11! w-11 rounded-none! px-0!';

/** 순서를 바꿀 수 있는 한 행. 자기 조작이 하위 목록의 조작보다 DOM에서 앞에 있어야 초점을 되찾는다 */
export function SortableRow({
  sortableId,
  label,
  positionId,
  position,
  total,
  disabled,
  onMove,
  className,
  children,
  ...dataAttributes
}: {
  sortableId: string;
  label: string;
  positionId: string;
  position: number;
  total: number;
  disabled: boolean;
  onMove: (direction: Direction) => void;
  className: string;
  children: ReactNode;
  'data-block-key'?: string;
  'data-child-key'?: string;
}) {
  const {
    attributes,
    listeners,
    setNodeRef,
    setActivatorNodeRef,
    transform,
    transition,
    isDragging,
  } = useSortable({
    id: sortableId,
    disabled,
    attributes: { roleDescription: '순서 바꾸기 손잡이' },
  });

  return (
    <li
      ref={setNodeRef}
      {...dataAttributes}
      style={{ transform: CSS.Translate.toString(transform), transition }}
      className={cx(
        'relative min-w-0 bg-muted p-3',
        className,
        isDragging && 'z-10 ring-2 ring-primary',
      )}
    >
      <div className="flex items-center gap-1">
        <button
          type="button"
          ref={setActivatorNodeRef}
          {...attributes}
          {...listeners}
          aria-label={`${label} 순서 바꾸기`}
          aria-describedby={`${attributes['aria-describedby']} ${positionId}`}
          disabled={disabled}
          data-move-control="handle"
          className="size-11 cursor-grab touch-none bg-accent text-sm text-accent-fg hover:opacity-90 active:cursor-grabbing"
        >
          <span aria-hidden="true">⠿</span>
        </button>
        <Button
          aria-label={`${label} 위로`}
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
          aria-label={`${label} 아래로`}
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
      <span id={positionId} className="sr-only">
        {position}번째 블록, 전체 {total}개
      </span>
      {children}
    </li>
  );
}
