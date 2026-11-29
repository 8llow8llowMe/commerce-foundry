'use client';

import { apiFetch } from '@cf/api-client';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
  useTransition,
} from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import type { AccessDenied, FormErrors } from '@/lib/api-errors';
import { toggleConfirmed, type ApplyDraft } from '@/lib/product-draft/apply';
import {
  clearApplyToProductState,
  loadApplyToProductState,
  saveApplyToProductState,
  applyToProductStorageKey,
} from '@/lib/product-draft/apply-storage';
import {
  afterAppliedToProduct,
  APPLY_TO_PRODUCT_STEPS,
  applyToProductBodyKey,
  applyToProductHref,
  applyToProductOutcome,
  applyToProductPath,
  applyToProductView,
  dangerMessages,
  editText,
  infoMessage,
  initialApplyToProductState,
  messagesAfterMove,
  pickTarget,
  toApplyTarget,
  type ApplyTarget,
  type ApplyToProductMessage,
  type ApplyToProductState,
  type ApplyToProductStep,
} from '@/lib/product-draft/apply-to-product';
import {
  APPLY_TO_PRODUCT_GONE,
  APPLY_TO_PRODUCT_RELOAD_FAILED,
  APPLY_TO_PRODUCT_RELOADED,
  applyToProductFailure,
  productReloadFailure,
} from '@/lib/product-draft/errors';
import { productDraftHref } from '@/lib/product-draft/form';
import { adminProductPath, type AdminProductDetail } from '@/lib/product/detail';
import { productSectionHref } from '@/lib/product/section';
import { VERSION_MISSING, type ProductHeaderUpdateResponse } from '@/lib/product/update';
import {
  ApplyToProductConfirmStep,
  ApplyToProductReviewStep,
  ApplyToProductStepList,
} from './ProductDraftApplyToProductSteps';

const storageOf = (): Storage | null => {
  try {
    return window.sessionStorage;
  } catch {
    return null;
  }
};
const noopSubscribe = () => () => undefined;
const readSaved = (draftId: string): string | null => {
  try {
    return window.sessionStorage.getItem(applyToProductStorageKey(draftId));
  } catch {
    return null;
  }
};

/**
 * AI 초안을 기존 상품에 적용(#360 PR2 · BE #797) — ① 상품 고르기(앞 화면) → ② 검토 → ③ 확인 → `POST .../{draftId}/apply-to-product`.
 * - 페이지가 `applyToProductFlowKey`(초안 · 회차 · 상품)로 마운트한다 — 회차 · 고른 상품이 바뀌면 새로 시작한다.
 * - 처음 값은 지금 상품 값이다. AI 제안은 "제안 쓰기"(`SuggestionWrite`)로만 들어가고 값이 있으면 확인 없이 덮어쓰지 않는다.
 * - **운영자가 바꾼 칸만 지킨다** — 손대지 않은 칸은 언제나 지금 대상 상품 값이라(`textFormFor`) 409 뒤 다시 읽기 · `router.refresh` ·
 *   저장한 입력 복원으로 대상이 바뀌면 새 상품 값을 따른다. 바꾼 칸이 상품 쪽에서도 바뀌었으면 확인 단계 비교 행에 알린다(`changedElsewhere`).
 * - 입력은 이 탭 sessionStorage 에 초안마다 한 키(`cf.productdraft.applyToProduct.{draftId}`)로 남긴다(바꾼 칸만). 회차 · 고른 상품이 다르면 버린다.
 * - 409 `PRODUCT_010` 이면 상품 상세를 다시 읽어 버전 · 비교를 새로 고친다. 다시 읽은 대상이 서버 페이지의 대상보다 오래되면 쓰지 않는다(`pickTarget`).
 * - 같은 본문 재시도는 상품을 다시 바꾸지 않으므로 결과 모름이면 "같은 내용으로 다시 적용" 이고, 그동안 "이전" · "다른 상품 고르기" 를 막는다.
 */
