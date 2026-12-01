'use client';

import { Button } from '@cf/ui';
import { useEffect, useId, useRef } from 'react';

export function HiddenProductConfirmation({
  onCancel,
  onConfirm,
}: {
  onCancel: () => void;
  onConfirm: () => void;
}) {
  const id = useId();
  const dialog = useRef<HTMLDialogElement>(null);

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
      aria-describedby={`${id}-description`}
      onCancel={(event) => {
        event.preventDefault();
        cancel();
      }}
      className="m-auto w-[calc(100%-2rem)] max-w-md rounded-md border border-border bg-bg p-5 text-fg backdrop:bg-fg/40"
    >
      <h2 id={`${id}-title`} className="font-semibold">
        숨김 상태로 등록할까요?
      </h2>
      <p id={`${id}-description`} className="mt-2 text-sm text-muted-fg">
        스토어 노출을 켤 때까지 고객 화면에서 이 상품을 볼 수 없습니다.
      </p>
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
          숨김 상태로 등록
        </Button>
      </div>
    </dialog>
  );
}
