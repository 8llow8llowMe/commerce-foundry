'use client';

import { ApiError, apiFetch } from '@cf/api-client';
import { Button, TextField } from '@cf/ui';
import Link from 'next/link';
import { useEffect, useId, useRef, useState, type ChangeEvent, type FormEvent } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import type { Period } from '@/lib/analytics/period';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import { formatDateTime } from '@/lib/display/text';
import {
  FEEDBACK_DISABLED,
  feedbackListPath,
  feedbackReasonLabel,
  feedbackSummaryPath,
  parseFeedbackPage,
  parseFeedbackSummary,
  QUALITY_PERIOD_ERROR,
  qualityPeriodValid,
  type FeedbackItem,
  type FeedbackPage,
  type FeedbackSummary,
} from '@/lib/support/ai-feedback';
import { CONVERSATIONS_HREF, conversationHref } from '@/lib/support/conversations';
import { SUPPORT_METRICS_HREF } from '@/lib/support/daily-metrics';

type Failure =
  | { kind: 'denied'; denied: AccessDenied }
  | { kind: 'disabled' }
  | { kind: 'failed'; message: string };

type Section<T> = { kind: 'ready'; value: T } | Failure;

type Loaded = {
  period: Period;
  summary: Section<FeedbackSummary>;
  list: Section<FeedbackPage>;
};

const number = new Intl.NumberFormat('ko-KR');

/** 조회 실패를 화면 상태로. 404 는 오류가 아니라 기능 꺼짐이다 */
export function qualityFailure(cause: unknown): Failure {
  const denied = accessDeniedOf(cause);
  if (denied) return { kind: 'denied', denied };
  if (cause instanceof ApiError && cause.kind === 'notFound') return { kind: 'disabled' };
  if (cause instanceof ApiError && cause.code === 'SUPPORT_127') {
    return { kind: 'failed', message: QUALITY_PERIOD_ERROR };
  }
  if (cause instanceof ApiError && cause.code === 'SUPPORT_129') {
    return {
      kind: 'failed',
      message: '목록이 바뀌어 이어서 불러올 수 없습니다. 기간을 다시 조회해 주세요.',
    };
  }
  return { kind: 'failed', message: LOAD_FAILED };
}

async function read<T>(
  path: string,
  parse: (body: unknown) => T | null,
  signal: AbortSignal,
): Promise<Section<T>> {
  try {
    const value = parse(await apiFetch<unknown>(path, { cache: 'no-store', signal }));
    return value ? { kind: 'ready', value } : { kind: 'failed', message: LOAD_FAILED };
  } catch (cause: unknown) {
    if (signal.aborted) throw cause;
    return qualityFailure(cause);
  }
}

