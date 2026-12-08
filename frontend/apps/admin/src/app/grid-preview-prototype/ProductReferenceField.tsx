import { cx } from '@cf/ui';
import { useId } from 'react';
import { productReferenceProblem } from '@/app/grid-preview-prototype/grid-preview-draft';

export function ProductReferenceField({
  label,
  productId,
  readOnly,
  showEmptyError = true,
  onChange,
}: {
  label: string;
  productId: string;
  readOnly: boolean;
  showEmptyError?: boolean;
  onChange: (productId: string) => void;
}) {
  const id = useId();
  const error = productId || showEmptyError ? productReferenceProblem(productId) : null;
  return (
    <div className="grid min-w-0 gap-1">
      <label htmlFor={id} className="text-sm font-medium">
        {label}
      </label>
      <input
        id={id}
        type="text"
        inputMode="numeric"
        value={productId}
        readOnly={readOnly}
        aria-invalid={!!error || undefined}
        aria-describedby={error ? `${id}-error` : undefined}
        className={cx(
          'h-11 w-full min-w-0 border bg-bg px-2 text-sm',
          error ? 'border-danger' : 'border-border',
        )}
        onChange={(event) => onChange(event.currentTarget.value)}
      />
      {error && (
        <p id={`${id}-error`} className="text-sm text-danger">
          {error}
        </p>
      )}
    </div>
  );
}
