'use client';

import { Button } from '@cf/ui';
import Link from 'next/link';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import type { ApplyJob } from '@/lib/cafe24-detail-image/contract';
import { fetchApplyJob, resultIssue } from '@/lib/cafe24-detail-image/request';

const APPLIED =
  '반영 작업이 성공으로 끝났습니다. 바뀐 이미지 수는 이 화면에서 알 수 없습니다(하나도 바뀌지 않았을 수 있습니다). 상품 본문에서 확인해 주세요.';
const APPLY_STOPPED =
  '실패나 취소로 끝나도 고른 이미지 중 일부는 이미 공개됐거나 본문이 바뀌었을 수 있습니다. 상품 본문을 확인해 주세요. 위 안내에 다른 방법이 없으면 같은 가져오기 작업에서 다시 요청해 주세요. 보관 기간이 지났으면 이미지를 다시 가져와야 합니다.';
const SUCCESS_NOTE =
  '위 작업 상태는 작업이 오류 없이 끝났는지만 알려 줍니다. 본문이 바뀌었는지는 위 결과 설명을 읽고 상품 본문에서 확인해 주세요.';
const LIMIT_OVER = { kind: 'error', message: '다시 불러올 수 있습니다.' } as const;
const UNKNOWN_VALUE = '확인할 수 없음';

/**
 * 끝난 반영 작업의 대상과 결과(#678). 작업이 성공해도 바뀐 이미지가 없을 수 있어, 바뀐 수는 서버의 결과 이름 · 설명과 함께만 보인다.
 * 실패 이유는 서버 문장(`JobFields`)이 알린다.
 */
export function ApplyJobResult({
  jobId,
  succeeded,
  reader,
}: {
  jobId: string;
  /** 성공으로 끝났는가. 아니면 실패 · 취소다 */
  succeeded: boolean;
  /** 결과를 볼 수 있는 계정. 없으면 조회하지 않는다 */
  reader: string | null;
}) {
  const [job, setJob] = useState<ApplyJob | null>(null);
  const [issue, setIssue] = useState<ReturnType<typeof resultIssue> | null>(null);
  const [round, setRound] = useState(0);
  const headingRef = useRef<HTMLHeadingElement>(null);

  useEffect(() => {
    if (!reader) return;
    const controller = new AbortController();
    fetchApplyJob(jobId, controller.signal).then(
      (value) => !controller.signal.aborted && setJob(value),
      (cause: unknown) => !controller.signal.aborted && setIssue(resultIssue(cause)),
    );
    return () => controller.abort();
  }, [jobId, reader, round]);

  // 다시 불러오기에 성공하면 누른 버튼이 사라진다
  useEffect(() => {
    if (job && round > 0) headingRef.current?.focus();
  }, [job, round]);

  // 요청 제한이 풀리면 다시 불러올 수 있다
  useEffect(() => {
    if (issue?.kind !== 'limited') return;
    const timer = window.setTimeout(() => setIssue(LIMIT_OVER), issue.waitMs);
    return () => window.clearTimeout(timer);
  }, [issue]);

  const reading = reader !== null && !job && !issue;
  const waiting = issue?.kind === 'limited';
  const retryable = issue ? issue.kind === 'error' || waiting : reading && round > 0;

  function reload() {
    if (reading || waiting) return;
    setIssue(null);
    setRound(round + 1);
  }

  const outcome = succeeded ? job?.outcome : null;
  const count = (value: number | null | undefined) =>
    typeof value === 'number' ? `${value}장` : UNKNOWN_VALUE;

  return (
    <section
      aria-labelledby="apply-result"
      className="flex flex-col items-start gap-3 rounded-md border border-border p-4 text-sm"
    >
      <h2
        id="apply-result"
        ref={headingRef}
        tabIndex={-1}
        className="text-base font-semibold outline-none"
      >
        반영 결과
      </h2>
      {job && (
        <dl className="grid w-full grid-cols-1 gap-x-6 gap-y-3 sm:grid-cols-[10rem_1fr]">
          <Field label="상품 아이디">
            <IdLink base="/products" id={job.productId} />
          </Field>
          <Field label="가져오기 작업">
            <IdLink base="/jobs" id={job.transferJobId} />
          </Field>
          <Field label="고른 이미지">{count(job.approvedImages)}</Field>
          <Field label="바뀐 이미지">{count(outcome && job.replacedImages)}</Field>
        </dl>
      )}
      <p role="status" className="empty:hidden">
        {outcome && (
          <>
            <span className="font-medium">{outcome.name}</span>{' '}
            <span className="text-muted-fg">{outcome.description}</span>
          </>
        )}
      </p>
      {!succeeded ? (
        <p>{APPLY_STOPPED}</p>
      ) : reading && round === 0 ? (
        <p className="text-muted-fg">불러오는 중…</p>
      ) : (
        <p>{outcome ? SUCCESS_NOTE : APPLIED}</p>
      )}
      {issue && (
        <p role="alert" className="text-danger">
          {issue.kind === 'limited'
            ? '요청이 많습니다. 기다린 뒤 다시 불러올 수 있습니다.'
            : issue.message}
        </p>
      )}
      {retryable && (
        <Button
          variant="secondary"
          aria-disabled={reading || waiting || undefined}
          className="aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
          onClick={reload}
        >
          {reading ? '불러오는 중…' : '다시 불러오기'}
        </Button>
      )}
    </section>
  );
}

function Field({ label, children }: { label: string; children: ReactNode }) {
  return (
    <>
      <dt className="text-muted-fg">{label}</dt>
      <dd className="min-w-0 break-all">{children}</dd>
    </>
  );
}

function IdLink({ base, id }: { base: string; id: string | null }) {
  if (!id) return UNKNOWN_VALUE;
  return (
    <Link href={`${base}/${id}`} className="underline underline-offset-4">
      {id}
    </Link>
  );
}
