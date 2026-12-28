'use client';

import { Button } from '@cf/ui';
import { useEffect, useId, useRef } from 'react';
import { useDictionary } from '@/components/i18n/LocaleProvider';

const ARIA_DISABLED = 'aria-disabled:cursor-not-allowed aria-disabled:opacity-50';
/** 창이 열린 직후 확인 버튼이 포인터 누름을 받지 않는 시간 */
export const CONFIRM_GUARD_MS = 500;

/**
 * 탈퇴 요청을 보내기 전의 마지막 확인(#1935). 네이티브 모달 `<dialog>` 라 바깥은 inert 이고 초점이 안에 갇힌다.
 * 초점은 되돌릴 수 있는 '취소' 에서 시작한다. 보내는 동안에는 ESC · 취소로 닫히지 않고, 브라우저가 그래도 닫으면(연속 ESC ·
 * 뒤로 가기 제스처) 다시 연다. 버튼은 `disabled` 대신 `aria-disabled` 로 막는다 — 초점이 문서로 떨어지지 않게.
 * 폼 버튼을 더블클릭하면 두 번째가 같은 자리에 뜬 확인 버튼에 떨어질 수 있어, 열린 직후의 포인터 누름은 무시한다.
 */
export function WithdrawalConfirm({
  email,
  pending,
  onConfirm,
  onCancel,
}: {
  /** 탈퇴할 계정 */
  email: string;
  pending: boolean;
  onConfirm: () => void;
  onCancel: () => void;
}) {
  const t = useDictionary().account.withdrawal.run;
  const dialog = useRef<HTMLDialogElement>(null);
  const cancel = useRef<HTMLDivElement>(null);
  const openedAt = useRef(0);
  const id = useId();

  useEffect(() => {
    if (!dialog.current?.open) dialog.current?.showModal();
    openedAt.current = performance.now();
    cancel.current?.querySelector('button')?.focus();
  }, []);

  return (
    <dialog
      ref={dialog}
      role="alertdialog"
      aria-labelledby={`${id}-title`}
      aria-describedby={`${id}-text`}
      onKeyDown={(event) => {
        if (pending && event.key === 'Escape') event.preventDefault();
      }}
      onCancel={(event) => {
        if (pending) event.preventDefault();
      }}
      onClose={() => {
        if (pending) dialog.current?.showModal();
        else onCancel();
      }}
      className="m-auto w-[calc(100%-2rem)] max-w-sm bg-bg p-6 text-fg backdrop:bg-fg/40"
    >
      <h3 id={`${id}-title`} className="text-lg font-medium break-keep">
        {t.confirmTitle}
      </h3>
      <div id={`${id}-text`} className="mt-3 flex flex-col gap-2 text-sm break-keep">
        <p>{t.confirmText}</p>
        <p className="font-medium wrap-anywhere">
          {t.target}: {email}
        </p>
      </div>
      <p role="status" className="mt-3 text-sm break-keep text-muted-fg">
        {pending ? t.submitting : ''}
      </p>
      <div ref={cancel} className="mt-6 flex gap-2">
        <Button
          variant="secondary"
          aria-disabled={pending}
          onClick={() => {
            if (!pending) dialog.current?.close();
          }}
          className={`h-12 flex-1 ${ARIA_DISABLED}`}
        >
          {t.cancel}
        </Button>
        <Button
          aria-disabled={pending}
          onClick={(event) => {
            // 키보드로 누르면 detail 이 0 이다 — 막지 않는다
            const stray =
              event.detail > 0 && performance.now() - openedAt.current < CONFIRM_GUARD_MS;
            if (!pending && !stray) onConfirm();
          }}
          className={`h-12 flex-1 ${ARIA_DISABLED}`}
        >
          {t.confirmSubmit}
        </Button>
      </div>
    </dialog>
  );
}
