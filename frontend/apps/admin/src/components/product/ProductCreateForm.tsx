'use client';

import { apiFetch, type Currency } from '@cf/api-client';
import { Button, Checkbox, FieldError, TextField } from '@cf/ui';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useCallback, useEffect, useId, useRef, useState, type ReactNode } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied, type FormErrors } from '@/lib/api-errors';
import { flattenTree, type CategoryRow } from '@/lib/category/tree';
import { CATEGORIES_PATH, type CategoryTree } from '@/lib/category/types';
import { onboardingTasks, type OnboardingTasksStore } from '@/lib/onboarding/tasks-store';
import {
  changeProductCurrency,
  CREATE_PRODUCT_PATH,
  createdProductHref,
  CURRENCIES,
  emptyProductForm,
  localToday,
  MAX_QUANTITY_MAX,
  NAME_MAX,
  productRequest,
  pruneCategories,
  SALE_STATUS_LABELS,
  skuRows,
  SUMMARY_MAX,
  ZERO_ADDITIONAL_REQUIRED,
  type OptionGroupForm,
  type ProductCreateForm as Form,
  type ProductCreateRequest,
  type ProductCreateResponse,
  type SaleStatusCode,
} from '@/lib/product/create';
import { createFailure, errorSummary } from '@/lib/product/create-errors';
import { CategoryFields } from './CategoryFields';
import { HiddenProductConfirmation } from './HiddenProductConfirmation';
import { VisibleField } from './VisibleField';
import { CustomOrderFields } from './CustomOrderFields';
import { DescriptionHtmlField } from './DescriptionHtmlField';
import { ProductDescriptionEditor } from './ProductDescriptionEditor';
import { OptionEditor } from './OptionEditor';
import { ProductImagesField } from './ProductImagesField';
import { SkuTable } from './SkuTable';

const selectClass = 'h-10 rounded-md border border-border bg-bg px-3';

type Categories =
  | { kind: 'loading' }
  | { kind: 'ok'; rows: CategoryRow[] }
  | { kind: 'failed' }
  | { kind: 'denied'; denied: AccessDenied };

/**
 * 어드민 상품 등록(#29 · BE #9 E1 · F2 · PR-B) — `POST /api/v1/admin/products`. 맞춤 제작은 켜거나 항목을 더했을 때만 본문 `customOrder` 로 싣는다.
 * 이미지는 고르자마자 올리고(F1 발급 → 스토리지) 본문 `images` 에 `uploadKey` 만 싣는다(F2). 올리는 중에는 등록을 막는다.
 * 섹션 · 등록 버튼 줄의 `data-tour` 는 온보딩 투어(#228 `product-new-v2`)가 가리키는 앵커다 — 이름을 바꾸면 투어 정의도 같이 바꾼다.
 * 앵커는 카테고리를 불러온 뒤에 단다 — 불러오는 중에 투어가 뜨면 그 뒤 403 으로 폼이 권한 안내로 바뀌어도 투어가 사라진 요소를 가리킨 채 남는다.
 * **멱등 키가 없다** — 같은 본문을 두 번 보내면 상품이 둘 생긴다. 그래서 제출은 ref 로 한 번만 받고, 성공하면 곧바로 상세로 옮긴다(replace).
 * 결과를 모르는 실패는 다시 보내지 않고 목록에서 확인하게 한다. 저장 401 은 폼을 지킨다(§9 공통 규칙).
 *
 * AI 초안 적용(#360 `ProductDraftApplyFlow`)이 "상품 정보" 단계로 재사용한다 — 모두 선택 props 라 안 주면 위 동작 그대로다.
 * 값은 이 폼이 들고 있되 `onFormChange` 로 바깥에 알려 단계를 오가도 지킨다. 이미지 칸은 `imagesSection` 으로 갈아 끼우고(초안 사진이 붙는다),
 * `onValid` 가 있으면 검증을 통과한 본문을 API 로 보내지 않고 넘긴다(등록은 확인 단계가 한다).
 */
