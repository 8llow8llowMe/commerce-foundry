'use client';

import { apiFetch } from '@cf/api-client';
import { Button, FieldError, TextField } from '@cf/ui';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useId, useRef, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { LOAD_FAILED, type FormErrors } from '@/lib/api-errors';
import {
  NAME_MAX,
  SALE_STATUS_LABELS,
  SUMMARY_MAX,
  type SaleStatusCode,
} from '@/lib/product/create';
import { errorSummary } from '@/lib/product/create-errors';
import { productDeletedHref } from '@/lib/product/delete';
import type { AdminProductDetail } from '@/lib/product/detail';
import { reloadProductHeaderEdit } from '@/lib/product/load-header-edit';
import {
  headerFormOf,
  headerRequest,
  productHeaderPath,
  sameHeader,
  updatedProductHref,
  updateFailure,
  VERSION_MISSING,
  type ProductHeaderForm as Form,
  type ProductHeaderUpdateResponse,
} from '@/lib/product/update';
import { ProductDescriptionEditor } from './ProductDescriptionEditor';
import { VisibleField } from './VisibleField';

/**
 * 어드민 상품 기본 정보 수정(#29 · BE #9 후속) — `PUT .../products/{productId}/header`.
 * 상세에서 읽은 `version` 을 되돌려 보낸다. 충돌(409) · 결과 모름은 폼을 지키고 "최신 내용 불러오기" 를 낸다 —
 * 누르면 상세를 다시 읽어 폼과 버전을 바꾼다(입력은 최신 값으로 바뀐다). 자동으로 다시 보내지 않는다.
 * 저장하면 상세로 옮기고, 상세 설명을 정리해 저장했으면 상세가 한 번 알린다(`?sanitized=1`).
 * 구역 · 저장 줄의 `data-tour` 는 온보딩 투어(#228 `product-edit-v1`)가 가리키는 앵커다 — 이름을 바꾸면 투어 정의도 같이 바꾼다.
 */
