'use client';

import { Button } from '@cf/ui';
import { useEffect, useId, useRef } from 'react';
import type { PickingBatch } from '@/lib/picking/types';
import { unfinishedChecksWarning } from '@/lib/picking/workbench';

/**
 * 출고 묶음 닫기 확인(#742). 닫기는 되돌리지 않아 네이티브 모달로 한 번 더 묻는다(`HiddenProductConfirmation` 과 같은 방식).
 * 처음 초점은 "취소" 다 — Enter 를 눌러 바로 닫히지 않게. 미검수 · 실패 주문이 남아 있으면 그 수를 경고 한 줄로 함께 읽힌다.
 */
export function CloseBatchConfirmation({
  batch,
  onCancel,
  onConfirm,
}: {
  batch: PickingBatch;
  onCancel: () => void;
  onConfirm: () => void;
}) {
  const id = useId();
  const dialog = useRef<HTMLDialogElement>(null);
  const warning = unfinishedChecksWarning(batch);

  useEffect(() => {
    const modal = dialog.current;
    if (modal && !modal.open) modal.showModal();
    modal?.querySelector<HTMLButtonElement>('[data-cancel]')?.focus();
  }, []);

  const cancel = () => {
    dialog.current?.close();
    onCancel();
  };

  return (
    <dialog
      ref={dialog}
      aria-labelledby={`${id}-title`}
      aria-describedby={warning ? `${id}-description ${id}-warning` : `${id}-description`}
      onCancel={(event) => {
        event.preventDefault();
        cancel();
      }}
      className="m-auto w-[calc(100%-2rem)] max-w-md rounded-md border border-border bg-bg p-5 text-fg backdrop:bg-fg/40"
    >
      <h2 id={`${id}-title`} className="font-semibold">
        출고 묶음을 닫을까요?
      </h2>
      <p className="mt-1 text-sm text-muted-fg">출고 묶음 {batch.batchId}</p>
      <p id={`${id}-description`} className="mt-2 text-sm text-muted-fg">
        닫으면 되돌릴 수 없고, 이 묶음의 주문은 새 묶음에 다시 담을 수 있습니다. 실물 포장 · 인계
        상태를 확인했나요?
      </p>
      {warning && (
        <p id={`${id}-warning`} className="mt-2 text-sm font-medium text-danger">
          {warning}
        </p>
      )}
      <div className="mt-5 flex flex-wrap justify-end gap-2">
        <Button type="button" variant="secondary" onClick={cancel} data-cancel>
          취소
        </Button>
        <Button
          type="button"
          onClick={() => {
            dialog.current?.close();
            onConfirm();
          }}
        >
          묶음 닫기
        </Button>
      </div>
    </dialog>
  );
}