export type ProductCreateFormProps = {
  initialForm?: Form;
  /** 일반 등록 화면에서 켠다. 초안 적용 폼은 기존 HTML 입력을 사용한다. */
  richDescription?: boolean;
  /** 수동 등록 화면의 숨김 상태 제출을 확인한다. */
  confirmHidden?: boolean;
  /** 서버가 돌려준 칸 오류를 처음부터 보인다(다른 단계에서 난 등록 오류) */
  initialErrors?: FormErrors;
  onFormChange?: (form: Form) => void;
  /** 있으면 이 폼 대신 이 본문 검증 통과 본문을 넘기고 API 를 부르지 않는다 */
  onValid?: (request: ProductCreateRequest) => void;
  /** 머리(제목 · 안내)를 바꾼다 */
  header?: ReactNode;
  /** 일반 상품 등록 화면의 업무 안내 */
  guide?: ReactNode;
  /** 이미지 섹션을 바꾼다 */
  imagesSection?: ReactNode;
  /** 상품명 · 상세 설명 칸 아래에 덧붙인다(현재 값과 쓰기 함수를 받는다) */
  fieldExtras?: {
    afterName?: (field: FieldApi) => ReactNode;
    afterDescription?: (field: FieldApi) => ReactNode;
  };
  submitLabel?: string;
  /** 제출 버튼 옆 취소 링크 자리를 바꾼다 */
  cancel?: ReactNode;
};

export type FieldApi = { value: string; write: (value: string) => void };

