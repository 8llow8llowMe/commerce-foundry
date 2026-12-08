import { Button } from '@cf/ui';
import { useId, useLayoutEffect, useRef, useState, type KeyboardEvent } from 'react';
import { productReferenceProblem } from '@/app/grid-preview-prototype/grid-preview-draft';
import { ProductReferenceField } from '@/app/grid-preview-prototype/ProductReferenceField';
import type { Block } from '@/app/grid-preview-prototype/grid-preview-model';

const OPTIONS = [
  { type: 'text', label: '텍스트 추가' },
  { type: 'product', label: '상품 참조 추가', sampleLabel: '샘플 상품 추가' },
  { type: 'look', label: '샘플 룩 추가' },
  { type: 'group', label: '그룹 추가', sampleLabel: '샘플 그룹 추가' },
] as const;

type AddBlockControlsProps = {
  editLocked: boolean;
  isDragging: boolean;
  allowSampleReferences: boolean;
  onAdd: (type: Block['type'], productId?: string) => string | null;
};

export function AddBlockControls({
  editLocked,
  isDragging,
  allowSampleReferences,
  onAdd,
}: AddBlockControlsProps) {
  const disabled = editLocked || isDragging;
  const available = OPTIONS.filter(({ type }) => allowSampleReferences || type !== 'look');
  const id = useId();
  const [open, setOpen] = useState(false);
  const [problem, setProblem] = useState('');
  const [productId, setProductId] = useState<string | null>(null);
  const controls = useRef<HTMLDivElement>(null);
  const options = useRef<HTMLDivElement>(null);

  const addingProduct = productId !== null;
  useLayoutEffect(() => {
    if (open) options.current?.querySelector(addingProduct ? 'input' : 'button')?.focus();
  }, [open, addingProduct]);

  function cancel() {
    setOpen(false);
    setProductId(null);
    setProblem('');
    controls.current?.querySelector('button')?.focus();
  }

  function handleKeyDown(event: KeyboardEvent<HTMLDivElement>) {
    if (!open || isDragging || event.key !== 'Escape' || event.defaultPrevented) return;
    event.preventDefault();
    event.stopPropagation();
    cancel();
  }

  function add(type: Block['type'], referenceId?: string) {
    const error = onAdd(type, referenceId);
    if (error) {
      setProblem(error);
      return;
    }
    setOpen(false);
    setProductId(null);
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
        {productId === null ? (
          <div className="flex flex-wrap gap-2">
            {available.map((option) => {
              const { type, label } = option;
              const needsReference = !allowSampleReferences && type === 'product';
              return (
                <Button
                  key={type}
                  variant="secondary"
                  className="h-11! rounded-none!"
                  disabled={disabled}
                  onClick={() => (needsReference ? setProductId('') : add(type))}
                >
                  {allowSampleReferences && 'sampleLabel' in option ? option.sampleLabel : label}
                </Button>
              );
            })}
            <Button variant="secondary" className="h-11! rounded-none!" onClick={cancel}>
              추가 취소
            </Button>
          </div>
        ) : (
          <form
            className="grid max-w-sm gap-2"
            onSubmit={(event) => {
              event.preventDefault();
              if (!disabled && !productReferenceProblem(productId)) add('product', productId);
            }}
          >
            <ProductReferenceField
              label="추가할 상품 ID"
              productId={productId}
              readOnly={disabled}
              showEmptyError={false}
              onChange={setProductId}
            />
            <p className="text-sm text-muted-fg">공개 페이지에는 공개 상태인 상품이 표시됩니다.</p>
            <div className="flex flex-wrap gap-2">
              <Button
                type="submit"
                className="h-11! rounded-none!"
                disabled={disabled || !!productReferenceProblem(productId)}
              >
                상품 블록 추가
              </Button>
              <Button variant="secondary" className="h-11! rounded-none!" onClick={cancel}>
                추가 취소
              </Button>
            </div>
          </form>
        )}
        <div role="status" className="text-sm text-muted-fg">
          {problem}
        </div>
      </div>
    </div>
  );
}
