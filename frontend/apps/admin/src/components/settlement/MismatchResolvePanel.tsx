'use client';

import { apiFetch } from '@cf/api-client';
import { Button, FieldError } from '@cf/ui';
import { useEffect, useId, useRef, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { formatAdminMoney } from '@/lib/admin-money';
import { isSettlementMismatch, type SettlementMismatch } from '@/lib/settlement/model';
import {
  RESOLVE_REASON_MAX,
  RESOLVE_UNKNOWN,
  mismatchResolvePath,
  normalizeResolveReason,
  resolveFailure,
  resolveReasonError,
} from '@/lib/settlement/resolve';

const guarded = 'aria-disabled:cursor-not-allowed aria-disabled:opacity-50';

/** 404 · 409 · 결과 모름 — 입력 대신 이 안내와 목록 다시 불러오기를 둔다 */
type Outcome = { message: string };

/**
 * 대사 불일치 직접 해소 패널(#221) — 불일치 표에서 고른 행 바로 아래에 전체 폭으로 연다(한 번에 하나).
 * 사유(필수 · 한 줄 · 500자)를 받아 앞뒤 공백을 뺀 값을 보낸다. 멱등 키가 없어 보내는 중에는 ref 로 연타를 막고 버튼은 `aria-disabled` 로 둔다(포커스 유지).
 * 보내는 중인지는 `onSendingChange` 로 목록에 알린다 — 목록이 그동안 다른 행으로 패널을 바꾸지 못하게 막는다(결과가 다른 패널을 닫거나 실패가 사라지지 않게).
 * 사유 규칙 400 은 사유 칸 아래, 그 밖의 400 · 429 는 패널 오류, 404 · 409 · 결과 모름은 패널 안내 + 목록 다시 불러오기, 403 은 공통 403 안내, 쓰기 401 은 입력을 지킨 채 패널 오류다.
 */
export function MismatchResolvePanel({
  id: panelId,
  row,
  colSpan,
  onSendingChange,
  onCancel,
  onResolved,
  onReload,
}: {
  /** 패널 요소 id — 행 버튼의 `aria-controls` 가 가리킨다 */
  id: string;
  row: SettlementMismatch;
  colSpan: number;
  onSendingChange: (sending: boolean) => void;
  onCancel: () => void;
  onResolved: (resolved: SettlementMismatch) => void;
  onReload: () => void;
}) {
  const id = useId();
  const [reason, setReason] = useState('');
  const [reasonError, setReasonError] = useState<string | null>(null);
  /** 패널 전체 오류(쓰기 401 · 요청 제한) — 사유가 틀린 것이 아니라 칸에 붙이지 않는다 */
  const [formError, setFormError] = useState<string | null>(null);
  const [outcome, setOutcome] = useState<Outcome | null>(null);
  const [denied, setDenied] = useState(false);
  const [sending, setSending] = useState(false);
  /** 겹친 요청 막기 — 상태 반영 전 연타도 막으려고 ref 로 둔다 */
  const inFlight = useRef(false);
  /** 다음 커밋 뒤 포커스를 둘 `data-focus` 키. 처음 열면 사유 칸이다 */
  const pendingFocus = useRef<string | null>('resolve-reason');
  const rootRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const key = pendingFocus.current;
    if (!key || sending) return;
    pendingFocus.current = null;
    rootRef.current?.querySelector<HTMLElement>(`[data-focus="${key}"]`)?.focus();
  });

  const titleId = `${id}-title`;
  const reasonId = `${id}-reason`;
  const hintId = `${id}-hint`;
  const countId = `${id}-count`;
  const errorId = `${id}-error`;

  const send = () => {
    if (inFlight.current) return;
    const invalid = resolveReasonError(reason);
    if (invalid) {
      setReasonError(invalid);
      pendingFocus.current = 'resolve-reason';
      return;
    }
    inFlight.current = true;
    setSending(true);
    onSendingChange(true);
    setReasonError(null);
    setFormError(null);
    apiFetch<unknown>(mismatchResolvePath(row.mismatchId), {
      method: 'POST',
      json: { reason: normalizeResolveReason(reason) },
    })
      .then(
        (resolved) => {
          // 응답 모양이 어긋나면 반영됐는지 알 수 없다 — 결과 모름으로 목록 확인을 안내한다
          if (!isSettlementMismatch(resolved)) {
            setOutcome({ message: RESOLVE_UNKNOWN });
            pendingFocus.current = 'resolve-outcome';
            return;
          }
          onResolved(resolved);
        },
        (cause: unknown) => {
          const failure = resolveFailure(cause);
          if (failure.kind === 'reason') {
            setReasonError(failure.message);
            pendingFocus.current = 'resolve-reason';
          } else if (failure.kind === 'form') {
            setFormError(failure.message);
            pendingFocus.current = 'resolve-form-error';
          } else if (failure.kind === 'access') {
            setDenied(true);
            pendingFocus.current = 'resolve-close';
          } else {
            setOutcome({ message: failure.message });
            pendingFocus.current = 'resolve-outcome';
          }
        },
      )
      .finally(() => {
        inFlight.current = false;
        setSending(false);
        onSendingChange(false);
      });
  };

  const cancel = () => {
    if (!inFlight.current) onCancel();
  };

  return (
    <tr>
      <td colSpan={colSpan} className="px-3 pb-3">
        <div
          ref={rootRef}
          id={panelId}
          role="group"
          aria-labelledby={titleId}
          className="flex max-w-3xl flex-col gap-3 rounded-md bg-muted p-4 whitespace-normal"
        >
          <p id={titleId} className="text-sm font-medium">
            불일치 직접 해소
          </p>
          <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-1 text-sm">
            <dt className="text-muted-fg">매출일</dt>
            <dd>{row.soldDate}</dd>
            <dt className="text-muted-fg">종류</dt>
            <dd>{row.type.name}</dd>
            <dt className="text-muted-fg">우리 기록 금액</dt>
            <dd>{formatAdminMoney(row.expected)}</dd>
            <dt className="text-muted-fg">PG 금액</dt>
            <dd>{formatAdminMoney(row.actual)}</dd>
          </dl>

          {denied ? (
            <>
              <AccessNotice denied="forbidden" />
              <div>
                <Button variant="secondary" data-focus="resolve-close" onClick={cancel}>
                  닫기
                </Button>
              </div>
            </>
          ) : outcome ? (
            <>
              <p
                role="alert"
                tabIndex={-1}
                data-focus="resolve-outcome"
                className="text-sm text-danger"
              >
                {outcome.message}
              </p>
              <div className="flex flex-wrap items-center gap-3">
                <Button onClick={onReload}>목록 다시 불러오기</Button>
                <Button variant="secondary" onClick={cancel}>
                  닫기
                </Button>
              </div>
            </>
          ) : (
            <>
              <div className="flex flex-col gap-1">
                <label htmlFor={reasonId} className="text-sm font-medium">
                  해소 사유
                </label>
                {/* maxLength 를 두지 않는다 — 붙여넣은 긴 사유가 말없이 잘리지 않게 글자 수 표시와 500자 초과 안내에 맡긴다 */}
                <input
                  id={reasonId}
                  type="text"
                  data-focus="resolve-reason"
                  value={reason}
                  readOnly={sending}
                  required
                  aria-required="true"
                  aria-invalid={reasonError ? true : undefined}
                  aria-describedby={
                    reasonError ? `${hintId} ${countId} ${errorId}` : `${hintId} ${countId}`
                  }
                  onChange={(event) => {
                    setReason(event.currentTarget.value);
                    setReasonError(null);
                  }}
                  onKeyDown={(event) => {
                    // 한글 조합 중 Enter 는 글자 확정이다 — 보내지 않는다
                    if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                      event.preventDefault();
                      send();
                    }
                  }}
                  className="h-10 min-w-0 rounded-md border border-border bg-bg px-3 text-fg"
                />
                <p id={countId} className="text-xs text-muted-fg">
                  {normalizeResolveReason(reason).length} / {RESOLVE_REASON_MAX}자
                </p>
                <FieldError id={errorId} messages={reasonError ? [reasonError] : []} />
                <div id={hintId} className="flex flex-col gap-1 text-xs text-muted-fg">
                  <p>
                    PG 정산서 등에서 직접 확인한 내용을 적습니다. 고객 개인정보 · 주문번호 ·
                    계좌번호는 적지 않습니다.
                  </p>
                  <p>
                    해소하면 같은 금액이 다시 대사되어도 다시 열리지 않습니다. 금액이 달라지면 다시
                    열립니다.
                  </p>
                </div>
              </div>
              {formError && (
                <p
                  role="alert"
                  tabIndex={-1}
                  data-focus="resolve-form-error"
                  className="text-sm text-danger"
                >
                  {formError}
                </p>
              )}
              <div className="flex flex-wrap items-center gap-3">
                {/* 보내는 중에도 disabled 로 두지 않는다 — 포커스가 body 로 빠진다. 겹친 요청은 send 가 막는다 */}
                <Button aria-disabled={sending || undefined} className={guarded} onClick={send}>
                  {sending ? '보내는 중…' : '직접 해소'}
                </Button>
                <Button
                  variant="secondary"
                  aria-disabled={sending || undefined}
                  className={guarded}
                  onClick={cancel}
                >
                  취소
                </Button>
              </div>
            </>
          )}
        </div>
      </td>
    </tr>
  );
}