export function SupportQualityScreen({ initialPeriod }: { initialPeriod: Period }) {
  const id = useId();
  const [period, setPeriod] = useState(initialPeriod);
  const [draft, setDraft] = useState(initialPeriod);
  const [invalid, setInvalid] = useState(false);
  const [loaded, setLoaded] = useState<Loaded | null>(null);
  const [more, setMore] = useState<{ pending: boolean; error: string | null }>({
    pending: false,
    error: null,
  });
  const moreRequest = useRef<AbortController>(null);
  const current = loaded?.period === period ? loaded : null;
  const sections = current ? [current.summary, current.list] : [];
  const denied = sections.find((section) => section.kind === 'denied');
  const disabled = sections.some((section) => section.kind === 'disabled');

  useEffect(() => {
    const controller = new AbortController();
    moreRequest.current?.abort();
    void Promise.all([
      read(
        feedbackSummaryPath(period),
        (body) => parseFeedbackSummary(body, period),
        controller.signal,
      ),
      read(feedbackListPath(period, null), parseFeedbackPage, controller.signal),
    ]).then(
      ([summary, list]) => {
        if (controller.signal.aborted) return;
        setMore({ pending: false, error: null });
        setLoaded({ period, summary, list });
      },
      () => undefined,
    );
    return () => controller.abort();
  }, [period]);

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const valid = qualityPeriodValid(draft);
    setInvalid(!valid);
    if (valid) setPeriod({ ...draft });
  }

  async function loadMore() {
    if (!current || current.list.kind !== 'ready' || more.pending) return;
    const cursor = current.list.value.nextCursor;
    if (cursor === null) return;
    const controller = new AbortController();
    moreRequest.current = controller;
    setMore({ pending: true, error: null });
    const result = await read(
      feedbackListPath(current.period, cursor),
      parseFeedbackPage,
      controller.signal,
    ).catch(() => null);
    if (!result || controller.signal.aborted) return;
    if (result.kind !== 'ready') {
      if (result.kind === 'denied' || result.kind === 'disabled') {
        setLoaded({ ...current, list: result });
        setMore({ pending: false, error: null });
      } else {
        setMore({ pending: false, error: result.message });
      }
      return;
    }
    const seen = new Set(current.list.value.items.map((item) => item.feedbackId));
    setLoaded({
      ...current,
      list: {
        kind: 'ready',
        value: {
          items: [
            ...current.list.value.items,
            ...result.value.items.filter((item) => !seen.has(item.feedbackId)),
          ],
          nextCursor: result.value.nextCursor,
        },
      },
    });
    setMore({ pending: false, error: null });
  }

  const field = (name: keyof Period) => ({
    type: 'date',
    min: '0001-01-02',
    max: '9999-12-31',
    value: draft[name],
    'aria-invalid': invalid || undefined,
    'aria-describedby': invalid ? `${id}-rules ${id}-error` : `${id}-rules`,
    onChange: (event: ChangeEvent<HTMLInputElement>) => {
      setDraft({ ...draft, [name]: event.currentTarget.value });
      setInvalid(false);
    },
  });

  return (
    <div className="flex max-w-5xl flex-col gap-6">
      <header className="flex flex-wrap items-center justify-between gap-3">
        <h1 className="text-xl font-semibold">AI 답변 품질</h1>
        <div className="flex flex-wrap items-center gap-3">
          <Link href={SUPPORT_METRICS_HREF} className="text-sm underline underline-offset-4">
            일별 지표
          </Link>
          <Link href={CONVERSATIONS_HREF} className="text-sm underline underline-offset-4">
            상담 인박스로 돌아가기
          </Link>
        </div>
      </header>

      {denied?.kind === 'denied' ? (
        <AccessNotice denied={denied.denied} />
      ) : disabled ? (
        <p role="status" className="text-sm text-muted-fg">
          {FEEDBACK_DISABLED} 기능이 켜지면 운영자 피드백과 사유별 집계를 볼 수 있습니다.
        </p>
      ) : (
        <div className="flex flex-col gap-3">
          <p id={`${id}-rules`} className="text-sm text-muted-fg">
            운영자가 피드백을 남긴 시각의 서울 날짜로 조회합니다. 시작일은 포함하고 종료일은
            제외합니다(최대 92일).
          </p>
          <form noValidate onSubmit={submit} className="flex flex-wrap items-end gap-3">
            <TextField label="시작일 (포함)" {...field('from')} />
            <TextField label="종료일 (제외)" {...field('to')} />
            <Button type="submit">조회</Button>
          </form>
          {invalid && (
            <p id={`${id}-error`} role="alert" className="text-sm text-danger">
              {QUALITY_PERIOD_ERROR}
            </p>
          )}
          <p className="text-sm text-muted-fg">
            조회 기간 (서울) {period.from} ~ {period.to} 직전
          </p>
          {!current ? (
            <p role="status" className="text-sm text-muted-fg">
              불러오는 중…
            </p>
          ) : (
            <>
              <SummarySection section={current.summary} onRetry={() => setPeriod({ ...period })} />
              <ImprovementSection
                section={current.list}
                more={more}
                onMore={() => void loadMore()}
                onRetry={() => setPeriod({ ...period })}
              />
            </>
          )}
        </div>
      )}
    </div>
  );
}

function SectionFailure({ message, onRetry }: { message: string; onRetry: () => void }) {
  return (
    <div className="flex flex-wrap items-center gap-3">
      <p role="alert" className="text-sm text-danger">
        {message}
      </p>
      <Button variant="secondary" onClick={onRetry}>
        다시 불러오기
      </Button>
    </div>
  );
}

