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
import { afterProductCreated } from '@/components/product/ProductCreateForm';
import type { AccessDenied, FormErrors } from '@/lib/api-errors';
import type { OnboardingTasksStore } from '@/lib/onboarding/tasks-store';
import {
  APPLY_STEPS,
  applyBody,
  applyBodyKey,
  applyOutcome,
  applyPath,
  confirmSummary,
  initialApplyState,
  reviewErrors,
  stillUncertain,
  toggleConfirmed,
  type ApplyDraft,
  type ApplyState,
  type ApplyStep,
} from '@/lib/product-draft/apply';
import {
  applyStorageKey,
  clearApplyState,
  editsFor,
  loadApplyState,
  saveEdits,
  type ApplyEdits,
} from '@/lib/product-draft/apply-storage';
import { applyFailure } from '@/lib/product-draft/errors';
import { productDraftHref } from '@/lib/product-draft/form';
import type { ProductCreateResponse } from '@/lib/product/create';
import { ConfirmStep, ProductInfoStep, ReviewStep } from './ProductDraftApplySteps';

const storageOf = (): Storage | null => {
  try {
    return window.sessionStorage;
  } catch {
    return null;
  }
};
const noopSubscribe = () => () => undefined;
/** 이 초안에 저장된 입력의 원문(없거나 저장소를 못 쓰면 null) — 문자열이라 같은 값이면 같은 스냅숏이다 */
const readSaved = (draftId: string): string | null => {
  try {
    return window.sessionStorage.getItem(applyStorageKey(draftId));
  } catch {
    return null;
  }
};

/**
 * 등록 성공 — 보존한 입력을 먼저 지우고 상품 등록과 같은 성공 처리(시작 체크리스트 다시 읽기 → 상세로 replace)를 한다.
 * 상세로 옮길 때까지 버튼은 막힌 채다(`submitting` ref 를 풀지 않는다).
 */
export function afterApplied(
  created: ProductCreateResponse,
  deps: {
    clear: () => void;
    replace: (href: string) => void;
    tasks?: Pick<OnboardingTasksStore, 'invalidate'>;
  },
) {
  deps.clear();
  if (deps.tasks) afterProductCreated(created, deps.replace, deps.tasks);
  else afterProductCreated(created, deps.replace);
}

/**
 * AI 초안으로 상품 등록(#360 PR1 · BE #359 C2) — ① 검토 → ② 상품 정보 → ③ 확인 → `POST .../{draftId}/apply`.
 * - 입력은 이 컴포넌트의 상태로 들고 단계를 오가도 지킨다. 이 탭 sessionStorage 에도 초안마다 남겨 새로고침 · 다시 열기에서 이어 간다(`apply-storage.ts`).
 * - 페이지가 `applyFlowKey`(초안 · 회차)로 마운트한다 — 다른 탭에서 다시 만들어 회차가 바뀌면 새로 시작한다. 바꾼 상태도 회차와 함께 들고(`ApplyEdits`) 다른 회차 값은 쓰지도 저장하지도 않는다.
 * - ② 는 상품 등록 폼(`ProductCreateForm`)을 그대로 쓴다. 이미지 칸은 "초안 사진이 그대로 붙습니다" 로 바꿨고, 검증을 통과한 본문은 API 로 보내지 않고 ③ 으로 넘긴다.
 * - AI 제안은 운영자가 "제안 쓰기" 를 눌러야 들어가고 값이 있으면 확인 없이 덮어쓰지 않는다(`SuggestionWrite`).
 * - 등록은 같은 본문 재시도가 같은 상품이라(서버 요청 hash) 결과를 몰라도 "같은 내용으로 다시 등록" 이 안전하다. 그래서 결과 모름 중에는 ③ 의 "이전" 을 막고,
 *   안내는 본문이 바뀌었을 때만 거둔다(`stillUncertain`). 보내는 중 중복 클릭은 ref 로 막는다.
 * - 운영자가 단계를 옮기면 단계 제목으로 포커스를 옮긴다. 처음 그릴 때 · 저장한 입력 복원으로 단계가 바뀔 때는 옮기지 않는다.
 */
