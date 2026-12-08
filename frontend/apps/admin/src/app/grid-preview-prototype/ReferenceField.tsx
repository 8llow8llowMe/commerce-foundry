import { cx } from '@cf/ui';
import { useId } from 'react';
import { referenceProblem } from '@/app/grid-preview-prototype/grid-preview-draft';
import type { ReferenceType } from '@/app/grid-preview-prototype/grid-preview-model';

export function ReferenceField({
  label,
  referenceType,
  referenceId,
  readOnly,
  showEmptyError = true,
  onChange,
}: {
  label: string;
  referenceType: ReferenceType;
  referenceId: string;
  readOnly: boolean;
  showEmptyError?: boolean;
  onChange: (referenceId: string) => void;
}) {
  const id = useId();
  const error = referenceId || showEmptyError ? referenceProblem(referenceType, referenceId) : null;
  return (
    <div className="grid min-w-0 gap-1">
      <label htmlFor={id} className="text-sm font-medium">
        {label}
      </label>
      <input
        id={id}
        type="text"
        inputMode="numeric"
        value={referenceId}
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