export function ProductDraftApplyToProductFlow({
  draft,
  categoryName,
  target: loadedTarget,
}: {
  draft: ApplyDraft;
  categoryName: string | null;
  target: ApplyTarget;
}) {
  const router = useRouter();
  const productId = loadedTarget.productId;
  const saved = useSyncExternalStore(
    noopSubscribe,
    () => readSaved(draft.draftId),
    () => null,
  );
  const restored = useMemo(
    () => loadApplyToProductState({ getItem: () => saved }, draft, productId),
    [saved, draft, productId],
  );
  // 복원한 바꾼 칸의 기준값은 이 화면을 연 때의 상품 값이다 — refresh 로 대상이 바뀌어도 기준값은 그대로 둔다
  const [openedTarget] = useState(loadedTarget);
  const base = useMemo(
    () => initialApplyToProductState(openedTarget, restored),
    [openedTarget, restored],
  );
  const [edits, setEdits] = useState<ApplyToProductState | null>(null);
  const state = edits ?? base;
  const update = useCallback(
    (change: (current: ApplyToProductState) => ApplyToProductState) =>
      setEdits((current) => {
        const from = current ?? base;
        const next = change(from);
        return next === from ? current : next;
      }),
    [base],
  );
  const [reloaded, setReloaded] = useState<ApplyTarget | null>(null);
  const target = pickTarget(loadedTarget, reloaded);
  const [reviewErrs, setReviewErrs] = useState<FormErrors>({});
  const [messages, setMessages] = useState<ApplyToProductMessage[]>([]);
  const [saving, setSaving] = useState(false);
  const [reload, setReload] = useState<'idle' | 'reloading' | 'failed'>('idle');
  const [uncertainKey, setUncertainKey] = useState<string | null>(null);
  const [gone, setGone] = useState<'draft' | 'product' | null>(null);
  const [denied, setDenied] = useState<AccessDenied | null>(null);
  const [, startRefresh] = useTransition();
  const submitting = useRef(false);
  const focusOnStep = useRef(false);
  const headingRef = useRef<HTMLHeadingElement>(null);

  const clearStored = useCallback(() => {
    const storage = storageOf();
    if (storage) clearApplyToProductState(storage, draft.draftId);
  }, [draft.draftId]);

  // 바꾼 입력만 이 탭에 남긴다(바꾼 칸 · 단계 · 확인 코드 — 상품 값은 담지 않는다)
  useEffect(() => {
    const storage = storageOf();
    if (edits !== null && storage !== null) {
      saveApplyToProductState(storage, draft, productId, edits);
    }
  }, [edits, draft, productId]);

  // 저장한 값을 쓸 수 없으면(옛 회차 · 다른 상품 · 깨진 값) 키를 지운다
  useEffect(() => {
    if (saved !== null && restored === null) clearStored();
  }, [saved, restored, clearStored]);

  const { built, form, step, rows, uncertain, locked } = applyToProductView({
    draft,
    target,
    state,
    uncertainKey,
    saving,
  });

  const goTo = (next: ApplyToProductStep) => {
    focusOnStep.current = true;
    setMessages((current) => messagesAfterMove(current, uncertain));
    update((value) => (value.step === next ? value : { ...value, step: next }));
  };

  useEffect(() => {
    if (!focusOnStep.current) return;
    focusOnStep.current = false;
    headingRef.current?.focus();
  }, [step]);

  const reloadProduct = async () => {
    setReload('reloading');
    try {
      const latest = await apiFetch<AdminProductDetail>(adminProductPath(productId));
      const next = toApplyTarget(latest);
      if (next === null) {
        // 버전 없는 상품은 이 화면에서 적용할 수 없다 — 404 와 같이 보존한 입력을 지운다
        setGone('product');
        setMessages(dangerMessages([VERSION_MISSING]));
        clearStored();
      } else {
        setReloaded(next);
        setMessages(infoMessage(APPLY_TO_PRODUCT_RELOADED));
      }
      setReload('idle');
    } catch (cause) {
      const failure = productReloadFailure(cause);
      if (failure === 'forbidden') {
        setDenied('forbidden');
      } else if (failure === 'gone') {
        setGone('product');
        setMessages(dangerMessages([APPLY_TO_PRODUCT_GONE]));
        clearStored();
        setReload('idle');
      } else {
        setMessages(dangerMessages([APPLY_TO_PRODUCT_RELOAD_FAILED]));
        setReload('failed');
      }
    }
  };

  const submit = async () => {
    if (submitting.current || reload === 'reloading') return;
    if (!built.ok) {
      setReviewErrs(built.errors);
      goTo('review');
      return;
    }
    const bodyKey = applyToProductBodyKey(built);
    submitting.current = true;
    setSaving(true);
    setMessages([]);
    try {
      const path = applyToProductPath(draft.draftId);
      const result = await apiFetch<ProductHeaderUpdateResponse>(path, {
        method: 'POST',
        json: built.body,
      });
      // 상세로 옮길 때까지 버튼을 막아 둔다
      afterAppliedToProduct(result, { clear: clearStored, replace: router.replace });
    } catch (cause) {
      const failure = applyToProductFailure(cause);
      submitting.current = false;
      setSaving(false);
      if (failure.kind === 'access') {
        setDenied(failure.denied);
        return;
      }
      const outcome = applyToProductOutcome(failure);
      setReviewErrs(outcome.reviewErrors);
      setUncertainKey(outcome.uncertain ? bodyKey : null);
      setGone(outcome.gone);
      if (outcome.clearStorage) clearStored();
      if (outcome.step !== 'confirm') goTo(outcome.step);
      // 검토 단계로 돌아가면 문구는 그 단계의 칸 · 폼 오류로 보인다 — 확인 단계에는 남기지 않는다
      setMessages(outcome.step === 'review' ? [] : dangerMessages(outcome.messages));
      if (outcome.refresh) startRefresh(() => router.refresh());
      if (outcome.reload) void reloadProduct();
    }
  };

  if (denied) return <AccessNotice denied={denied} />;

  const index = APPLY_TO_PRODUCT_STEPS.findIndex((item) => item.step === step);
  const pickHref = applyToProductHref(draft.draftId);

  return (
    <div className="flex max-w-5xl flex-col gap-6">
      <div className="flex flex-col gap-2">
        <Link
          href={productDraftHref(draft.draftId)}
          className="w-fit text-sm text-muted-fg underline-offset-4 hover:underline"
        >
          ← AI 상품 초안
        </Link>
        <h1 className="text-xl font-semibold">AI 초안을 기존 상품에 적용</h1>
        <ApplyToProductStepList current={step} />
        <p className="flex flex-wrap items-center gap-x-3 gap-y-1 text-sm">
          <span>
            적용할 상품: <span className="font-medium">{target.name}</span>
          </span>
          {!locked && (
            <Link href={pickHref} className="text-muted-fg underline underline-offset-4">
              다른 상품 고르기
            </Link>
          )}
        </p>
      </div>

      <h2 ref={headingRef} tabIndex={-1} className="text-lg font-semibold outline-none">
        {index + 1}. {APPLY_TO_PRODUCT_STEPS[index]?.title}
      </h2>

      {step === 'review' && (
        <ApplyToProductReviewStep
          draft={draft}
          categoryName={categoryName}
          form={form}
          confirmed={state.confirmed}
          errors={reviewErrs}
          onFormChange={(patch) => {
            update((prev) => editText(prev, target, patch));
            setReviewErrs((prev) => {
              const next = { ...prev };
              for (const key of Object.keys(patch)) delete next[key];
              return next;
            });
          }}
          onConfirmedChange={(code, checked) => {
            update((prev) => ({
              ...prev,
              confirmed: toggleConfirmed(prev.confirmed, code, checked),
            }));
            setReviewErrs((prev) => ({ ...prev, confirmed: [] }));
          }}
          onNext={() => {
            if (built.ok) {
              setReviewErrs({});
              goTo('confirm');
            } else {
              setReviewErrs(built.errors);
            }
          }}
        />
      )}

      {step === 'confirm' && (
        <ApplyToProductConfirmStep
          rows={rows}
          messages={messages}
          saving={saving}
          reloading={reload === 'reloading'}
          reloadFailed={reload === 'failed'}
          uncertain={uncertain}
          gone={gone}
          draftHref={productDraftHref(draft.draftId)}
          pickHref={pickHref}
          imagesHref={productSectionHref(productId, 'images')}
          onBack={() => goTo('review')}
          onSubmit={() => void submit()}
          onReload={() => void reloadProduct()}
        />
      )}
    </div>
  );
}
