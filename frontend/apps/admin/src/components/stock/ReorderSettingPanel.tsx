'use client';

import { apiFetch } from '@cf/api-client';
import { Button, FieldError, TextField } from '@cf/ui';
import { useEffect, useId, useRef, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied, type FormErrors } from '@/lib/api-errors';
import {
  DELETED_NOTICE,
  emptyReorderSetting,
  LEAD_TIME_MAX,
  LEAD_TIME_MIN,
  reorderSettingFailure,
  reorderSettingForm,
  reorderSettingPath,
  reorderSettingRequest,
  SAVED_NOTICE,
  SETTING_CONFLICT_NOTICE,
  SETTING_NOT_FOUND,
  type ReorderSetting,
  type ReorderSettingForm,
  type ReorderSettingRequest,
} from '@/lib/stock/reorder';

type Loaded =
  | { kind: 'loading' }
  | { kind: 'ok'; setting: ReorderSetting }
  | { kind: 'failed' }
  | { kind: 'notFound' }
  | { kind: 'denied'; denied: AccessDenied };

/**
 * 상품 옵션 하나의 재주문 설정(#841) — 납기(일) · 입고 예정 수량. 열 때 서버 설정을 읽는다(`GET .../reorder-setting`).
 * 둘 다 비우고 저장하면 설정을 지운다(PUT 은 둘 다 비면 400 `STOCK_REORDER_003`). 저장 · 삭제는 대표 관리자만(`canManage`) — 매니저는 읽기만 한다.
 * 추천은 다음 정기 계산(최대 1시간) 뒤 반영되므로 저장 뒤 목록을 다시 읽지 않고 그 사실을 안내한다.
 */
