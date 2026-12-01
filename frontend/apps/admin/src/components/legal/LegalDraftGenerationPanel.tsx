'use client';

import { ApiError, apiFetch, createIdempotencyKey } from '@cf/api-client';
import { Button, Checkbox } from '@cf/ui';
import { useEffect, useId, useRef, useState } from 'react';
import { formatWait } from '@/lib/auth/login-cooldown';
import { useLoginCooldown } from '@/lib/auth/use-login-cooldown';
import {
  FACT_LIMIT,
  GENERATION_STATUS,
  LEGAL_GENERATION_OPERATOR_HEADER,
  LEGAL_GENERATION_PATH,
  isFactValue,
  readAcceptedJob,
  readGenerationJob,
  readGenerationTemplate,
  type GenerationInput,
  type GenerationJob,
  type GenerationTemplate,
} from '@/lib/legal/generation';
import type { LegalQuery } from '@/lib/legal/query';
import { LOCALE_LABELS, TYPE_LABELS, legalTemplatePath } from '@/lib/legal/types';

type Attempt = { key: string; input: GenerationInput };
type Receipt = { jobId: string; progress: GenerationJob | null };

export function LegalDraftGenerationPanel({
  query,
  operatorId,
  onUnconfirmedChange,
}: {
  query: LegalQuery;
  operatorId: string;
  onUnconfirmedChange?: (unconfirmed: boolean) => void;
}) {
  const id = useId();
  const opener = useRef<HTMLDivElement>(null);
  const cooldown = useLoginCooldown();
  const heading = useRef<HTMLHeadingElement | null>(null);
  const pending = useRef<AbortController | null>(null);
  const [template, setTemplate] = useState<GenerationTemplate | null>(null);
  const [facts, setFacts] = useState<Record<string, string>>({});
  const [review, setReview] = useState<GenerationInput | null>(null);
  const [confirmed, setConfirmed] = useState(false);
  const [attempt, setAttempt] = useState<Attempt | null>(null);
  const [receipt, setReceipt] = useState<Receipt | null>(null);
  const [busy, setBusy] = useState(false);
  const [locked, setLocked] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const step = receipt ? 'receipt' : review ? 'review' : template ? 'facts' : 'closed';
  const previousStep = useRef(step);
  const busyOrLimited = busy || cooldown.remainingSec > 0;

  useEffect(
    () => () => {
      pending.current?.abort();
      onUnconfirmedChange?.(false);
    },
    [onUnconfirmedChange],
  );
  useEffect(() => {
    if (step !== 'closed') heading.current?.focus();
    else if (previousStep.current !== 'closed')
      (opener.current?.querySelector('button') ?? heading.current)?.focus();
    previousStep.current = step;
  }, [step]);

  function clearForm() {
    setTemplate(null);
    setFacts({});
    setReview(null);
    setConfirmed(false);
    setAttempt(null);
    onUnconfirmedChange?.(false);
  }

  async function run<T>(
    request: (signal: AbortSignal) => Promise<T>,
    success: (value: T) => void,
    fail: (cause: unknown) => void,
  ) {
    if (pending.current || cooldown.remainingSec > 0) return;
    const controller = new AbortController();
    pending.current = controller;
    let timedOut = false;
    const deadline = setTimeout(() => {
      timedOut = true;
      controller.abort();
    }, 15_000);
    setBusy(true);
    setError(null);
    try {
      const result = await request(controller.signal);
      if (timedOut) throw new Error('Legal generation request timed out');
      if (!controller.signal.aborted) success(result);
    } catch (cause) {
      if (controller.signal.aborted && !timedOut) return;
      if (
        cause instanceof ApiError &&
        cause.status !== null &&
        [401, 403, 404].includes(cause.status)
      ) {
        clearForm();
        setReceipt(null);
        setLocked(true);
        setError('작업에 접근할 수 없습니다. 현재 로그인 계정과 권한을 확인해 주세요.');
      } else if (!cooldown.startFrom(cause)) fail(cause);
    } finally {
      clearTimeout(deadline);
      if (pending.current === controller) pending.current = null;
      if (!controller.signal.aborted || timedOut) setBusy(false);
    }
  }

  function open() {
    void run(
      async (signal) =>
        readGenerationTemplate(
          await apiFetch<unknown>(legalTemplatePath(query.type, query.locale), {
            cache: 'no-store',
            signal,
          }),
          query,
        ),
      setTemplate,
      () => setError('생성용 시작 템플릿을 읽지 못했습니다. 다시 열어 주세요.'),
    );
  }

  function reviewFacts() {
    if (!template || template.fields.some(({ key }) => !isFactValue(facts[key] ?? ''))) return;
    const confirmedFacts = Object.fromEntries(
      template.fields.flatMap(({ key }) => {
        const value = facts[key]?.trim();
        return value ? [[key, value]] : [];
      }),
    );
    setError(null);
    setConfirmed(false);
    setReview({ ...query, templateVersion: template.version, confirmedFacts });
  }

  function submit() {
    if (!review || !confirmed || busyOrLimited || pending.current) return;
    const request = attempt ?? { key: createIdempotencyKey(), input: review };
    setAttempt(request);
    onUnconfirmedChange?.(true);
    void run(
      async (signal) =>
        readAcceptedJob(
          await apiFetch<unknown>(LEGAL_GENERATION_PATH, {
            method: 'POST',
            headers: { [LEGAL_GENERATION_OPERATOR_HEADER]: operatorId },
            idempotencyKey: request.key,
            json: request.input,
            signal,
          }),
        ),
      (jobId) => {
        clearForm();
        setReceipt({ jobId, progress: null });
      },
      (cause) => {
        const code = cause instanceof ApiError ? cause.code : null;
        switch (code) {
          case 'LEGAL_DRAFT_GENERATION_501':
            clearForm();
            setError('AI 초안 생성이 꺼져 있습니다. 수동 편집을 계속할 수 있습니다.');
            break;
          case 'LEGAL_DRAFT_GENERATION_003':
            clearForm();
            setError('시작 템플릿이 바뀌었습니다. 다시 열어 새 템플릿을 확인해 주세요.');
            break;
          case 'LEGAL_DRAFT_GENERATION_002':
            clearForm();
            setLocked(true);
            setError('이미 다른 입력에 사용한 요청입니다. 현재 작업을 확인해 주세요.');
            break;
          case 'LEGAL_DRAFT_GENERATION_100':
            setAttempt(null);
            onUnconfirmedChange?.(false);
            setReview(null);
            setConfirmed(false);
            setError('시작 템플릿과 확인 항목의 입력을 확인해 주세요.');
            break;
          default:
            setError('접수 여부를 확인하지 못했습니다. 같은 입력과 요청 키로만 접수를 확인합니다.');
        }
      },
    );
  }

  function refresh() {
    if (!receipt) return;
    const { jobId } = receipt;
    void run(
      async (signal) =>
        readGenerationJob(
          await apiFetch<unknown>(LEGAL_GENERATION_PATH + '/' + jobId, {
            cache: 'no-store',
            signal,
          }),
          jobId,
        ),
      (progress) => setReceipt({ jobId, progress }),
      () => setError('진행 상태를 읽지 못했습니다. 같은 작업의 진행 상태를 다시 확인해 주세요.'),
    );
  }

  const status = receipt?.progress?.status;
  return (
    <section
      aria-labelledby={id}
      className="flex flex-col gap-3 rounded-md border border-border p-4"
    >
      <h2 ref={heading} id={id} tabIndex={-1} className="font-semibold">
        AI 문서 초안 생성
      </h2>
      <p className="text-sm text-muted-fg">
        {TYPE_LABELS[query.type]} · {LOCALE_LABELS[query.locale]} 검토용 후보를 만듭니다. 초안
        저장과 게시는 수동 편집에서 별도로 진행합니다. 운영자의 사실 확인과 법적 검토가 필요합니다.
      </p>
      {error && (
        <p role="alert" className="text-sm text-danger">
          {error}
        </p>
      )}
      {cooldown.remainingSec > 0 && (
        <p role="status" className="text-sm text-muted-fg">
          요청이 제한되었습니다. {formatWait(cooldown.remainingSec)} 후 다시 확인할 수 있습니다.
        </p>
      )}
      {busy && (
        <p role="status" className="text-sm text-muted-fg">
          요청을 처리하고 있습니다…
        </p>
      )}
      {!template && !receipt && !locked && (
        <div ref={opener}>
          <Button variant="secondary" disabled={busyOrLimited} onClick={open}>
            AI 초안 입력 열기
          </Button>
        </div>
      )}
      {template && !review && (
        <>
          <p id={id + '-facts'} className="text-sm text-muted-fg">
            공개할 목적으로 확인한 사실만 각 항목당 한 줄로 최대 {FACT_LIMIT}자 입력해 주세요. 회원
            개인정보, 비밀값, 파일 내용, 모델에 대한 지시는 입력하지 마세요. 확인하지 않은 항목은
            비워 두세요.
          </p>
          <div aria-describedby={id + '-facts'} className="grid gap-3">
            {template.fields.map(({ key, label, question }, index) => {
              const fieldId = id + '-fact-' + index;
              const value = facts[key] ?? '';
              const invalid = !isFactValue(value);
              return (
                <div className="flex flex-col gap-1" key={key}>
                  <label htmlFor={fieldId} className="text-sm font-medium">
                    {label}
                  </label>
                  {question && (
                    <p id={fieldId + '-hint'} className="text-sm text-muted-fg">
                      {question}
                    </p>
                  )}
                  <input
                    id={fieldId}
                    type="text"
                    autoComplete="off"
                    spellCheck={false}
                    maxLength={FACT_LIMIT}
                    aria-invalid={invalid || undefined}
                    aria-describedby={
                      [question && fieldId + '-hint', invalid && fieldId + '-error']
                        .filter(Boolean)
                        .join(' ') || undefined
                    }
                    className="rounded-md border border-border bg-bg px-3 py-2 text-sm"
                    value={value}
                    onChange={(event) => {
                      const next = event.currentTarget.value;
                      setFacts((current) => ({ ...current, [key]: next }));
                    }}
                  />
                  {invalid && (
                    <p id={fieldId + '-error'} role="alert" className="text-sm text-danger">
                      허용된 한 줄 운영 정보만 입력해 주세요. HTML, 빈칸 표시, 제어 문자는 사용할 수
                      없습니다.
                    </p>
                  )}
                </div>
              );
            })}
          </div>
          <div className="flex flex-wrap gap-2">
            <Button
              disabled={template.fields.some(({ key }) => !isFactValue(facts[key] ?? ''))}
              onClick={reviewFacts}
            >
              전송 범위 검토
            </Button>
            <Button variant="secondary" onClick={clearForm}>
              입력 닫기
            </Button>
          </div>
        </>
      )}
      {template && review && (
        <>
          <h3 className="text-sm font-semibold">전송할 운영 사실</h3>
          <dl className="grid gap-2 text-sm">
            {template.fields.map(({ key, label }) => (
              <div key={key}>
                <dt className="font-medium">{label}</dt>
                <dd className="break-words">
                  {review.confirmedFacts[key] ?? '미확인 · 전송하지 않음'}
                </dd>
              </div>
            ))}
          </dl>
          <p className="text-sm text-muted-fg">
            원문 값은 내부 작업 영수증에 저장됩니다. 외부 모델에 보내는 항목은 문서 유형, 언어,
            템플릿 버전({review.templateVersion}), 허용된 절과 확인된 절의 식별자입니다. 작업 시간은
            최대 15분이고 모델의 절 순서 응답은 최대 512토큰입니다. 월 사용량 예산이 적용됩니다.
          </p>
          {attempt && (
            <p className="text-sm text-muted-fg">
              접수를 확인하기 전에 화면을 떠나면 같은 요청의 확인 정보를 잃을 수 있습니다.
            </p>
          )}
          {!attempt && (
            <Checkbox
              label="공개 예정 사실과 외부 전송 항목을 확인했습니다."
              checked={confirmed}
              onChange={(event) => setConfirmed(event.currentTarget.checked)}
            />
          )}
          <div className="flex flex-wrap gap-2">
            <Button disabled={!confirmed || busyOrLimited} onClick={submit}>
              {attempt ? '같은 요청의 접수 확인' : 'AI 초안 생성 요청'}
            </Button>
            {!attempt && (
              <Button
                variant="secondary"
                onClick={() => {
                  setReview(null);
                  setConfirmed(false);
                }}
              >
                입력으로 돌아가기
              </Button>
            )}
          </div>
        </>
      )}
      {receipt && (
        <>
          <p role="status" className="text-sm">
            작업 {receipt.jobId} · {status ? GENERATION_STATUS[status] : '접수 완료'}
          </p>
          {status === 'SUCCEEDED' && (
            <p className="text-sm text-muted-fg">
              {receipt.progress?.candidateReady
                ? '검토용 후보가 준비되었습니다. 수동 문서에는 아직 반영되지 않았습니다.'
                : '이 작업의 후보를 표시할 수 없습니다. 시작 템플릿 버전을 확인해 주세요.'}
            </p>
          )}
          {status === 'FAILED' && (
            <p className="text-sm text-muted-fg">
              생성이 끝나지 않았습니다. 월 예산이나 공급자 오류 등으로 후보가 없을 수 있습니다. 수동
              편집을 계속할 수 있습니다.
            </p>
          )}
          <div>
            <Button variant="secondary" disabled={busyOrLimited} onClick={refresh}>
              진행 상태 확인
            </Button>
          </div>
          <p className="text-sm text-muted-fg">
            이 문서 화면을 벗어나면 작업 번호 확인이 끝납니다.
          </p>
        </>
      )}
    </section>
  );
}
