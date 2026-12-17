'use client';

import { ApiError, apiFetch } from '@cf/api-client';
import { Button, cx } from '@cf/ui';
import { useCallback, useEffect, useId, useRef, useState, type FormEvent } from 'react';
import {
  accessDeniedOf,
  FORBIDDEN_INLINE,
  SESSION_EXPIRED_ON_SAVE,
  type AccessDenied,
} from '@/lib/api-errors';
import { formatDateTime } from '@/lib/display/text';
import {
  aiAnswersPath,
  FEEDBACK_CONFLICT,
  FEEDBACK_DISABLED,
  FEEDBACK_MEMO_GUIDE,
  FEEDBACK_MEMO_MAX,
  FEEDBACK_REASONS,
  feedbackBody,
  feedbackFailure,
  feedbackPath,
  feedbackReasonLabel,
  memoError,
  mergeAiAnswers,
  parseAiAnswerPage,
  parseFeedbackResult,
  type AiAnswer,
  type FeedbackReason,
  type MyFeedback,
} from '@/lib/support/ai-feedback';
import {
  CONVERSATION_OPERATOR_HEADER,
  CONVERSATION_SESSION_CHANGED,
} from '@/lib/support/conversations';

/** 대화가 없거나 이 운영자가 읽을 수 없는 대화 — 기능 꺼짐(그 밖의 404)과 가른다 */
const CONVERSATION_MISSING = 'SUPPORT_010';

/** 한 번 읽을 때 이어 읽는 최대 페이지 수. 넘으면 "AI 답변 더 불러오기" 로 운영자가 잇는다 */
const MAX_PAGES_PER_READ = 10;

export type AiAnswersStatus = 'loading' | 'ready' | 'disabled' | 'failed';

/**
 * 대화의 AI 답변(#472). 404 는 기능 꺼짐이라 오류 대신 영역을 숨긴다(`disabled`).
 * 단 `SUPPORT_010`(대화 없음 · 소유 불일치)은 상세의 상담 없음 처리로 넘긴다.
 * `trigger` 가 바뀌면(새 메시지 · 수동 확인) 마지막 커서부터 이어 읽는다. `reload` 는 처음부터 다시 읽어 내 피드백을 맞춘다.
 */
export function useAiAnswers({
  conversationId,
  operatorId,
  trigger,
  enabled,
  onReadDenied,
  onReadMissing,
}: {
  conversationId: string;
  operatorId: string | null;
  trigger: string;
  /** 끼울 메시지가 있을 때만 읽는다 */
  enabled: boolean;
  onReadDenied: (denied: AccessDenied, sessionChanged?: boolean) => void;
  onReadMissing: () => void;
}) {
  const [answers, setAnswers] = useState<AiAnswer[]>([]);
  const [status, setStatus] = useState<AiAnswersStatus>('loading');
  const [hasMore, setHasMore] = useState(false);
  const [reloads, setReloads] = useState(0);
  const [turnedOff, setTurnedOff] = useState(false);
  const cursor = useRef(0);
  const disabled = useRef(false);

  useEffect(() => {
    if (disabled.current || !enabled) return;
    const controller = new AbortController();
    void (async () => {
      try {
        for (let pages = 0; pages < MAX_PAGES_PER_READ; pages += 1) {
          const body = await apiFetch<unknown>(aiAnswersPath(conversationId, cursor.current), {
            signal: controller.signal,
            cache: 'no-store',
            headers: operatorId ? { [CONVERSATION_OPERATOR_HEADER]: operatorId } : undefined,
          });
          if (controller.signal.aborted) return;
          const page = parseAiAnswerPage(body);
          if (!page) {
            setStatus('failed');
            return;
          }
          setAnswers((previous) => mergeAiAnswers(previous, page.answers));
          // 서버 커서로만 전진한다. 되돌아가는 값은 무시한다.
          const advanced = page.nextCursor > cursor.current;
          cursor.current = Math.max(cursor.current, page.nextCursor);
          setHasMore(page.hasNext);
          setStatus('ready');
          if (!page.hasNext || !advanced) return;
        }
      } catch (cause: unknown) {
        if (controller.signal.aborted) return;
        const denied = accessDeniedOf(cause);
        if (denied) {
          onReadDenied(
            denied,
            cause instanceof ApiError && cause.code === CONVERSATION_SESSION_CHANGED,
          );
          return;
        }
        if (cause instanceof ApiError && cause.code === CONVERSATION_MISSING) {
          onReadMissing();
          return;
        }
        if (cause instanceof ApiError && cause.kind === 'notFound') {
          disabled.current = true;
          setAnswers([]);
          setStatus('disabled');
          return;
        }
        setStatus('failed');
      }
    })();
    return () => controller.abort();
  }, [conversationId, operatorId, trigger, enabled, reloads, onReadDenied, onReadMissing]);

  const reload = useCallback(() => {
    if (disabled.current) return;
    cursor.current = 0;
    setReloads((value) => value + 1);
  }, []);
  const readMore = useCallback(() => setReloads((value) => value + 1), []);
  /** 등록이 기능 꺼짐(404)을 알려 줬다 — 영역을 숨기고 짧은 안내만 남긴다 */
  const disable = useCallback(() => {
    disabled.current = true;
    setAnswers([]);
    setStatus('disabled');
    setTurnedOff(true);
  }, []);
  const saveFeedback = useCallback((messageId: string, myFeedback: MyFeedback) => {
    setAnswers((previous) =>
      previous.map((answer) =>
        answer.messageId === messageId ? { ...answer, myFeedback } : answer,
      ),
    );
  }, []);

  return { answers, status, hasMore, turnedOff, reload, readMore, disable, saveFeedback };
}