function SummarySection({
  section,
  onRetry,
}: {
  section: Section<FeedbackSummary>;
  onRetry: () => void;
}) {
  return (
    <section aria-labelledby="quality-summary" className="flex flex-col gap-3 pt-3">
      <h2 id="quality-summary" className="text-lg font-semibold">
        사유별 집계
      </h2>
      <p className="text-sm text-muted-fg">
        대표값은 피드백이 남은 서로 다른 AI 답변 수입니다. 운영자 표시 수는 같은 답변을 여러
        운영자가 표시하면 함께 셉니다. 잘못된 안내는 근거 없음과 따로 셉니다.
      </p>
      {section.kind === 'failed' && <SectionFailure message={section.message} onRetry={onRetry} />}
      {section.kind === 'ready' && (
        <div className="overflow-x-auto rounded-md border border-border">
          <table className="w-full text-left text-sm">
            <caption className="sr-only">AI 답변 피드백 사유별 집계</caption>
            <thead className="border-b border-border bg-muted text-muted-fg">
              <tr>
                <th scope="col" className="px-3 py-2 font-medium">
                  사유
                </th>
                <th scope="col" className="px-3 py-2 font-medium">
                  피드백 받은 답변 수
                </th>
                <th scope="col" className="px-3 py-2 font-medium">
                  운영자 표시 수
                </th>
              </tr>
            </thead>
            <tbody className="divide-y divide-border">
              {section.value.reasons.map((row) => (
                <tr key={row.reason}>
                  <th scope="row" className="px-3 py-2 font-medium">
                    {feedbackReasonLabel(row.reason)}
                  </th>
                  <td className="px-3 py-2 font-semibold tabular-nums">
                    {number.format(row.flaggedMessageCount)}
                  </td>
                  <td className="px-3 py-2 text-muted-fg tabular-nums">
                    {number.format(row.feedbackCount)}
                  </td>
                </tr>
              ))}
            </tbody>
            <tfoot className="border-t border-border">
              <tr>
                <th scope="row" className="px-3 py-2 font-medium">
                  전체
                  <span className="block text-xs font-normal text-muted-fg">
                    한 답변이 여러 사유를 받으면 한 번만 셉니다
                  </span>
                </th>
                <td className="px-3 py-2 font-semibold tabular-nums">
                  {number.format(section.value.flaggedMessageCount)}
                </td>
                <td className="px-3 py-2 text-muted-fg tabular-nums">
                  {number.format(section.value.feedbackCount)}
                </td>
              </tr>
            </tfoot>
          </table>
        </div>
      )}
    </section>
  );
}

function ImprovementSection({
  section,
  more,
  onMore,
  onRetry,
}: {
  section: Section<FeedbackPage>;
  more: { pending: boolean; error: string | null };
  onMore: () => void;
  onRetry: () => void;
}) {
  return (
    <section aria-labelledby="quality-items" className="flex flex-col gap-3 pt-3">
      <h2 id="quality-items" className="text-lg font-semibold">
        개선 목록
      </h2>
      <p className="text-sm text-muted-fg">
        최근에 남긴 피드백부터 보입니다. 메모와 답변 본문은 저장할 때 형식 있는 개인정보만 가린
        값입니다.
      </p>
      {section.kind === 'failed' && <SectionFailure message={section.message} onRetry={onRetry} />}
      {section.kind === 'ready' && section.value.items.length === 0 && (
        <p className="text-sm text-muted-fg">선택한 기간에 남긴 피드백이 없습니다.</p>
      )}
      {section.kind === 'ready' && section.value.items.length > 0 && (
        <ol className="flex flex-col gap-3">
          {section.value.items.map((item) => (
            <ImprovementItem key={item.feedbackId} item={item} />
          ))}
        </ol>
      )}
      {section.kind === 'ready' && section.value.nextCursor !== null && (
        <div className="flex flex-wrap items-center gap-3">
          <Button variant="secondary" disabled={more.pending} onClick={onMore}>
            {more.pending ? '불러오는 중…' : '더 보기'}
          </Button>
          {more.error && (
            <p role="alert" className="text-sm text-danger">
              {more.error}
            </p>
          )}
        </div>
      )}
    </section>
  );
}

function ImprovementItem({ item }: { item: FeedbackItem }) {
  return (
    <li className="rounded-md border border-border p-4 text-sm">
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <p className="font-medium">{feedbackReasonLabel(item.reason)}</p>
        <time dateTime={item.createdAt} className="text-muted-fg">
          {formatDateTime(item.createdAt)}
        </time>
      </div>
      <dl className="mt-2 flex flex-col gap-2">
        <div>
          <dt className="text-xs text-muted-fg">메모</dt>
          <dd className="wrap-anywhere whitespace-pre-wrap">{item.memo ?? '메모 없음'}</dd>
        </div>
        <div>
          <dt className="text-xs text-muted-fg">AI 답변 본문</dt>
          <dd className="wrap-anywhere whitespace-pre-wrap">
            {item.messageContent ?? (
              <span className="text-muted-fg">답변 본문을 더 읽을 수 없습니다.</span>
            )}
          </dd>
        </div>
      </dl>
      <Link
        href={conversationHref(item.conversationId)}
        className="mt-2 inline-block underline underline-offset-4"
      >
        상담 #{item.conversationId} 열기
      </Link>
    </li>
  );
}
