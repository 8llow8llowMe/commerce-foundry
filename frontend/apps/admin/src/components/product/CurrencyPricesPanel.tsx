'use client';

import { ApiError, apiFetch } from '@cf/api-client';
import { Button, FieldError, TextField } from '@cf/ui';
import { useRouter } from 'next/navigation';
import { useEffect, useId, useRef, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { LOAD_FAILED } from '@/lib/api-errors';
import {
  CURRENCY_NOTHING_CHANGED,
  CURRENCY_PRICES_RELOAD_CODES,
  CURRENCY_PRICES_VALIDATION,
  CURRENCY_REMOVE_BLOCK_TEXT,
  CURRENCY_STALE_READ_ONLY,
  currencyFieldKey,
  currencyFormsDirty,
  currencyFormsOf,
  currencyPanelBlock,
  currencyPricesPatch,
  currencyRemoveBlock,
  currencySaveState,
  currencySkuRowsOf,
  currencyUnitLabel,
  isCurrencyPrices,
  loadCurrencyPrices,
  removeCurrencyPatch,
  type CurrencyForm,
  type CurrencyPrices,
  type CurrencyPricesLoad,
  type CurrencyPricesPatch,
  type CurrencyRemoveBlock,
  type CurrencySkuRow,
} from '@/lib/product/currency-prices';
import { productDeletedHref } from '@/lib/product/delete';
import { productCurrencyPricesPath } from '@/lib/product/section';
import { UPDATE_CONFLICT, VERSION_MISSING } from '@/lib/product/update';
import { useSectionSave } from '@/lib/product/use-section-save';
import { LOCKED_NOTICE, useReportDirty, type PanelProps } from './option-panel';
import { SectionForm } from './SectionEditFrame';

const linkButton = 'w-fit text-sm text-muted-fg underline underline-offset-4 disabled:opacity-50';
const cell = 'h-9 w-32 rounded-md border bg-bg px-2';

export const CURRENCY_PANEL_TITLE = '추가 통화 가격';
export const CURRENCY_READ_ONLY =
  '추가 통화 가격을 고칠 권한이 없어 볼 수만 있습니다. 권한이 필요하면 대표 관리자에게 요청해 주세요.';
export const CURRENCY_SAVED = '추가 통화 가격을 저장했습니다.';
export const currencyRemoved = (currency: string) =>
  `${currency} 가격을 지웠습니다. 이제 ${currency} 로 팔지 않습니다.`;

export type CurrencyPanelProps = Omit<PanelProps, 'onSaved'> & {
  /** 상품 쓰기 권한(`canManageCatalog`). false 면 읽기 전용, null(역할 모름)이면 막지 않고 서버 403 에 맡긴다 */
  canManage: boolean | null;
  /** 마지막으로 읽거나 저장한 응답 — 버전이 지금 상품과 같으면 다시 읽지 않는다 */
  seed: CurrencyPrices | null;
  /** 읽은 응답. 기능이 꺼져 있으면(409 `PRODUCT_PRICE_001`) null — 부모가 SKU_ADMIN_004 안내를 거둔다 */
  onLoaded: (prices: CurrencyPrices | null) => void;
  onSaved: (prices: CurrencyPrices, message: string) => void;
};

type PanelLoad = CurrencyPricesLoad | { kind: 'loading' };

/**
 * 옵션 · SKU 화면의 "추가 통화 가격"(#20 B2). 기준통화 밖 통화의 판매가 · 정가 · SKU 추가금을 고친다.
 * 섹션이 그려질 때마다(저장 · 다시 읽기 뒤) 다시 읽는다 — 같은 화면의 다른 폼 저장이 버전과 SKU 를 바꾸기 때문이다.
 * 기능이 꺼져 있으면(409 `PRODUCT_PRICE_001`) 아무것도 그리지 않는다.
 */
export function CurrencyPricesPanel(props: CurrencyPanelProps) {
  const { product, seed, onLoaded } = props;
  const router = useRouter();
  const [load, setLoad] = useState<PanelLoad>(() =>
    seed !== null && seed.version === product.version
      ? { kind: 'ok', prices: seed }
      : { kind: 'loading' },
  );

  useEffect(() => {
    if (load.kind !== 'loading') return;
    let active = true;
    loadCurrencyPrices(product.productId).then(
      (result) => {
        if (!active) return;
        if (result.kind === 'gone') {
          router.replace(productDeletedHref('gone'));
          return;
        }
        if (result.kind === 'ok') onLoaded(result.prices);
        if (result.kind === 'disabled') onLoaded(null);
        setLoad(result);
      },
      () => {
        if (active) setLoad({ kind: 'failed' });
      },
    );
    return () => {
      active = false;
    };
  }, [load.kind, product.productId, router, onLoaded]);

  return (
    <CurrencyPricesView
      {...props}
      load={load}
      // 한 번 켜져 있음을 본 뒤 다시 읽는 동안은 자리를 지켜 화면이 튀지 않게 한다
      known={seed !== null}
      onRetry={() => setLoad({ kind: 'loading' })}
    />
  );
}

/** 읽기 상태별 화면 — 시험이 상태를 바로 넣어 그린다 */
export function CurrencyPricesView({
  load,
  known = false,
  onRetry,
  ...props
}: CurrencyPanelProps & { load: PanelLoad; known?: boolean; onRetry: () => void }) {
  switch (load.kind) {
    case 'loading':
      return known ? (
        <p role="status" className="text-sm text-muted-fg">
          {CURRENCY_PANEL_TITLE}을 불러오는 중…
        </p>
      ) : null;
    case 'disabled':
    case 'gone':
      return null;
    case 'denied':
      return <AccessNotice denied={load.denied} />;
    case 'failed':
      return (
        <section aria-label={CURRENCY_PANEL_TITLE} className="flex flex-col gap-2">
          <h2 className="font-semibold">{CURRENCY_PANEL_TITLE}</h2>
          <div role="alert" className="flex items-center gap-4">
            <p className="text-sm text-danger">{LOAD_FAILED}</p>
            <Button type="button" variant="secondary" onClick={onRetry}>
              다시 불러오기
            </Button>
          </div>
        </section>
      );
    case 'ok':
      // 기준통화 밖 지원 통화가 없으면 고칠 것이 없다
      if (load.prices.editableCurrencies.length === 0) return null;
      return <CurrencyPricesForm {...props} prices={load.prices} />;
  }
}

function CurrencyPricesForm({
  product,
  prices,
  locked,
  canManage,
  onDirty,
  onSaved,
  onReloaded,
}: CurrencyPanelProps & { prices: CurrencyPrices }) {
  const rows = currencySkuRowsOf(product);
  const [initial] = useState(() => currencyFormsOf(prices, rows));
  const [forms, setForms] = useState<CurrencyForm[]>(initial);
  const [removing, setRemoving] = useState<string | null>(null);
  const savedMessage = useRef(CURRENCY_SAVED);
  const readOnly = canManage === false;
  const dirty = currencyFormsDirty(forms, initial);
  useReportDirty(dirty, onDirty);
  const section = useSectionSave<CurrencyPrices>({
    product,
    onSaved: (saved) => onSaved(saved, savedMessage.current),
    onReloaded,
    isField: () => false,
    validation: CURRENCY_PRICES_VALIDATION,
    reloadCodes: CURRENCY_PRICES_RELOAD_CODES,
  });

  if (section.forbidden) return <AccessNotice denied="forbidden" />;

  // 상세 버전이 비었거나(이관 · 시드), 상세와 통화 가격을 다른 버전에서 읽었다(그사이 다른 저장 — 둘 다 다시 읽는다)
  const block = currencyPanelBlock(product.version, prices.version);
  const preview = currencyPricesPatch(forms, prices, rows, prices.version);
  const { unchanged, blocked } = currencySaveState({ dirty, preview, block });
  const busy = section.busy !== null;
  const removeBlock = currencyRemoveBlock({ dirty, busy, block });

  const send = async (request: CurrencyPricesPatch) => {
    const saved = await apiFetch<unknown>(productCurrencyPricesPath(product.productId), {
      method: 'PATCH',
      json: request,
    });
    // 저장은 됐지만 모양을 모른다 — 결과 모름으로 보고 다시 읽게 한다
    if (!isCurrencyPrices(saved)) throw new ApiError('invalidResponse', 200, null, null);
    return saved;
  };
  const save = () => {
    savedMessage.current = CURRENCY_SAVED;
    void section.save((version) => {
      const built = currencyPricesPatch(forms, prices, rows, version);
      if (!built.ok) return built;
      if (built.request === null)
        return { ok: false, errors: { form: [CURRENCY_NOTHING_CHANGED] } };
      return { ok: true, request: built.request };
    }, send);
  };
  const remove = (currency: string) => {
    setRemoving(null);
    savedMessage.current = currencyRemoved(currency);
    void section.save(
      (version) => ({ ok: true, request: removeCurrencyPatch(currency, version) }),
      send,
    );
  };
  const patch = (currency: string, value: Partial<CurrencyForm>) =>
    setForms((current) =>
      current.map((form) => (form.currency === currency ? { ...form, ...value } : form)),
    );

  return (
    <SectionForm
      section={section}
      title={CURRENCY_PANEL_TITLE}
      description={`기준통화(${prices.baseCurrency}) 밖의 통화로 팔 때의 가격입니다. 환산하지 않고 통화마다 따로 정합니다. 기준통화 가격은 가격 수정 화면과 위 SKU 표에서 고칩니다. SKU 추가금 칸을 비우면 그 SKU 는 이 통화로 팔지 않고, 0 은 추가금 없음입니다.`}
      unchanged={unchanged}
      locked={locked}
      readOnly={readOnly}
      blocked={blocked}
      onSave={save}
      // 칸 묶음 밖 — 읽기 전용 · 잠금이어도 다시 불러오기는 누를 수 있다
      notice={
        <BlockNotice
          block={block}
          readOnly={readOnly}
          reloading={section.busy === 'reloading'}
          onReload={() => void section.reloadLatest()}
        />
      }
    >
      {readOnly && <p className="text-sm text-muted-fg">{CURRENCY_READ_ONLY}</p>}
      {locked && <p className="text-sm text-muted-fg">{LOCKED_NOTICE}</p>}
      {forms.map((form) => (
        <CurrencyBlock
          key={form.currency}
          form={form}
          rows={rows}
          errorsOf={section.errorsOf}
          readOnly={readOnly}
          removeBlock={removeBlock}
          onChange={(value) => patch(form.currency, value)}
          onOpen={() => patch(form.currency, { open: true })}
          onCancelNew={() =>
            patch(form.currency, initial.find((item) => item.currency === form.currency) ?? {})
          }
          onRemove={() => setRemoving(form.currency)}
        />
      ))}
      {dirty && !readOnly && (
        <button type="button" onClick={() => setForms(initial)} className={linkButton}>
          고친 내용 되돌리기
        </button>
      )}
      {removing !== null && (
        <CurrencyRemoveDialog
          currency={removing}
          onCancel={() => setRemoving(null)}
          onConfirm={() => remove(removing)}
        />
      )}
    </SectionForm>
  );
}

/** 저장을 막는 이유 안내. 버전이 없으면 다시 불러와도 같으므로 버튼이 없다 */
function BlockNotice({
  block,
  readOnly,
  reloading,
  onReload,
}: {
  block: ReturnType<typeof currencyPanelBlock>;
  readOnly: boolean;
  reloading: boolean;
  onReload: () => void;
}) {
  if (block === null) return null;
  if (block === 'versionMissing') {
    return (
      <p role="alert" className="rounded-md bg-muted px-4 py-3 text-sm text-danger">
        {VERSION_MISSING}
      </p>
    );
  }
  return (
    <div role="alert" className="rounded-md bg-muted px-4 py-3 text-sm text-danger">
      <p>{readOnly ? CURRENCY_STALE_READ_ONLY : UPDATE_CONFLICT}</p>
      <button
        type="button"
        disabled={reloading}
        onClick={onReload}
        className="mt-2 text-fg underline underline-offset-4 disabled:opacity-50"
      >
        {reloading ? '불러오는 중…' : '최신 내용 불러오기'}
      </button>
    </div>
  );
}

function CurrencyBlock({
  form,
  rows,
  errorsOf,
  readOnly,
  removeBlock,
  onChange,
  onOpen,
  onCancelNew,
  onRemove,
}: {
  form: CurrencyForm;
  rows: CurrencySkuRow[];
  errorsOf: (key: string) => string[];
  readOnly: boolean;
  removeBlock: CurrencyRemoveBlock;
  onChange: (value: Partial<CurrencyForm>) => void;
  onOpen: () => void;
  onCancelNew: () => void;
  onRemove: () => void;
}) {
  const { currency } = form;
  const removeHintId = useId();
  const unit = currencyUnitLabel(currency);
  const at = (field: string) => errorsOf(currencyFieldKey(currency, field));

  return (
    <div
      role="group"
      aria-label={`${currency} 가격`}
      className="flex flex-col gap-4 rounded-md border border-border p-4"
    >
      <div className="flex flex-wrap items-center gap-3">
        <h3 className="font-medium">{currency}</h3>
        <span className="text-sm text-muted-fg">
          {form.saved ? '판매 가격 등록됨' : form.open ? '새로 등록 중' : '등록 안 됨'}
        </span>
      </div>
      {!form.open ? (
        <div className="flex flex-wrap items-center gap-3 text-sm">
          <p className="text-muted-fg">가격이 없어 {currency} 로 팔지 않습니다.</p>
          {!readOnly && (
            <button type="button" onClick={onOpen} className={linkButton}>
              {currency} 가격 등록
            </button>
          )}
        </div>
      ) : (
        <>
          <div className="flex flex-wrap items-start gap-3">
            <TextField
              label={`판매가 (${unit})`}
              inputMode="decimal"
              value={form.salePrice}
              onChange={(event) => onChange({ salePrice: event.currentTarget.value })}
              errors={at('salePrice')}
              className="w-48"
              required
            />
            <TextField
              label={`정가 (선택, ${unit})`}
              inputMode="decimal"
              value={form.listPrice}
              onChange={(event) => onChange({ listPrice: event.currentTarget.value })}
              errors={at('listPrice')}
              className="w-48"
            />
          </div>
          <div className="overflow-x-auto">
            <table className="w-full text-left text-sm">
              <thead className="text-muted-fg">
                <tr>
                  <th className="py-2 pr-3 font-medium">조합</th>
                  <th className="py-2 pr-3 font-medium">판매 상태</th>
                  <th className="py-2 pr-3 font-medium">추가금({currency})</th>
                </tr>
              </thead>
              <tbody>
                {rows.map((row) => {
                  const errors = at(`sku.${row.skuId}`);
                  return (
                    <tr key={row.skuId} className="border-t border-border align-top">
                      <td className="py-2 pr-3">
                        {row.label}
                        {row.retired && <span className="ml-2 text-muted-fg">(은퇴 옵션)</span>}
                      </td>
                      <td className={`py-2 pr-3 ${row.onSale ? '' : 'text-muted-fg'}`}>
                        {row.saleStatusName}
                      </td>
                      <td className="py-2 pr-3">
                        <div className="flex flex-col gap-1">
                          <input
                            aria-label={`${row.label} ${currency} 추가금`}
                            aria-invalid={errors.length > 0 || undefined}
                            inputMode="decimal"
                            placeholder="팔지 않음"
                            value={form.skus[row.skuId] ?? ''}
                            onChange={(event) =>
                              onChange({
                                skus: { ...form.skus, [row.skuId]: event.currentTarget.value },
                              })
                            }
                            className={`${cell} ${errors.length > 0 ? 'border-danger' : 'border-border'}`}
                          />
                          <FieldError messages={errors} />
                        </div>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
          <FieldError messages={at('skus')} />
          {!readOnly &&
            (form.saved ? (
              <div className="flex flex-col gap-1">
                <button
                  type="button"
                  disabled={removeBlock !== null}
                  aria-describedby={removeBlock !== null ? removeHintId : undefined}
                  onClick={onRemove}
                  className={linkButton}
                >
                  {currency} 판매 안 함
                </button>
                {removeBlock !== null && (
                  <p id={removeHintId} className="text-xs text-muted-fg">
                    {CURRENCY_REMOVE_BLOCK_TEXT[removeBlock]}
                  </p>
                )}
              </div>
            ) : (
              <button type="button" onClick={onCancelNew} className={linkButton}>
                등록 취소
              </button>
            ))}
        </>
      )}
    </div>
  );
}

/** "판매 안 함" 확인 — 그 통화의 판매가 · 정가 · SKU 추가금을 모두 지운다. 처음 포커스는 취소다 */
function CurrencyRemoveDialog({
  currency,
  onCancel,
  onConfirm,
}: {
  currency: string;
  onCancel: () => void;
  onConfirm: () => void;
}) {
  const id = useId();
  const dialog = useRef<HTMLDialogElement>(null);

  useEffect(() => {
    const modal = dialog.current;
    if (modal && !modal.open) modal.showModal();
    modal?.querySelector<HTMLButtonElement>('[data-cancel]')?.focus();
  }, []);

  const cancel = () => {
    dialog.current?.close();
    onCancel();
  };

  return (
    <dialog
      ref={dialog}
      aria-labelledby={`${id}-title`}
      aria-describedby={`${id}-description`}
      onCancel={(event) => {
        event.preventDefault();
        cancel();
      }}
      className="m-auto w-[calc(100%-2rem)] max-w-md rounded-md border border-border bg-bg p-5 text-fg backdrop:bg-fg/40"
    >
      <h2 id={`${id}-title`} className="font-semibold">
        {currency} 로 팔지 않을까요?
      </h2>
      <p id={`${id}-description`} className="mt-2 text-sm text-muted-fg">
        {currency} 판매가 · 정가와 모든 SKU 의 {currency} 추가금을 지웁니다. 다시 팔려면 가격을
        처음부터 등록해야 합니다.
      </p>
      <div className="mt-5 flex flex-wrap justify-end gap-2">
        <Button type="button" variant="secondary" onClick={cancel} data-cancel>
          취소
        </Button>
        <Button
          type="button"
          onClick={() => {
            dialog.current?.close();
            onConfirm();
          }}
        >
          {currency} 판매 안 함
        </Button>
      </div>
    </dialog>
  );
}