export function ProductCreateForm({
  initialForm,
  richDescription = false,
  confirmHidden = false,
  initialErrors,
  onFormChange,
  onValid,
  header,
  guide,
  imagesSection,
  fieldExtras,
  submitLabel,
  cancel,
}: ProductCreateFormProps = {}) {
  const id = useId();
  const router = useRouter();
  const [form, setForm] = useState<Form>(() => initialForm ?? emptyProductForm());
  const [errors, setErrors] = useState<FormErrors>(initialErrors ?? {});
  const [uncertain, setUncertain] = useState(false);
  const [saving, setSaving] = useState(false);
  const [hiddenRequest, setHiddenRequest] = useState<ProductCreateRequest | null>(null);
  const [denied, setDenied] = useState<AccessDenied | null>(null);
  const [categories, setCategories] = useState<Categories>({ kind: 'loading' });
  const [categoryLoad, setCategoryLoad] = useState(0);
  const [uploading, setUploading] = useState<ReadonlySet<string>>(new Set());
  const submitting = useRef(false);
  const submitRow = useRef<HTMLDivElement>(null);
  const summaryRef = useRef<HTMLDivElement>(null);

  const errorsOf = useCallback((key: string) => errors[key] ?? [], [errors]);
  const set = (patch: Partial<Form>) => setForm((value) => ({ ...value, ...patch }));

  useEffect(() => {
    onFormChange?.(form);
  }, [form, onFormChange]);

  // 카테고리 트리(숨김 포함). 다시 읽으면 트리에 없는 고른 값을 뺀다(PRODUCT_012 뒤)
  useEffect(() => {
    let alive = true;
    apiFetch<CategoryTree>(CATEGORIES_PATH).then(
      (data) => {
        if (!alive) return;
        const rows = flattenTree(data.categories);
        setCategories({ kind: 'ok', rows });
        setForm((value) => pruneCategories(value, rows));
      },
      (cause: unknown) => {
        if (!alive) return;
        const access = accessDeniedOf(cause);
        setCategories(access ? { kind: 'denied', denied: access } : { kind: 'failed' });
      },
    );
    return () => {
      alive = false;
    };
  }, [categoryLoad]);

  const reloadCategories = () => {
    setCategories({ kind: 'loading' });
    setCategoryLoad((n) => n + 1);
  };

  /** 옵션을 바꾸면 SKU 줄 번호가 바뀐다 — 옛 번호에 붙은 서버 오류를 지운다 */
  const changeGroups = (optionGroups: OptionGroupForm[]) => {
    set({ optionGroups });
    setErrors((value) =>
      Object.fromEntries(
        Object.entries(value).filter(
          ([key]) => !key.startsWith('skus') && !key.startsWith('optionGroups'),
        ),
      ),
    );
  };

  const changeCurrency = (currency: Currency) => {
    if (currency === form.currency) return;
    setForm((value) => changeProductCurrency(value, currency));
    setErrors((value) =>
      Object.fromEntries(
        Object.entries(value)
          .filter(
            ([key]) =>
              key !== 'salePrice' &&
              key !== 'listPrice' &&
              !/^skus\.\d+\.additionalPrice$/.test(key),
          )
          .map(([key, messages]) => [
            key,
            key === 'skus'
              ? messages.filter((message) => message !== ZERO_ADDITIONAL_REQUIRED)
              : messages,
          ]),
      ),
    );
  };

  const showErrors = (next: FormErrors) => {
    setErrors(next);
    // 요약으로 포커스를 옮겨 화면 읽기 프로그램에도 알린다
    requestAnimationFrame(() => summaryRef.current?.focus());
  };

  const changeUploading = (slotId: string, busy: boolean) =>
    setUploading((value) => {
      if (value.has(slotId) === busy) return value;
      const next = new Set(value);
      if (busy) next.add(slotId);
      else next.delete(slotId);
      return next;
    });

  const submit = async () => {
    if (submitting.current || hiddenRequest || uploading.size > 0) return;
    const built = productRequest(form);
    if (!built.ok) {
      setUncertain(false);
      showErrors(built.errors);
      return;
    }
    if (handOffValid(built.request, onValid)) {
      setErrors({});
      return;
    }
    if (confirmHidden && !built.request.visible) {
      setHiddenRequest(built.request);
      return;
    }
    await createProduct(built.request);
  };

  const createProduct = async (request: ProductCreateRequest) => {
    if (submitting.current) return;
    submitting.current = true;
    setSaving(true);
    setErrors({});
    setUncertain(false);
    try {
      const created = await apiFetch<ProductCreateResponse>(CREATE_PRODUCT_PATH, {
        method: 'POST',
        json: request,
      });
      // 상세로 옮길 때까지 버튼을 막아 둔다(다시 누르면 상품이 하나 더 생긴다)
      afterProductCreated(created, router.replace);
    } catch (cause) {
      const failure = createFailure(cause);
      setSaving(false);
      if (failure.kind === 'access') {
        submitting.current = false;
        setDenied(failure.denied);
        return;
      }
      // 등록됐는지 모르는 실패는 제출을 계속 막는다 — 운영자가 목록에서 확인하고 "없었다" 를 누른 뒤에만 다시 연다
      // (멱등 키가 없어 다시 누르면 상품이 하나 더 생긴다 — 생기면 상세의 판매 중지 · 삭제로 지운다)
      if (!failure.uncertain) submitting.current = false;
      setUncertain(failure.uncertain);
      showErrors(failure.errors);
      if (failure.reloadCategories) reloadCategories();
    }
  };

  if (denied) return <AccessNotice denied={denied} />;
  if (categories.kind === 'denied') return <AccessNotice denied={categories.denied} />;

  const rows = skuRows(form);
  const summary = errorSummary(errors);
  const currencyUnit = form.currency === 'KRW' ? '원' : '달러, 센트까지';
  const categoryRows = categories.kind === 'ok' ? categories.rows : [];
  // 권한을 확인하기 전(카테고리 불러오는 중)에는 앵커를 달지 않는다 — 투어 실행기가 요소를 기다린다(다른 화면의 API 응답 뒤 앵커와 같게)
  const tourAnchor = (name: string) => (categories.kind === 'loading' ? undefined : name);

  return (
    <form
      noValidate
      onSubmit={(event) => {
        event.preventDefault();
        void submit();
      }}
      // 입력 칸의 Enter 로 제출하지 않는다 — 옵션 · 재고를 채우다 덜 된 상품이 생기고, 옵션 · SKU 는 등록 뒤 고칠 수 없다. 제출은 버튼으로만
      onKeyDown={(event) => {
        if (event.key === 'Enter' && event.target instanceof HTMLInputElement) {
          event.preventDefault();
        }
      }}
      className="flex max-w-5xl flex-col gap-8"
      aria-labelledby={header ? undefined : `${id}-title`}
      aria-label={header ? '상품 정보' : undefined}
    >
      {header ?? (
        <div className="flex flex-col gap-2">
          <Link
            href="/products"
            className="w-fit text-sm text-muted-fg underline-offset-4 hover:underline"
          >
            ← 상품 목록
          </Link>
          <h1 id={`${id}-title`} className="text-xl font-semibold">
            상품 등록
          </h1>
          <p className="text-sm text-muted-fg">
            같은 내용으로 두 번 등록하면 상품이 두 개 생깁니다.
          </p>
          <p className="text-sm text-muted-fg">
            사진과 아는 사실로 상품 문구 초안부터 받아 보려면{' '}
            <Link href="/products/drafts/new" className="text-fg underline underline-offset-4">
              AI 초안으로 시작
            </Link>
            하세요. 초안은 상품을 만들거나 공개하지 않습니다.
          </p>
          <p className="text-sm text-muted-fg">
            국내 주문을 받으려면{' '}
            <Link
              href="/shipping-policies/domestic"
              className="text-fg underline underline-offset-4"
            >
              국내 배송비 정책
            </Link>
            을 저장해야 합니다.
          </p>
        </div>
      )}

      {guide}

      <div ref={summaryRef} tabIndex={-1} className="outline-none">
        {summary.length > 0 && (
          <div role="alert" className="rounded-md bg-muted px-4 py-3 text-sm text-danger">
            <ul className="space-y-1">
              {summary.map((message) => (
                <li key={message}>{message}</li>
              ))}
            </ul>
            {uncertain && (
              <div className="mt-2 flex flex-wrap items-center gap-4">
                <Link
                  href="/products"
                  target="_blank"
                  className="inline-block text-fg underline underline-offset-4"
                >
                  상품 목록에서 확인하기(새 탭)
                </Link>
                <button
                  type="button"
                  onClick={() => {
                    submitting.current = false;
                    setUncertain(false);
                  }}
                  className="text-fg underline underline-offset-4"
                >
                  목록에 없었습니다 — 다시 등록할 수 있게 하기
                </button>
              </div>
            )}
          </div>
        )}
      </div>

      <fieldset disabled={saving} className="flex min-w-0 flex-col gap-8">
        <Section title="기본 정보" tour={tourAnchor('product-basic')}>
          <TextField
            label={`상품명 (${NAME_MAX}자 이하)`}
            value={form.name}
            onChange={(event) => set({ name: event.currentTarget.value })}
            errors={errorsOf('name')}
            required
          />
          {fieldExtras?.afterName?.({
            value: form.name,
            write: (name) => set({ name }),
          })}
          <TextField
            label={`요약 (선택, ${SUMMARY_MAX}자 이하)`}
            value={form.summary}
            onChange={(event) => set({ summary: event.currentTarget.value })}
            errors={errorsOf('summary')}
          />
          {richDescription ? (
            <ProductDescriptionEditor
              value={form.descriptionHtml}
              onChange={(descriptionHtml) => set({ descriptionHtml })}
              onImageUploadingChange={(uploading) =>
                changeUploading('description-image', uploading)
              }
              errors={errorsOf('descriptionHtml')}
              disabled={saving}
            />
          ) : (
            <DescriptionHtmlField
              value={form.descriptionHtml}
              onChange={(descriptionHtml) => set({ descriptionHtml })}
              errors={errorsOf('descriptionHtml')}
            />
          )}
          {fieldExtras?.afterDescription?.({
            value: form.descriptionHtml,
            write: (descriptionHtml) => set({ descriptionHtml }),
          })}
        </Section>

        {imagesSection ?? (
          <Section title="이미지" tour={tourAnchor('product-images')}>
            <ProductImagesField
              value={form}
              onChange={(update) => setForm((current) => ({ ...current, ...update(current) }))}
              errorsOf={errorsOf}
              disabled={saving}
              onUploadingChange={changeUploading}
              onAccessDenied={setDenied}
            />
          </Section>
        )}

        <Section title="카테고리">
          {categories.kind === 'loading' && (
            <p className="text-sm text-muted-fg">카테고리를 불러오는 중…</p>
          )}
          {categories.kind === 'failed' && (
            <div role="alert" className="flex items-center gap-4">
              <p className="text-sm text-danger">{LOAD_FAILED}</p>
              <Button variant="secondary" onClick={reloadCategories}>
                다시 불러오기
              </Button>
            </div>
          )}
          {categories.kind === 'ok' && categoryRows.length === 0 && (
            // 카테고리가 없으면 고를 칸이 없어 "대표 카테고리를 골라 주세요" 가 보일 곳이 없다 — 이 안내 아래에 붙인다(#29 시연)
            <div className="flex flex-col gap-1">
              <p
                className={
                  errorsOf('categoryId').length > 0
                    ? 'text-sm text-danger'
                    : 'text-sm text-muted-fg'
                }
              >
                상품은 카테고리가 있어야 등록할 수 있는데, 아직 카테고리가 없습니다.{' '}
                <Link href="/categories" className="text-fg underline underline-offset-4">
                  카테고리 화면
                </Link>
                에서 먼저 만들어 주세요.
              </p>
              <FieldError messages={errorsOf('categoryId')} />
            </div>
          )}
          {categories.kind === 'ok' && categoryRows.length > 0 && (
            <CategoryFields
              rows={categoryRows}
              categoryId={form.categoryId}
              categoryIds={form.categoryIds}
              onChange={set}
              errorsOf={errorsOf}
            />
          )}
        </Section>

        <Section title="판매 · 노출">
          <div className="flex flex-col gap-1">
            <label htmlFor={`${id}-status`} className="text-sm font-medium">
              판매 상태
            </label>
            <select
              id={`${id}-status`}
              value={form.saleStatus}
              onChange={(event) => set({ saleStatus: event.currentTarget.value as SaleStatusCode })}
              className={`${selectClass} w-40`}
            >
              {(Object.keys(SALE_STATUS_LABELS) as SaleStatusCode[]).map((code) => (
                <option key={code} value={code}>
                  {SALE_STATUS_LABELS[code]}
                </option>
              ))}
            </select>
            <FieldError messages={errorsOf('saleStatus')} />
          </div>
          <VisibleField
            checked={form.visible}
            onChange={(visible) => set({ visible })}
            errors={errorsOf('visible')}
            hiddenNote="끈 채로 등록하면 숨긴 상품이 되어 고객에게 보이지 않습니다."
            neutral={confirmHidden}
          />
        </Section>

        <Section title="가격" tour={tourAnchor('product-price')}>
          <div className="flex flex-col gap-1">
            <label htmlFor={`${id}-currency`} className="text-sm font-medium">
              통화
            </label>
            <select
              id={`${id}-currency`}
              value={form.currency}
              onChange={(event) => changeCurrency(event.currentTarget.value as Currency)}
              className={`${selectClass} w-32`}
            >
              {CURRENCIES.map((code) => (
                <option key={code} value={code}>
                  {code}
                </option>
              ))}
            </select>
            <p className="text-xs text-muted-fg">
              통화를 바꾸면 판매가·정가와 0 이외의 SKU 추가금이 비워집니다. 선택한 통화로 다시
              입력해 주세요.
            </p>
          </div>
          <div className="flex flex-wrap items-start gap-3">
            <TextField
              label={`판매가 (${currencyUnit})`}
              inputMode="decimal"
              value={form.salePrice}
              onChange={(event) => set({ salePrice: event.currentTarget.value })}
              errors={errorsOf('salePrice')}
              className="w-48"
              required
            />
            <TextField
              label={`정가 (선택, ${currencyUnit})`}
              inputMode="decimal"
              value={form.listPrice}
              onChange={(event) => set({ listPrice: event.currentTarget.value })}
              errors={errorsOf('listPrice')}
              className="w-48"
            />
            <TextField
              label={`1회 최대 주문 수량 (선택, 1~${MAX_QUANTITY_MAX})`}
              inputMode="numeric"
              value={form.maxQuantityPerOrder}
              onChange={(event) => set({ maxQuantityPerOrder: event.currentTarget.value })}
              errors={errorsOf('maxQuantityPerOrder')}
              className="w-56"
            />
          </div>
          <p className="text-xs text-muted-fg">
            정가는 할인 전 가격이고 판매가보다 높아야 합니다. 할인이 없으면 비워 두세요. 1회 최대
            수량을 비우면 주문 기본값이 걸립니다.
          </p>
        </Section>

        <Section title="프리오더">
          <Checkbox
            label="프리오더(예약 판매) 상품"
            checked={form.preorder}
            onChange={(event) => set({ preorder: event.currentTarget.checked })}
          />
          {form.preorder && (
            <TextField
              label="발송 예정일 (선택 — 비우면 추후 안내)"
              type="date"
              min={localToday()}
              value={form.expectedShipDate}
              onChange={(event) => set({ expectedShipDate: event.currentTarget.value })}
              errors={errorsOf('expectedShipDate')}
              className="w-64"
            />
          )}
          {!form.preorder && <FieldError messages={errorsOf('expectedShipDate')} />}
        </Section>

        <Section title="옵션" tour={tourAnchor('product-options')}>
          <OptionEditor
            groups={form.optionGroups}
            errorsOf={errorsOf}
            disabled={saving}
            onChange={changeGroups}
          />
        </Section>

        <Section title={`옵션 조합(SKU) ${rows.length}개`} tour={tourAnchor('product-skus')}>
          <SkuTable
            rows={rows}
            groups={form.optionGroups}
            currencyUnit={currencyUnit}
            errorsOf={errorsOf}
            onChange={(key, sku) =>
              setForm((value) => ({ ...value, skus: { ...value.skus, [key]: sku } }))
            }
          />
        </Section>

        <Section title="맞춤 제작 (선택)">
          <p className="text-sm text-muted-fg">
            치수처럼 주문할 때 고객이 적는 항목을 정합니다. 등록한 뒤 상품 상세에서도 고칠 수
            있습니다.
          </p>
          <CustomOrderFields
            form={form.customOrder}
            onChange={(update) =>
              setForm((value) => ({ ...value, customOrder: update(value.customOrder) }))
            }
            errorsOf={(key) => errorsOf(`customOrder.${key}`)}
            busy={saving}
            enabledLabel="맞춤 제작 상품 — 켜면 고객이 주문할 때 아래 항목을 입력합니다"
          />
        </Section>
      </fieldset>

      <div
        ref={submitRow}
        className="flex items-center gap-3"
        data-tour={tourAnchor('product-submit')}
      >
        <Button
          type="submit"
          disabled={saving || uncertain || uploading.size > 0 || categories.kind !== 'ok'}
        >
          {saving
            ? '등록 중…'
            : uploading.size > 0
              ? '이미지 올리는 중…'
              : (submitLabel ?? '상품 등록')}
        </Button>
        {cancel ?? (
          <Link
            href="/products"
            className="text-sm text-muted-fg underline-offset-4 hover:underline"
          >
            취소
          </Link>
        )}
      </div>
      {hiddenRequest && (
        <HiddenProductConfirmation
          onCancel={() => {
            setHiddenRequest(null);
            submitRow.current?.querySelector<HTMLButtonElement>('button[type="submit"]')?.focus();
          }}
          onConfirm={() => {
            setHiddenRequest(null);
            void createProduct(hiddenRequest);
          }}
        />
      )}
    </form>
  );
}

