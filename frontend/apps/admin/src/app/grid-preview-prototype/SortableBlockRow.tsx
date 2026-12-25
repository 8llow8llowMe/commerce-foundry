import type { PageDocumentSpacerSize } from '@cf/ui';
import { useId } from 'react';
import { BlockLayoutFields, DeleteBlockButton } from '@/app/grid-preview-prototype/GridBlockFields';
import type { EditorBlock, SpanField } from '@/app/grid-preview-prototype/grid-preview-model';
import { SortableRow } from '@/app/grid-preview-prototype/SortableBlockList';

type SortableBlockRowProps = {
  item: EditorBlock;
  position: number;
  total: number;
  disabled: boolean;
  spanLocked: boolean;
  onMove: (direction: 'up' | 'down') => void;
  onSpanChange: (field: SpanField, value: number) => void;
  onSpacerSizeChange: (size: PageDocumentSpacerSize) => void;
  /** 끌기·편집 잠금 중에는 막는다(칸 수와 같은 잠금) */
  deleteLocked: boolean;
  onDelete: () => void;
};

export function SortableBlockRow({
  item,
  position,
  total,
  disabled,
  spanLocked,
  onMove,
  onSpanChange,
  onSpacerSizeChange,
  deleteLocked,
  onDelete,
}: SortableBlockRowProps) {
  const positionId = useId();

  return (
    <SortableRow
      sortableId={item.key}
      data-block-key={item.key}
      label={item.label}
      positionId={positionId}
      position={position}
      total={total}
      disabled={disabled}
      onMove={onMove}
      className="flex flex-wrap items-center gap-x-4 gap-y-2"
    >
      <p className="min-w-0 flex-1 text-sm font-medium">{item.label}</p>
      <BlockLayoutFields
        block={item.block}
        label={item.label}
        descriptionId={positionId}
        disabled={spanLocked}
        onSpanChange={onSpanChange}
        onSpacerSizeChange={onSpacerSizeChange}
      />
      <DeleteBlockButton
        label={item.label}
        block={item.block}
        disabled={deleteLocked}
        onDelete={onDelete}
      />
    </SortableRow>
  );
}