export function ReorderSettingPanel({
  skuId,
  label,
  canManage,
  onClose,
  onReadAccessDenied,
}: {
  skuId: string;
  /** 상품명 · 옵션 이름 */
  label: string;
  canManage: boolean;
  onClose: () => void;
  onReadAccessDenied?: () => void;
}) {
  const id = useId();
  const titleRef = useRef<HTMLHeadingElement>(null);
  const [loaded, setLoaded] = useState<Loaded>({ kind: 'loading' });
  const [tick, setTick] = useState(0);
  const [form, setForm] = useState<ReorderSettingForm>(() => reorderSettingForm(null));
  const [errors, setErrors] = useState<FormErrors>({});
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const reloadAfterConflict = useRef(false);
  const errorsOf = (key: string) => errors[key] ?? [];

  // 열리면(행의 버튼) 제목으로 포커스를 옮긴다 — 패널이 표 위에 있어 누른 버튼과 멀다
  useEffect(() => {
    titleRef.current?.focus();
  }, []);

  useEffect(() => {
    let alive = true;
    apiFetch<ReorderSetting>(reorderSettingPath(skuId)).then(
      (setting) => {
        if (!alive) return;
        setLoaded({ kind: 'ok', setting });
        setForm(reorderSettingForm(setting));
        // 409 뒤 다시 읽기가 성공했을 때만 "다시 불러왔다" 고 안내한다
        if (reloadAfterConflict.current) setNotice(SETTING_CONFLICT_NOTICE);
        reloadAfterConflict.current = false;
      },
      (cause: unknown) => {
        if (!alive) return;
        reloadAfterConflict.current = false;
        const denied = accessDeniedOf(cause);
        if (denied) {
          setLoaded({ kind: 'denied', denied });
          onReadAccessDenied?.();
        } else if (reorderSettingFailure(cause).kind === 'notFound') {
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

  const run = async (kind: 'save' | 'delete') => {
    if (busy) return;
    let save: ReorderSettingRequest | null = null;
    if (kind === 'save') {
      const built = reorderSettingRequest(form);
      if (!built.ok) {
        setErrors(built.errors);
        return;
      }
      // 둘 다 비우고 저장 — 지우기와 같다
      if (built.kind === 'save') save = built.request;
    }
    setBusy(true);
    setErrors({});
    setNotice(null);
    try {
      // DELETE 는 본문이 없다(200, 미설정도 200) — 비운 설정으로 바꿔 그린다
      let setting: ReorderSetting;
      if (save) {
        setting = await apiFetch<ReorderSetting>(reorderSettingPath(skuId), {
          method: 'PUT',
          json: save,
        });
      } else {
        await apiFetch<null>(reorderSettingPath(skuId), { method: 'DELETE' });
        setting = emptyReorderSetting(skuId);
      }
      setLoaded({ kind: 'ok', setting });
      setForm(reorderSettingForm(setting));
      setNotice(save ? SAVED_NOTICE : DELETED_NOTICE);
    } catch (cause) {
      const failure = reorderSettingFailure(cause);
      if (failure.kind === 'access') setLoaded({ kind: 'denied', denied: failure.denied });
      else if (failure.kind === 'notFound') setLoaded({ kind: 'notFound' });
      else if (failure.kind === 'conflict') {
        // 다시 읽는 동안 폼을 숨겨 옛 값으로 저장하거나 늦은 응답이 입력을 덮지 않게 한다
        reloadAfterConflict.current = true;
        setLoaded({ kind: 'loading' });
        setTick((n) => n + 1);
      } else setErrors(failure.errors);
    } finally {
      setBusy(false);
    }
  };

  const setting = loaded.kind === 'ok' ? loaded.setting : null;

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
            재주문 설정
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
          {SETTING_NOT_FOUND}
        </p>
      )}
      {loaded.kind === 'failed' && (
        <div role="alert" className="flex items-center gap-4">
          <p className="text-sm text-danger">{LOAD_FAILED}</p>
          <Button variant="secondary" onClick={() => setTick((n) => n + 1)}>
            다시 불러오기
          </Button>
        </div>
      )}

      {setting && canManage && (
        <form
          noValidate
          onSubmit={(event) => {
            event.preventDefault();
            void run('save');
          }}
          className="flex flex-col gap-4"
        >
          <fieldset disabled={busy} className="grid min-w-0 gap-4 sm:grid-cols-2">
            <div className="flex flex-col gap-1">
              <TextField
                label="납기 (일)"
                inputMode="numeric"
                value={form.leadTimeDays}
                onChange={(event) => {
                  const leadTimeDays = event.currentTarget.value;
                  setForm((current) => ({ ...current, leadTimeDays }));
                }}
                errors={errorsOf('leadTimeDays')}
              />
              <p className="text-xs text-muted-fg">
                주문한 뒤 입고까지 걸리는 날수입니다({LEAD_TIME_MIN}~{LEAD_TIME_MAX}일). 비우면 기본
                납기를 씁니다.
              </p>
            </div>
            <div className="flex flex-col gap-1">
              <TextField
                label="입고 예정 수량"
                inputMode="numeric"
                value={form.incomingQuantity}
                onChange={(event) => {
                  const incomingQuantity = event.currentTarget.value;
                  setForm((current) => ({ ...current, incomingQuantity }));
                }}
                errors={errorsOf('incomingQuantity')}
              />
              <p className="text-xs text-muted-fg">
                이미 주문해 들어올 수량입니다. 모르면 비워 두세요. 입고 처리와 자동으로 맞춰지지
                않으니 입고되면 고쳐 주세요.
              </p>
            </div>
          </fieldset>
          <FieldError messages={errorsOf('form')} />
          <div className="flex flex-wrap gap-3">
            <Button type="submit" disabled={busy}>
              {busy ? '저장 중…' : '저장'}
            </Button>
            {setting.configured && (
              <Button
                type="button"
                variant="secondary"
                disabled={busy}
                onClick={() => void run('delete')}
              >
                설정 지우기
              </Button>
            )}
          </div>
        </form>
      )}

      {setting && !canManage && (
        <div className="flex flex-col gap-2 text-sm">
          <dl className="grid grid-cols-[auto_1fr] gap-x-6 gap-y-1">
            <dt className="text-muted-fg">납기</dt>
            <dd>{setting.leadTimeDays === null ? '기본 납기' : `${setting.leadTimeDays}일`}</dd>
            <dt className="text-muted-fg">입고 예정 수량</dt>
            <dd>{setting.incomingQuantity === null ? '모름' : `${setting.incomingQuantity}개`}</dd>
          </dl>
          <p className="text-muted-fg">재주문 설정을 바꾸는 일은 대표 관리자만 할 수 있습니다.</p>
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