type Notice = { tone: 'status' | 'alert'; text: string };

export function AiAnswerItem({
  conversationId,
  operatorId,
  answer,
  canFeedback,
  forbidden,
  onForbidden,
  onDisabled,
  onSaved,
  onReload,
  onReadDenied,
}: {
  conversationId: string;
  operatorId: string | null;
  answer: AiAnswer;
  canFeedback: boolean;
  forbidden: boolean;
  onForbidden: () => void;
  onDisabled: () => void;
  onSaved: (messageId: string, feedback: MyFeedback) => void;
  onReload: () => void;
  onReadDenied: (denied: AccessDenied, sessionChanged?: boolean) => void;
}) {
  const id = useId();
  const [open, setOpen] = useState(false);
  const [reason, setReason] = useState<FeedbackReason | null>(null);
  const [memo, setMemo] = useState('');
  const [errors, setErrors] = useState<{ reason?: string; memo?: string }>({});
  const [notice, setNotice] = useState<Notice | null>(null);
  const [pending, setPending] = useState(false);
  const [writeOff, setWriteOff] = useState(false);
  const sending = useRef(false);
  const { myFeedback } = answer;
  const canWrite = canFeedback && Boolean(operatorId) && !forbidden && !writeOff && !myFeedback;
  const memoInvalid = memoError(memo);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (sending.current || !operatorId) return;
    const nextErrors = {
      reason: reason ? undefined : '사유를 선택해 주세요.',
      memo: memoInvalid ?? undefined,
    };
    setErrors(nextErrors);
    if (!reason || memoInvalid) return;
    sending.current = true;
    setPending(true);
    setNotice(null);
    try {
      const body = await apiFetch<unknown>(feedbackPath(conversationId, answer.messageId), {
        method: 'POST',
        json: feedbackBody(reason, memo),
        headers: { [CONVERSATION_OPERATOR_HEADER]: operatorId },
      });
      const result = parseFeedbackResult(body, conversationId, answer.messageId);
      if (!result) {
        setNotice({ tone: 'alert', text: UNKNOWN_RESULT });
        onReload();
        return;
      }
      const { created, ...feedback } = result;
      onSaved(answer.messageId, feedback);
      setOpen(false);
      setNotice({
        tone: 'status',
        text: created ? '피드백을 등록했습니다.' : '같은 내용의 피드백이 이미 등록되어 있습니다.',
      });
    } catch (cause: unknown) {
      const failure = feedbackFailure(cause);
      switch (failure.kind) {
        case 'disabled':
          setWriteOff(true);
          setNotice({ tone: 'status', text: FEEDBACK_DISABLED });
          onDisabled();
          break;
        case 'forbidden':
          setNotice({ tone: 'alert', text: FORBIDDEN_INLINE });
          onForbidden();
          break;
        case 'unauthorized':
          if (failure.sessionChanged) onReadDenied('unauthorized', true);
          else setNotice({ tone: 'alert', text: SESSION_EXPIRED_ON_SAVE });
          break;
        case 'conflict':
          setOpen(false);
          setNotice({ tone: 'alert', text: FEEDBACK_CONFLICT });
          onReload();
          break;
        case 'field':
          setErrors({ [failure.field]: failure.message });
          break;
        case 'rejected':
          setNotice({ tone: 'alert', text: failure.message });
          break;
        default:
          // 결과를 모른다. 자동으로 다시 보내지 않고 내 피드백을 다시 읽어 확인하게 한다.
          setNotice({ tone: 'alert', text: UNKNOWN_RESULT });
          onReload();
      }
    } finally {
      sending.current = false;
      setPending(false);
    }
  }

  return (
    <li
      className="w-fit max-w-[90%] rounded-md border border-dashed border-border px-4 py-3 text-sm"
      aria-label="AI 답변"
    >
      <p className="font-medium">
        AI 답변{' '}
        <time dateTime={answer.createdAt} className="text-xs font-normal text-muted-fg">
          {formatDateTime(answer.createdAt)}
        </time>
      </p>
      <p className="mt-1 wrap-anywhere whitespace-pre-wrap">{answer.content}</p>

      {myFeedback && (
        <div className="mt-3 rounded-md bg-muted px-3 py-2 text-xs">
          <p className="font-medium">
            내 피드백 · {feedbackReasonLabel(myFeedback.reason)}{' '}
            <time dateTime={myFeedback.createdAt} className="font-normal text-muted-fg">
              {formatDateTime(myFeedback.createdAt)}
            </time>
          </p>
          <p className="mt-1 wrap-anywhere whitespace-pre-wrap text-muted-fg">
            {myFeedback.memo ?? '메모 없음'}
          </p>
        </div>
      )}

      {notice && (
        <p
          role={notice.tone}
          className={cx('mt-2 text-xs', notice.tone === 'alert' ? 'text-danger' : 'text-muted-fg')}
        >
          {notice.text}
        </p>
      )}

      {canWrite && !open && (
        <Button
          className="mt-2"
          variant="secondary"
          aria-label={`AI 답변(${formatDateTime(answer.createdAt)}) 피드백`}
          onClick={() => setOpen(true)}
        >
          피드백
        </Button>
      )}

      {canWrite && open && (
        <form
          noValidate
          onSubmit={(event) => void submit(event)}
          className="mt-3 flex flex-col gap-3"
        >
          <fieldset
            aria-describedby={errors.reason ? `${id}-reason-error` : undefined}
            className="flex flex-col gap-1"
          >
            <legend className="text-xs font-medium">사유</legend>
            <div className="flex flex-wrap gap-3">
              {FEEDBACK_REASONS.map(([code, label]) => (
                <label key={code} className="flex items-center gap-1">
                  <input
                    type="radio"
                    name={`${id}-reason`}
                    value={code}
                    checked={reason === code}
                    disabled={pending}
                    onChange={() => {
                      setReason(code);
                      setErrors((previous) => ({ ...previous, reason: undefined }));
                    }}
                  />
                  {label}
                </label>
              ))}
            </div>
            {errors.reason && (
              <p id={`${id}-reason-error`} className="text-xs text-danger">
                {errors.reason}
              </p>
            )}
          </fieldset>
          <div className="flex flex-col gap-1">
            <div className="flex items-baseline justify-between gap-4">
              <label htmlFor={`${id}-memo`} className="text-xs font-medium">
                메모 (선택)
              </label>
              <span
                id={`${id}-count`}
                className={cx(
                  'text-xs',
                  memo.length > FEEDBACK_MEMO_MAX ? 'text-danger' : 'text-muted-fg',
                )}
              >
                {memo.length} / {FEEDBACK_MEMO_MAX}자
              </span>
            </div>
            <p id={`${id}-guide`} className="text-xs text-muted-fg">
              {FEEDBACK_MEMO_GUIDE}
            </p>
            <textarea
              id={`${id}-memo`}
              rows={3}
              value={memo}
              disabled={pending}
              aria-invalid={Boolean(errors.memo) || undefined}
              aria-describedby={[`${id}-guide`, `${id}-count`, errors.memo && `${id}-memo-error`]
                .filter(Boolean)
                .join(' ')}
              onChange={(event) => {
                setMemo(event.currentTarget.value);
                setErrors((previous) => ({ ...previous, memo: undefined }));
              }}
              className={cx(
                'rounded-md border bg-bg px-3 py-2 text-fg outline-none focus:ring-2 focus:ring-primary',
                errors.memo ? 'border-danger' : 'border-border',
              )}
            />
            {errors.memo && (
              <p id={`${id}-memo-error`} className="text-xs text-danger">
                {errors.memo}
              </p>
            )}
          </div>
          <div className="flex gap-2">
            <Button type="submit" disabled={pending}>
              {pending ? '등록 중…' : '등록'}
            </Button>
            <Button
              type="button"
              variant="secondary"
              disabled={pending}
              onClick={() => {
                setOpen(false);
                setErrors({});
              }}
            >
              취소
            </Button>
          </div>
        </form>
      )}
    </li>
  );
}

const UNKNOWN_RESULT =
  '등록 결과를 확인하지 못했습니다. AI 답변을 다시 불러왔으니 내 피드백이 보이는지 확인해 주세요.';
