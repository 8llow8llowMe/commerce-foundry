import Link from 'next/link';
import { useEffectEvent, useLayoutEffect, useRef, useState } from 'react';
import {
  reorderExplanationFailure,
  requestReorderExplanation,
  type ReorderExplanationRequest,
} from '@/lib/stock/reorder-explanation';
import {
  observeReorderExplanation,
  type ExplanationObservation,
  type ExplanationOutcome,
  type ExplanationReceipt,
} from '@/lib/stock/reorder-explanation-observer';

type Result = { kind: 'retry' | 'unknown'; message: string };

const tabHidden = () => document.visibilityState === 'hidden';

const RECEIPT_MESSAGES: Record<ExplanationOutcome, string> = {
  SUCCEEDED: '설명 생성 작업이 완료되었습니다.',
  FAILED: '설명 생성 작업이 실패했습니다.',
  CANCELLED: '설명 생성 작업이 취소되었습니다.',
  unavailable: '설명 생성 작업 상태를 확인할 수 없습니다.',
};

export function ReorderExplanationAction({
  skuId,
  calculatedAt,
  operatorId,
  target,
  receipt,
  locked,
  pending,
  acquire,
  release,
  onAccepted,
  onObserved,
  onRefresh,
  onDenied,
}: ReorderExplanationRequest & {
  operatorId: string;
  target: string;
  receipt?: ExplanationReceipt;
  locked: boolean;
  pending: boolean;
  acquire: () => AbortController | null;
  release: (attempt: AbortController) => void;
  onAccepted: (jobId: string) => void;
  onObserved: (jobId: string, outcome: ExplanationObservation) => void;
  onRefresh: (message: string) => void;
  onDenied: (message: string, sessionChanged: boolean) => void;
}) {
  const sent = useRef<AbortController | null>(null);
  const [result, setResult] = useState<Result | null>(null);
  const jobId = receipt?.jobId;
  const outcome = receipt?.outcome;
  const reportOutcome = useEffectEvent(onObserved);

  useLayoutEffect(() => {
    if (jobId && !outcome) {
      return observeReorderExplanation(jobId, (result) => reportOutcome(jobId, result));
    }
  }, [jobId, outcome]);

  // 이 행이 현재 목록 세대에서 벗어나면 늦게 도착한 결과를 화면에 반영하지 않는다.
  useLayoutEffect(
    () => () => {
      const attempt = sent.current;
      if (!attempt) return;
      attempt.abort();
      release(attempt);
    },
    [release],
  );

  async function submit() {
    if (jobId || sent.current || tabHidden()) return;
    const attempt = acquire();
    if (!attempt) return;
    sent.current = attempt;
    setResult(null);
    try {
      const acceptedJobId = await requestReorderExplanation(
        { skuId, calculatedAt },
        operatorId,
        attempt.signal,
      );
      if (!attempt.signal.aborted && !tabHidden()) onAccepted(acceptedJobId);
    } catch (cause: unknown) {
      if (attempt.signal.aborted || tabHidden()) return;
      const failure = reorderExplanationFailure(cause);
      switch (failure.kind) {
        case 'refresh':
          onRefresh(failure.message);
          break;
        case 'session':
        case 'blocked':
          onDenied(failure.message, failure.kind === 'session');
          break;
        case 'retry':
          sent.current = null;
          setResult({ kind: 'retry', message: failure.message });
          break;
        case 'unknown':
          setResult({ kind: 'unknown', message: failure.message });
          break;
      }
    } finally {
      release(attempt);
    }
  }

  return (
    <div className="mt-2 flex flex-col items-start gap-1 text-xs">
      {jobId ? (
        <p role="status">
          {outcome ? RECEIPT_MESSAGES[outcome] : '설명 요청을 접수했습니다.'}{' '}
          <Link
            href={`/jobs/${jobId}`}
            prefetch={false}
            className="font-medium underline underline-offset-4"
            aria-label={`${target} 작업 상태 보기`}
          >
            작업 상태 보기
          </Link>
        </p>
      ) : (
        <button
          type="button"
          disabled={locked || result?.kind === 'unknown'}
          aria-label={`${target} AI 설명 요청`}
          onClick={submit}
          className="rounded-md border border-border px-2 py-1 whitespace-nowrap hover:bg-muted disabled:opacity-50"
        >
          {pending ? '요청 중…' : 'AI 설명 요청'}
        </button>
      )}
      {(result?.kind === 'retry' || result?.kind === 'unknown') && (
        <p role="alert">{result.message}</p>
      )}
    </div>
  );
}