/**
 * 검증을 통과한 본문을 넘길지 — `onValid` 가 있으면 그 함수에 넘기고 true(**등록 API 를 부르지 않는다** — AI 초안 적용은 확인 단계가 등록한다),
 * 없으면 false 라 이 폼이 등록 API 를 부른다.
 */
export function handOffValid(
  request: ProductCreateRequest,
  onValid: ((request: ProductCreateRequest) => void) | undefined,
): boolean {
  if (!onValid) return false;
  onValid(request);
  return true;
}

/**
 * 등록 성공 — 시작 체크리스트(#358)의 "첫 상품 등록" 업무 상태를 서버에서 다시 읽게 하고 상세로 옮긴다.
 * 화면에서 완료로 바꾸지 않는다(완료 판정은 서버가 상품 서비스 사실로 한다).
 */
export function afterProductCreated(
  created: ProductCreateResponse,
  replace: (href: string) => void,
  tasks: Pick<OnboardingTasksStore, 'invalidate'> = onboardingTasks,
) {
  tasks.invalidate();
  replace(createdProductHref(created));
}

function Section({
  title,
  tour,
  children,
}: {
  title: string;
  /** 온보딩 투어 앵커(`data-tour`) */
  tour?: string;
  children: ReactNode;
}) {
  return (
    <section className="flex flex-col gap-4" data-tour={tour}>
      <h2 className="font-semibold">{title}</h2>
      {children}
    </section>
  );
}