export function ProductHeaderEditForm({
  product,
  initialDescriptionHtml,
}: {
  product: AdminProductDetail;
  initialDescriptionHtml: string;
}) {
  const id = useId();
  const router = useRouter();
  const [descriptionSource, setDescriptionSource] = useState({
    html: initialDescriptionHtml,
    revision: 0,
    product,
  });
  const base = descriptionSource.product;
  const [form, setForm] = useState<Form>(() => headerFormOf(product));
  const [errors, setErrors] = useState<FormErrors>({});
  const [reload, setReload] = useState(false);
  const [busy, setBusy] = useState<'saving' | 'reloading' | null>(null);
  const [forbidden, setForbidden] = useState(false);
  const [descriptionUploading, setDescriptionUploading] = useState(false);
  const submitting = useRef(false);
  const summaryRef = useRef<HTMLDivElement>(null);

  const errorsOf = (key: string) => errors[key] ?? [];
  const set = (patch: Partial<Form>) => setForm((value) => ({ ...value, ...patch }));
  const unchanged = sameHeader(form, headerFormOf(base));
  const detailHref = `/products/${base.productId}`;

  const showErrors = (next: FormErrors, offerReload = false) => {
    setErrors(next);
    setReload(offerReload);
    requestAnimationFrame(() => summaryRef.current?.focus());
  };

  const submit = async () => {
    if (submitting.current || descriptionUploading) return;
    if (base.version === null) {
      showErrors({ form: [VERSION_MISSING] });
      return;
    }
    const built = headerRequest(form, base.version, base.nameEn);
    if (!built.ok) {
      showErrors(built.errors);
      return;
    }
    submitting.current = true;
    setBusy('saving');
    setErrors({});
    setReload(false);
    try {
      const saved = await apiFetch<ProductHeaderUpdateResponse>(productHeaderPath(base.productId), {
        method: 'PUT',
        json: built.request,
      });
      // 상세로 옮길 때까지 버튼을 막아 둔다
      router.replace(updatedProductHref(saved));
    } catch (cause) {
      submitting.current = false;
      setBusy(null);
      const failure = updateFailure(cause);
      if (failure.kind === 'forbidden') setForbidden(true);
      else if (failure.kind === 'gone') router.replace(productDeletedHref('gone'));
      else showErrors(failure.errors, failure.reload);
    }
  };

  const reloadLatest = async () => {
    setBusy('reloading');
    try {
      const latest = await reloadProductHeaderEdit(base.productId);
      if (latest.kind === 'ok') {
        setDescriptionSource(({ revision }) => ({
          html: latest.initialDescriptionHtml,
          revision: revision + 1,
          product: latest.product,
        }));
        setForm(headerFormOf(latest.product));
        setErrors({});
        setReload(false);
      } else if (latest.kind === 'forbidden') {
        setForbidden(true);
      } else if (latest.kind === 'gone') {
        router.replace(productDeletedHref('gone'));
      } else {
        showErrors({ form: [LOAD_FAILED] }, true);
      }
    } catch {
      showErrors({ form: [LOAD_FAILED] }, true);
    } finally {
      setBusy(null);
    }
  };

  if (forbidden) return <AccessNotice denied="forbidden" />;

  const summary = errorSummary(errors);

  return (
    <form
      noValidate
      onSubmit={(event) => {
        event.preventDefault();
        void submit();
      }}
      className="flex max-w-3xl flex-col gap-8"
      aria-labelledby={`${id}-title`}
    >
      <div className="flex flex-col gap-2">
        <Link
          href={detailHref}
          className="w-fit text-sm text-muted-fg underline-offset-4 hover:underline"
        >
          ← 상품 상세
        </Link>
        <h1 id={`${id}-title`} className="text-xl font-semibold">
          기본 정보 수정
        </h1>
        <p className="text-sm text-muted-fg">
          상품명 · 요약 · 상세 설명 · 판매 상태 · 노출을 바꿉니다. 카테고리 · 가격 · 옵션 · SKU ·
          이미지 · 맞춤 제작은 상품 상세의 구역별 수정에서 바꿉니다.
        </p>
      </div>

      <div ref={summaryRef} tabIndex={-1} className="outline-none">
        {summary.length > 0 && (
          <div role="alert" className="rounded-md bg-muted px-4 py-3 text-sm text-danger">
            <ul className="space-y-1">
              {summary.map((message) => (
                <li key={message}>{message}</li>
              ))}
            </ul>
            {reload && (
              <button
                type="button"
                disabled={busy !== null || descriptionUploading}
                onClick={() => void reloadLatest()}
                className="mt-2 text-fg underline underline-offset-4 disabled:opacity-50"
              >
                {busy === 'reloading' ? '불러오는 중…' : '최신 내용 불러오기'}
              </button>
            )}
          </div>
        )}
      </div>

      <fieldset disabled={busy !== null} className="flex min-w-0 flex-col gap-6">
        <div className="flex flex-col gap-6" data-tour="product-edit-text">
          <div className="grid min-w-0 gap-6 sm:grid-cols-2">
            <TextField
              label={`상품명 (${NAME_MAX}자 이하)`}
              value={form.name}
              onChange={(event) => set({ name: event.currentTarget.value })}
              errors={errorsOf('name')}
              required
            />
            <div className="flex min-w-0 flex-col gap-1">
              <TextField
                label={`영문 상품명 (선택, ${NAME_MAX}자 이하)`}
                value={form.nameEn}
                onChange={(event) => set({ nameEn: event.currentTarget.value })}
                errors={errorsOf('nameEn')}
                aria-describedby={`${id}-name-en-help`}
                lang="en"
              />
              <p id={`${id}-name-en-help`} className="text-sm text-muted-fg">
                비워두면 영문 스토어에도 기본 상품명이 표시됩니다.
              </p>
            </div>
          </div>
          <TextField
            label={`요약 (선택, ${SUMMARY_MAX}자 이하)`}
            value={form.summary}
            onChange={(event) => set({ summary: event.currentTarget.value })}
            errors={errorsOf('summary')}
          />
          <ProductDescriptionEditor
            key={descriptionSource.revision}
            initialHtml={descriptionSource.html}
            value={form.descriptionHtml}
            onChange={(descriptionHtml) => set({ descriptionHtml })}
            onImageUploadingChange={setDescriptionUploading}
            errors={errorsOf('descriptionHtml')}
            disabled={busy !== null}
          />
        </div>
        <div className="flex flex-col gap-6" data-tour="product-edit-status">
          <div className="flex flex-col gap-1">
            <label htmlFor={`${id}-status`} className="text-sm font-medium">
              판매 상태
            </label>
            <select
              id={`${id}-status`}
              value={form.saleStatus}
              onChange={(event) => set({ saleStatus: event.currentTarget.value as SaleStatusCode })}
              className="h-10 w-40 rounded-md border border-border bg-bg px-3"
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
            hiddenNote="판매만 잠시 멈추려면 이 칸을 끄고 저장합니다."
          />
        </div>
      </fieldset>

      <div className="flex items-center gap-3" data-tour="product-edit-save">
        <Button type="submit" disabled={busy !== null || descriptionUploading || unchanged}>
          {busy === 'saving' ? '저장 중…' : descriptionUploading ? '이미지 올리는 중…' : '저장'}
        </Button>
        <Link
          href={detailHref}
          className="text-sm text-muted-fg underline-offset-4 hover:underline"
        >
          취소
        </Link>
        {unchanged && busy === null && (
          <span className="text-sm text-muted-fg">바뀐 내용이 없습니다.</span>
        )}
      </div>
    </form>
  );
}