export function ProductDraftApplyFlow({
  draft,
  categoryName,
}: {
  draft: ApplyDraft;
  categoryName: string | null;
}) {
  const router = useRouter();
  // 저장한 입력은 외부 저장소 값이다 — 서버 렌더 · 첫 하이드레이션은 저장 없음(null)으로 같게 그리고, 붙은 뒤 읽은 값으로 다시 그린다
  const saved = useSyncExternalStore(
    noopSubscribe,
    () => readSaved(draft.draftId),
    () => null,
  );
  const restored = useMemo(() => loadApplyState({ getItem: () => saved }, draft), [saved, draft]);
  const base = useMemo(() => restored ?? initialApplyState(draft), [restored, draft]);
  // 운영자가 이 화면에서 바꾼 상태(바꾼 회차와 함께). 바꾸기 전 · 다른 회차 값이면 저장한 입력(없으면 처음 상태)이다
  const [edits, setEdits] = useState<ApplyEdits | null>(null);
  const state = editsFor(edits, draft.generationNo) ?? base;
  const update = useCallback(
    (change: (current: ApplyState) => ApplyState) =>
      setEdits((current) => {
        const from = editsFor(current, draft.generationNo) ?? base;
        const next = change(from);
        return next === from ? current : { generationNo: draft.generationNo, state: next };
      }),
    [base, draft.generationNo],
  );
  const [reviewErrs, setReviewErrs] = useState<FormErrors>({});
  const [productErrs, setProductErrs] = useState<FormErrors>({});
  const [messages, setMessages] = useState<string[]>([]);
  const [saving, setSaving] = useState(false);
  /** 결과를 몰랐던 본문(`applyBodyKey`). 지금 본문과 같을 때만 결과 모름이다 */
  const [uncertainKey, setUncertainKey] = useState<string | null>(null);
  const [gone, setGone] = useState(false);
  const [denied, setDenied] = useState<AccessDenied | null>(null);
  const [, startRefresh] = useTransition();
  const submitting = useRef(false);
  /** 운영자가 단계를 옮겼다 — 다음 단계 변화에서 제목으로 포커스를 옮긴다 */
  const focusOnStep = useRef(false);
  const headingRef = useRef<HTMLHeadingElement>(null);

  const clearStored = useCallback(() => {
    const storage = storageOf();
    if (storage) clearApplyState(storage, draft.draftId);
  }, [draft.draftId]);

  // 바꾼 입력만 이 탭에 남긴다(바꾸기 전에는 저장한 값을 그대로 둔다). 다른 회차에서 바꾼 값은 쓰지 않는다
  useEffect(() => {
    saveEdits(storageOf(), draft, edits);
  }, [edits, draft]);

  // 저장한 값을 쓸 수 없으면(옛 회차 · 옛 폼 모양 · 깨진 값) 키를 지운다
  useEffect(() => {
    if (saved !== null && restored === null) clearStored();
  }, [saved, restored, clearStored]);

  const onFormChange = useCallback(
    (form: ApplyState['form']) =>
      update((value) => (value.form === form ? value : { ...value, form })),
    [update],
  );
  const goTo = (next: ApplyStep) => {
    focusOnStep.current = true;
    update((value) => (value.step === next ? value : { ...value, step: next }));
  };

  // 저장한 값이 지금은 본문이 될 수 없으면(옛 입력) 틀린 단계로 돌아간다
  const built = applyBody(draft, state);
  const step: ApplyStep = state.step === 'confirm' && !built.ok ? built.step : state.step;
  const summary = built.ok ? confirmSummary(draft, built.body) : null;
  const uncertain = stillUncertain(uncertainKey, built);

  // 실제로 그리는 단계가 바뀌면 단계 제목으로 포커스 — 운영자가 옮긴 때만(복원 · 첫 렌더는 옮기지 않는다)
  useEffect(() => {
    if (!focusOnStep.current) return;
    focusOnStep.current = false;
    headingRef.current?.focus();
  }, [step]);

  const submit = async () => {
    if (submitting.current) return;
    if (!built.ok) {
      if (built.step === 'review') setReviewErrs(built.errors);
      else setProductErrs(built.errors);
      goTo(built.step);
      return;
    }
    const bodyKey = applyBodyKey(built);
    submitting.current = true;
    setSaving(true);
    setMessages([]);
    try {
      const created = await apiFetch<ProductCreateResponse>(applyPath(draft.draftId), {
        method: 'POST',
        json: built.body,
      });
      // 상세로 옮길 때까지 버튼을 막아 둔다
      afterApplied(created, { clear: clearStored, replace: router.replace });
    } catch (cause) {
      const failure = applyFailure(cause);
      submitting.current = false;
      setSaving(false);
      if (failure.kind === 'access') {
        setDenied(failure.denied);
        return;
      }
      const outcome = applyOutcome(failure);
      setReviewErrs(outcome.reviewErrors);
      setProductErrs(outcome.productErrors);
      setMessages(outcome.messages);
      setUncertainKey(outcome.uncertain ? bodyKey : null);
      setGone(outcome.gone);
      if (outcome.clearStorage) clearStored();
      if (outcome.step !== 'confirm') goTo(outcome.step);
      if (outcome.refresh) startRefresh(() => router.refresh());
    }
  };

  if (denied) return <AccessNotice denied={denied} />;

  const index = APPLY_STEPS.findIndex((item) => item.step === step);
  const current = APPLY_STEPS[index];

  return (
    <div className="flex max-w-5xl flex-col gap-6">
      <div className="flex flex-col gap-2">
        <Link
          href={productDraftHref(draft.draftId)}
          className="w-fit text-sm text-muted-fg underline-offset-4 hover:underline"
        >
          ← AI 상품 초안
        </Link>
        <h1 className="text-xl font-semibold">AI 초안으로 상품 등록</h1>
        <ol className="flex flex-wrap gap-x-4 gap-y-1 text-sm" aria-label="진행 단계">
          {APPLY_STEPS.map((item, position) => (
            <li
              key={item.step}
              aria-current={item.step === step ? 'step' : undefined}
              className={item.step === step ? 'font-semibold text-fg' : 'text-muted-fg'}
            >
              {position + 1}. {item.title}
            </li>
          ))}
        </ol>
      </div>

      <h2 ref={headingRef} tabIndex={-1} className="text-lg font-semibold outline-none">
        {index + 1}. {current?.title}
      </h2>

      {step === 'review' && (
        <ReviewStep
          draft={draft}
          categoryName={categoryName}
          altTexts={state.altTexts}
          confirmed={state.confirmed}
          errors={reviewErrs}
          onAltChange={(position, value) => {
            update((prev) => ({
              ...prev,
              altTexts: prev.altTexts.map((text, i) => (i === position ? value : text)),
            }));
            setReviewErrs((prev) => ({ ...prev, [`altTexts.${position}`]: [] }));
          }}
          onConfirmedChange={(code, checked) => {
            update((prev) => ({
              ...prev,
              confirmed: toggleConfirmed(prev.confirmed, code, checked),
            }));
            setReviewErrs((prev) => ({ ...prev, confirmed: [] }));
          }}
          onNext={() => {
            const errors = reviewErrors(draft, state);
            setReviewErrs(errors);
            if (Object.keys(errors).length === 0) goTo('product');
          }}
        />
      )}

      {step === 'product' && (
        <ProductInfoStep
          draft={draft}
          form={state.form}
          errors={productErrs}
          onFormChange={onFormChange}
          onBack={() => goTo('review')}
          onValid={() => {
            setProductErrs({});
            setMessages([]);
            goTo('confirm');
          }}
        />
      )}

      {step === 'confirm' && (
        <ConfirmStep
          summary={summary}
          messages={messages}
          saving={saving}
          uncertain={uncertain}
          gone={gone}
          detailHref={productDraftHref(draft.draftId)}
          onBack={() => goTo('product')}
          onSubmit={() => void submit()}
        />
      )}
    </div>
  );
}
