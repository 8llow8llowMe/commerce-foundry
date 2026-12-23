import { Button } from '@cf/ui';
import { useId, useLayoutEffect, useRef, useState, type KeyboardEvent } from 'react';
import { referenceProblem } from '@/app/grid-preview-prototype/grid-preview-draft';
import {
  REFERENCE_NAMES,
  isReferenceType,
  type AddableBlockType,
  type ReferenceType,
} from '@/app/grid-preview-prototype/grid-preview-model';
import {
  PageImageUploadField,
  type PageImageUploadTarget,
} from '@/app/grid-preview-prototype/PageImageBlockFields';
import { ReferenceCatalogPicker } from '@/app/grid-preview-prototype/ReferenceCatalogPicker';
import { ReferenceField } from '@/app/grid-preview-prototype/ReferenceField';
import { ProductPickField } from '@/components/display/ProductPickField';
import type { ProductFormItem } from '@/lib/display/form';

const PRODUCT_PICK_MAX = 20;

const OPTIONS = [
  { type: 'text', label: '텍스트 추가' },
  { type: 'product', label: '상품 참조 추가', sampleLabel: '샘플 상품 추가' },
  { type: 'look', label: '룩 참조 추가', sampleLabel: '샘플 룩 추가' },
  { type: 'group', label: '그룹 추가', sampleLabel: '샘플 그룹 추가' },
  { type: 'spacer', label: '여백 추가' },
  { type: 'hero', label: '히어로 추가' },
  { type: 'story', label: '스토리 추가' },
  { type: 'detail', label: '디테일 추가' },
  { type: 'image', label: '이미지 추가' },
] as const;

type AddBlockControlsProps = {
  editLocked: boolean;
  isDragging: boolean;
  allowSampleReferences: boolean;
  fetchImpl: typeof fetch;
  group?: { label: string; canAddGroup: boolean };
  /** 이미지 편집(FE-2)을 켠 실제 페이지만 준다. 없으면 이미지 추가를 보이지 않는다(합성 프로토타입·플래그 꺼짐) */
  imageUpload?: PageImageUploadTarget | null;
  /** "이미지 추가"를 누를 때(업로드 전) 블록 수·문서 크기 한도를 먼저 본다. 문구를 돌려주면 파일 칸을 열지 않는다 */
  onCheckImage?: () => string | null;
  /** 이미지는 업로드를 확정한 자산 ID를 `referenceId` 자리로 넘긴다 */
  onAdd: (type: AddableBlockType, referenceId?: string) => string | null;
  onAddProductPick?: (productIds: readonly string[]) => string | null;
};

