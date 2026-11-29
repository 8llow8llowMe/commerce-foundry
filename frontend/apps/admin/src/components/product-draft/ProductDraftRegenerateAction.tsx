'use client';

import { apiFetch } from '@cf/api-client';
import { Button } from '@cf/ui';
import { useRouter } from 'next/navigation';
import { useEffect, useRef, useState, useTransition } from 'react';
import { regenerateConfirmText, type ProductDraft } from '@/lib/product-draft/detail';
import { regenerateBody, regenerateFailure } from '@/lib/product-draft/errors';
import { productDraftPath } from '@/lib/product-draft/form';

/**
 * 다시 만들기(`POST .../{draftId}/regenerate`, 본문 `{generationNo}`) — #360 · BE #359 B3. 검토 대기 · 다시 만들 수 있는 실패에서만 둔다(`canRegenerate`).
 * 다음 회차를 시작하면 지금 제안이 지워지고 회차를 하나 쓴다(첫 생성 포함 3회) — 그래서 한 번 더 확인한다(`regenerateConfirmText`).
 * 본문의 `generationNo` 는 화면에 보이는 지금 회차다(`regenerateBody`). 서버는 같은 회차면 다음 회차를 시작하고, 이미 올랐으면 같은 요청의 재시도로 보고 그대로 200 이라
 * 결과를 모르는 실패(502 · 504 · 연결 끊김) 뒤 다시 눌러도 두 번 만들어지지 않는다. 보내는 중 두 번째 클릭은 ref 로 막는다.
 * 확인 상자가 열리면 "다시 만들기 시작" 으로, "그만두기" 뒤에는 "다시 만들기" 로 포커스를 돌려준다.
 */
export function ProductDraftRegenerateAction({
  draftId,
  generationNo,
}: {
  draftId: string;
  generationNo: number;
}) {
  const router = useRouter();
  const [confirming, setConfirming] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [refreshing, startRefresh] = useTransition();
  const sending = useRef(false);
  const boxRef = useRef<HTMLDivElement>(null);
  const focusNext = useRef<'confirm' | 'trigger' | null>(null);

  useEffect(() => {
    const target = focusNext.current;
    if (target === null) return;
    focusNext.current = null;
    boxRef.current?.querySelector<HTMLButtonElement>(`[data-focus="${target}"]`)?.focus();
  }, [confirming]);

  const send = async () => {
    if (sending.current) return;
    sending.current = true;
    setSaving(true);
    setError(null);
    try {
      await apiFetch<ProductDraft>(`${productDraftPath(draftId)}/regenerate`, {
        method: 'POST',
        json: regenerateBody(generationNo),
      });
      setConfirming(false);
      startRefresh(() => router.refresh());
    } catch (cause) {
      const failure = regenerateFailure(cause);
      setError(failure.message);
      if (failure.refresh) {
        setConfirming(false);
        startRefresh(() => router.refresh());
      }
    } finally {
      sending.current = false;
      setSaving(false);
    }
  };

  const busy = saving || refreshing;
  return (
    <div ref={boxRef} className="flex flex-col gap-2">
      {!confirming ? (
        <div>
          <Button
            data-focus="trigger"
            variant="secondary"
            disabled={busy}
            onClick={() => {
              setError(null);
              focusNext.current = 'confirm';
              setConfirming(true);
            }}
          >
            다시 만들기
          </Button>
        </div>
      ) : (
        <div
          role="group"
          aria-label="다시 만들기 확인"
          className="flex flex-col gap-2 rounded-md bg-muted px-4 py-3"
        >
          <p className="text-sm">{regenerateConfirmText(generationNo)}</p>
          <div className="flex flex-wrap gap-3">
            <Button data-focus="confirm" disabled={busy} onClick={() => void send()}>
              {saving ? '시작하는 중…' : '다시 만들기 시작'}
            </Button>
            <Button
              variant="secondary"
              disabled={busy}
              onClick={() => {
                focusNext.current = 'trigger';
                setConfirming(false);
              }}
            >
              그만두기
            </Button>
          </div>
        </div>
      )}
      {error && (
        <p role="alert" className="text-sm text-danger">
          {error}
        </p>
      )}
    </div>
  );
}
