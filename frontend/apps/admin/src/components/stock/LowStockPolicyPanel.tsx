'use client';

import { apiFetch } from '@cf/api-client';
import { Button, Checkbox, FieldError, TextField } from '@cf/ui';
import { useEffect, useId, useRef, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied, type FormErrors } from '@/lib/api-errors';
import {
  emptyLowStockPolicy,
  lowStockPolicyFailure,
  lowStockPolicyForm,
  lowStockPolicyPath,
  lowStockPolicyRequest,
  parseLowStockPolicy,
  POLICY_CONFLICT_NOTICE,
  POLICY_DELETED,
  POLICY_NOT_FOUND,
  policySavedNotice,
  thresholdText,
  velocityText,
  type LowStockPolicy,
  type LowStockPolicyForm,
  type LowStockPolicyRequest,
} from '@/lib/stock/low-policy';

type Loaded =
  | { kind: 'loading' }
  | { kind: 'ok'; policy: LowStockPolicy }
  | { kind: 'failed' }
  | { kind: 'notFound' }
  | { kind: 'denied'; denied: AccessDenied };

export const VELOCITY_TOGGLE_LABEL = '판매 속도에 맞춰 기준 자동으로 올리기';
export const MANAGE_ONLY_NOTICE = '품절 임박 기준은 대표 관리자만 바꿀 수 있습니다.';

/**
 * 상품 옵션 하나의 품절 임박 기준(#229) — 기준 수량(고정) · 판매 속도에 맞춰 자동으로 올리기(opt-in).
 * 열 때 서버 정책을 읽어 폼을 채운다(`GET .../low-stock-policy`). 목록의 적용 기준으로 채우지 않는다 —
 * 판매 속도로 올라간 값을 고정 기준으로 굳히게 된다. 저장은 두 칸을 늘 명시해 PUT, 기준이 있으면 "기준 해제"(DELETE).
 * 저장 · 해제는 대표 관리자만(`canManage`) — 매니저는 읽기만 한다. 성공하면 `onChanged` 로 부모가 목록을 다시 읽게 한다.
 */