export function AddBlockControls({
  editLocked,
  isDragging,
  allowSampleReferences,
  fetchImpl,
  group,
  imageUpload,
  onCheckImage,
  onAdd,
  onAddProductPick,
}: AddBlockControlsProps) {
  const blockOptions = OPTIONS.filter(
    ({ type }) =>
      (type !== 'image' || !!imageUpload) &&
      (!group || (type !== 'text' && (type !== 'group' || group.canAddGroup))),
  );
  const disabled = editLocked || isDragging;
  const id = useId();
  const [open, setOpen] = useState(false);
  const [problem, setProblem] = useState('');
  const [reference, setReference] = useState<{ type: ReferenceType; id: string } | null>(null);
  const [addingImage, setAddingImage] = useState(false);
  const [productPick, setProductPick] = useState<ProductFormItem[] | null>(null);
  const addingProductPick = productPick !== null;
  const controls = useRef<HTMLDivElement>(null);
  const options = useRef<HTMLDivElement>(null);
  const referenceForm = useRef<HTMLFormElement>(null);

  const addingReference = reference !== null;
  useLayoutEffect(() => {
    if (open) {
      options.current
        ?.querySelector(addingReference || addingImage || addingProductPick ? 'input' : 'button')
        ?.focus();
    }
  }, [open, addingReference, addingImage, addingProductPick]);

  const referenceError = reference && referenceProblem(reference.type, reference.id);
  const referenceName = reference && REFERENCE_NAMES[reference.type];

  function focusReferenceInput() {
    referenceForm.current?.querySelector('input')?.focus();
  }

  function cancel() {
    setOpen(false);
    setReference(null);
    setAddingImage(false);
    setProductPick(null);
    setProblem('');
    controls.current?.querySelector('button')?.focus();
  }

  function handleKeyDown(event: KeyboardEvent<HTMLDivElement>) {
    if (!open || isDragging || event.key !== 'Escape' || event.defaultPrevented) return;
    event.preventDefault();
    event.stopPropagation();
    cancel();
  }

  function add(type: AddableBlockType, referenceId?: string) {
    const error = onAdd(type, referenceId);
    if (error) {
      setProblem(error);
      return;
    }
    setOpen(false);
    setReference(null);
    setAddingImage(false);
    setProblem('');
  }

  return (
    <div ref={controls} className="space-y-2" onKeyDown={handleKeyDown}>
      <Button
        variant="secondary"
        aria-label={group ? `${group.label}에 하위 블록 추가` : undefined}
        aria-controls={id}
        aria-expanded={open}
        aria-disabled={disabled && !open}
        className="h-11! rounded-none! aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
        onClick={() => {
          if (open) cancel();
          else if (!disabled) setOpen(true);
        }}
      >
        {group ? '하위 블록 추가' : '블록 추가'}
      </Button>
      <div ref={options} id={id} hidden={!open} role="group" aria-label="추가할 블록 유형">
        {productPick !== null && onAddProductPick ? (
          <div className="grid max-w-lg gap-2">
            <fieldset disabled={disabled} className="min-w-0">
              <ProductPickField
                max={PRODUCT_PICK_MAX}
                surface="공개 페이지"
                products={productPick}
                errors={[]}
                fetchImpl={fetchImpl}
                onChange={(products) => {
                  setProductPick(products);
                  setProblem('');
                }}
              />
              <Button
                className="mt-2 h-11! rounded-none!"
                disabled={productPick.length === 0 || disabled}
                onClick={() => {
                  const error = onAddProductPick(productPick.map(({ productId }) => productId));
                  if (error) {
                    setProblem(error);
                    return;
                  }
                  setOpen(false);
                  setProductPick(null);
                  setProblem('');
                }}
              >
                선택한 상품으로 그룹 추가
              </Button>
            </fieldset>
            <div>
              <Button variant="secondary" className="h-11! rounded-none!" onClick={cancel}>
                추가 취소
              </Button>
            </div>
          </div>
        ) : addingImage && imageUpload ? (
          <div className="grid max-w-sm gap-2">
            <PageImageUploadField
              label={group ? `${group.label}에 추가할 이미지 파일` : '추가할 이미지 파일'}
              target={imageUpload}
              disabled={disabled}
              onAsset={(assetId) => add('image', assetId)}
            />
            <p className="text-sm text-muted-fg">
              올리면 이미지 블록이 추가됩니다. 추가한 뒤 대체 텍스트를 입력하거나 장식 이미지로
              표시해야 저장할 수 있습니다.
            </p>
            <div>
              <Button variant="secondary" className="h-11! rounded-none!" onClick={cancel}>
                추가 취소
              </Button>
            </div>
          </div>
        ) : !reference ? (
          <div className="flex flex-wrap gap-2">
            {blockOptions.map((option) => {
              const { type, label } = option;

              return (
                <Button
                  key={type}
                  variant="secondary"
                  className="h-11! rounded-none!"
                  disabled={disabled}
                  onClick={() => {
                    if (type === 'image') {
                      const error = onCheckImage?.() ?? null;
                      setProblem(error ?? '');
                      if (!error) setAddingImage(true);
                    } else if (!allowSampleReferences && isReferenceType(type)) {
                      setReference({ type, id: '' });
                    } else {
                      add(type);
                    }
                  }}
                >
                  {allowSampleReferences && 'sampleLabel' in option ? option.sampleLabel : label}
                </Button>
              );
            })}
            {onAddProductPick && (
              <Button
                variant="secondary"
                className="h-11! rounded-none!"
                disabled={disabled}
                onClick={() => {
                  setProblem('');
                  setProductPick([]);
                }}
              >
                상품 픽 추가
              </Button>
            )}
            <Button variant="secondary" className="h-11! rounded-none!" onClick={cancel}>
              추가 취소
            </Button>
          </div>
        ) : (
          <div className="grid max-w-sm gap-2">
            <form
              ref={referenceForm}
              className="grid gap-2"
              onSubmit={(event) => {
                event.preventDefault();
                if (!disabled && !referenceError) add(reference.type, reference.id);
              }}
            >
              <ReferenceField
                label={`추가할 ${referenceName} ID`}
                referenceType={reference.type}
                referenceId={reference.id}
                readOnly={disabled}
                showEmptyError={false}
                onChange={(id) => setReference({ ...reference, id })}
              />
              <p className="text-sm text-muted-fg">
                {reference.type === 'look'
                  ? '룩 기능이 켜져 있을 때 공개 상태인 룩이 공개 페이지에 표시됩니다.'
                  : '공개 페이지에는 공개 상태인 상품이 표시됩니다.'}
              </p>
              <div className="flex flex-wrap gap-2">
                <Button
                  type="submit"
                  className="h-11! rounded-none!"
                  disabled={disabled || !!referenceError}
                >
                  {referenceName} 블록 추가
                </Button>
                <Button variant="secondary" className="h-11! rounded-none!" onClick={cancel}>
                  추가 취소
                </Button>
              </div>
            </form>
            {!disabled && (
              <ReferenceCatalogPicker
                type={reference.type}
                fetchImpl={fetchImpl}
                onClose={focusReferenceInput}
                onSelect={(id) => setReference({ ...reference, id })}
              />
            )}
          </div>
        )}
        <div role="status" className="text-sm text-muted-fg">
          {problem}
        </div>
      </div>
    </div>
  );
}
