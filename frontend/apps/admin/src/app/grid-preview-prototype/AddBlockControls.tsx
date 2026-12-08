import { Button } from '@cf/ui';
import { useId, useLayoutEffect, useRef, useState, type KeyboardEvent } from 'react';
import type { Block } from '@/app/grid-preview-prototype/grid-preview-model';

const OPTIONS = [
  { type: 'text', label: '텍스트 추가' },
  { type: 'product', label: '샘플 상품 추가' },
  { type: 'look', label: '샘플 룩 추가' },
  { type: 'group', label: '샘플 그룹 추가' },
] as const;

type AddBlockControlsProps = {
  editLocked: boolean;
  isDragging: boolean;
  allowSampleReferences: boolean;
  onAdd: (type: Block['type']) => string | null;
};

export function AddBlockControls({
  editLocked,
  isDragging,
  allowSampleReferences,
  onAdd,
}: AddBlockControlsProps) {
  const disabled = editLocked || isDragging;
  const available = OPTIONS.filter(
    ({ type }) => allowSampleReferences || type === 'text' || type === 'group',
  );
  const id = useId();
  const [open, setOpen] = useState(false);
  const [problem, setProblem] = useState('');
  const controls = useRef<HTMLDivElement>(null);
  const options = useRef<HTMLDivElement>(null);

  useLayoutEffect(() => {
    if (open) options.current?.querySelector('button')?.focus();
  }, [open]);

  function cancel() {
    setOpen(false);
    setProblem('');
    controls.current?.querySelector('button')?.focus();
  }

  function handleKeyDown(event: KeyboardEvent<HTMLDivElement>) {
    if (!open || isDragging || event.key !== 'Escape' || event.defaultPrevented) return;
    event.preventDefault();
    event.stopPropagation();
    cancel();
  }

  function add(type: Block['type']) {
    const error = onAdd(type);
    if (error) {
      setProblem(error);
      return;
    }
    setOpen(false);
    setProblem('');
  }

  return (
    <div ref={controls} className="space-y-2" onKeyDown={handleKeyDown}>
      <Button
        variant="secondary"
        aria-controls={id}
        aria-expanded={open}
        aria-disabled={disabled && !open}
        className="h-11! rounded-none! aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
        onClick={() => {
          if (open) cancel();
          else if (!disabled) setOpen(true);
        }}
      >
        블록 추가
      </Button>
      <div ref={options} id={id} hidden={!open} role="group" aria-label="추가할 블록 유형">
        <div className="flex flex-wrap gap-2">
          {available.map(({ type, label }) => (
            <Button
              key={type}
              variant="secondary"
              className="h-11! rounded-none!"
              disabled={disabled}
              onClick={() => add(type)}
            >
              {type === 'group' && !allowSampleReferences ? '그룹 추가' : label}
            </Button>
          ))}
          <Button variant="secondary" className="h-11! rounded-none!" onClick={cancel}>
            추가 취소
          </Button>
        </div>
        <div role="status" className="text-sm text-muted-fg">
          {problem}
        </div>
      </div>
    </div>
  );
}