export function LowStockPolicyPanel({
  skuId,
  label,
  canManage,
  onClose,
  onChanged,
  onReadAccessDenied,
}: {
  skuId: string;
  /** 상품명 · 옵션 이름 */
  label: string;
  canManage: boolean;
  onClose: () => void;
  onChanged?: () => void;
  onReadAccessDenied?: () => void;
}) {
  const id = useId();
  const titleRef = useRef<HTMLHeadingElement>(null);
  const [loaded, setLoaded] = useState<Loaded>({ kind: 'loading' });
  const [tick, setTick] = useState(0);
  const [form, setForm] = useState<LowStockPolicyForm>(() => lowStockPolicyForm(null));
  const [errors, setErrors] = useState<FormErrors>({});
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const reloadAfterConflict = useRef(false);
  const errorsOf = (key: string) => errors[key] ?? [];

  // 열리면(행의 버튼) 제목으로 포커스를 옮긴다 — 패널이 누른 버튼과 떨어져 있다
  useEffect(() => {
    titleRef.current?.focus();
  }, []);

  useEffect(() => {
    let alive = true;
    apiFetch<unknown>(lowStockPolicyPath(skuId)).then(
      (raw) => {
        if (!alive) return;
        const policy = parseLowStockPolicy(raw);
        if (!policy) {
          reloadAfterConflict.current = false;
          setLoaded({ kind: 'failed' });
          return;
        }
        setLoaded({ kind: 'ok', policy });
        setForm(lowStockPolicyForm(policy));
        // 409 뒤 다시 읽기가 성공했을 때만 "다시 불러왔다" 고 안내한다
        if (reloadAfterConflict.current) setNotice(POLICY_CONFLICT_NOTICE);
        reloadAfterConflict.current = false;
      },
      (cause: unknown) => {
        if (!alive) return;
        reloadAfterConflict.current = false;
        const denied = accessDeniedOf(cause);
        if (denied) {
          setLoaded({ kind: 'denied', denied });
          onReadAccessDenied?.();
        } else if (lowStockPolicyFailure(cause).kind === 'notFound') {
          setLoaded({ kind: 'notFound' });
        } else {
          setLoaded({ kind: 'failed' });
        }
      },
    );
    return () => {
      alive = false;
    };
  }, [skuId, tick, onReadAccessDenied]);

  const reload = () => {
    setLoaded({ kind: 'loading' });
    setTick((n) => n + 1);
  };

  const run = async (kind: 'save' | 'delete') => {
    if (busy) return;
    let request: LowStockPolicyRequest | null = null;
    if (kind === 'save') {
      const built = lowStockPolicyRequest(form);
      if (!built.ok) {
        setErrors(built.errors);
        return;
      }
      request = built.request;
    }
    setBusy(true);
    setErrors({});
    setNotice(null);
    try {
      if (request) {
        const raw = await apiFetch<unknown>(lowStockPolicyPath(skuId), {
          method: 'PUT',
          json: request,
        });
        const policy = parseLowStockPolicy(raw);
        // 저장은 됐지만 응답 모양이 다르면 서버 값을 다시 읽어 폼을 맞춘다
        if (policy) {
          setLoaded({ kind: 'ok', policy });
          setForm(lowStockPolicyForm(policy));
        } else reload();
        setNotice(policySavedNotice(request));
      } else {
        // DELETE 는 본문이 없다(200, 미설정도 200) — 미설정 모양으로 바꿔 그린다
        await apiFetch<null>(lowStockPolicyPath(skuId), { method: 'DELETE' });
        const policy = emptyLowStockPolicy(skuId);
        setLoaded({ kind: 'ok', policy });
        setForm(lowStockPolicyForm(policy));
        setNotice(POLICY_DELETED);
      }
      onChanged?.();
    } catch (cause) {
      const failure = lowStockPolicyFailure(cause);
      if (failure.kind === 'access') setLoaded({ kind: 'denied', denied: failure.denied });
      else if (failure.kind === 'notFound') setLoaded({ kind: 'notFound' });
      else if (failure.kind === 'conflict') {
        // 다시 읽는 동안 폼을 숨겨 옛 값으로 저장하거나 늦은 응답이 입력을 덮지 않게 한다
        reloadAfterConflict.current = true;
        reload();
      } else setErrors(failure.errors);
    } finally {
      setBusy(false);
    }
  };

  const policy = loaded.kind === 'ok' ? loaded.policy : null;

  return (
    <section
      aria-labelledby={`${id}-title`}
      className="flex flex-col gap-4 rounded-md bg-muted/50 p-5"
    >
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2
            id={`${id}-title`}
            ref={titleRef}
            tabIndex={-1}
            className="font-semibold outline-none"
          >
            품절 임박 기준
          </h2>
          <p className="mt-1 text-sm text-muted-fg">{label}</p>
        </div>
        <Button variant="secondary" onClick={onClose}>
          닫기
        </Button>
      </div>

      {loaded.kind === 'loading' && <p className="text-sm text-muted-fg">불러오는 중…</p>}
      {loaded.kind === 'denied' && <AccessNotice denied={loaded.denied} />}
      {loaded.kind === 'notFound' && (
        <p role="alert" className="text-sm text-danger">
          {POLICY_NOT_FOUND}
        </p>
      )}
      {loaded.kind === 'failed' && (
        <div role="alert" className="flex items-center gap-4">
          <p className="text-sm text-danger">{LOAD_FAILED}</p>
          <Button variant="secondary" onClick={reload}>
            다시 불러오기
          </Button>
        </div>
      )}

      {policy && !policy.enabled && (
        <p className="text-sm text-muted-fg">
          아직 기준을 정하지 않았습니다. 기준을 정해야 품절 임박 목록에 오를 수 있습니다.
        </p>
      )}

      {policy && canManage && (
        <form
          noValidate
          onSubmit={(event) => {
            event.preventDefault();
            void run('save');
          }}
          className="flex flex-col gap-4"
        >
          <fieldset disabled={busy} className="flex min-w-0 flex-col gap-4">
            <div className="flex max-w-xs flex-col gap-1">
              <TextField
                label="기준 수량"
                inputMode="numeric"
                required
                value={form.thresholdQuantity}
                onChange={(event) => {
                  const thresholdQuantity = event.currentTarget.value;
                  setForm((current) => ({ ...current, thresholdQuantity }));
                }}
                errors={errorsOf('thresholdQuantity')}
              />
              <p className="text-xs text-muted-fg">
                판매 가능 수량이 이 수량 이하가 되면 품절 임박 목록에 오릅니다. 0으로 두면 품절됐을
                때만 오릅니다.
              </p>
            </div>
            <div className="flex flex-col gap-1">
              <Checkbox
                label={VELOCITY_TOGGLE_LABEL}
                checked={form.velocityThresholdEnabled}
                onChange={(event) => {
                  const velocityThresholdEnabled = event.currentTarget.checked;
                  setForm((current) => ({ ...current, velocityThresholdEnabled }));
                }}
              />
              <VelocityHelp />
            </div>
          </fieldset>
          <FieldError messages={errorsOf('form')} />
          <div className="flex flex-wrap gap-3">
            <Button type="submit" disabled={busy}>
              {busy ? '저장 중…' : '저장'}
            </Button>
            {policy.enabled && (
              <Button
                type="button"
                variant="secondary"
                disabled={busy}
                onClick={() => void run('delete')}
              >
                기준 해제
              </Button>
            )}
          </div>
        </form>
      )}

      {policy && !canManage && (
        <div className="flex flex-col gap-2 text-sm">
          <dl className="grid grid-cols-[auto_1fr] gap-x-6 gap-y-1">
            <dt className="text-muted-fg">기준 수량</dt>
            <dd>{thresholdText(policy)}</dd>
            <dt className="text-muted-fg">{VELOCITY_TOGGLE_LABEL}</dt>
            <dd>{velocityText(policy)}</dd>
          </dl>
          <p className="text-muted-fg">{MANAGE_ONLY_NOTICE}</p>
        </div>
      )}

      {notice && (
        <p role="status" className="text-sm">
          {notice}
        </p>
      )}
    </section>
  );
}

/** 판매 속도 기준 설명 — 비개발자 운영자용 쉬운 말 */
function VelocityHelp() {
  return (
    <ul className="ml-7 flex list-disc flex-col gap-0.5 pl-4 text-xs text-muted-fg">
      <li>
        최근에 잘 팔리는 옵션이면, 주문한 물건이 들어올 때까지(납기) 팔릴 만큼으로 기준을 자동으로
        올립니다.
      </li>
      <li>위에서 직접 정한 기준 수량보다 낮아지지는 않습니다.</li>
      <li>
        재주문 설정의 납기(없으면 기본 납기)가 있어야 하고, 재주문 추천 계산이 돌아야 반영됩니다.
        반영까지 시간이 걸릴 수 있습니다.
      </li>
    </ul>
  );
}
