import { Button, FieldError, TextField } from '@cf/ui';
import Link from 'next/link';
import { DescriptionHtmlField } from '@/components/product/DescriptionHtmlField';
import type { FormErrors } from '@/lib/api-errors';
import { allConfirmed, descriptionHtmlOf, type ApplyDraft } from '@/lib/product-draft/apply';
import {
  ALT_TEXT_NOTE,
  APPLY_TO_PRODUCT_STEPS,
  CHANGED_ELSEWHERE,
  NOTHING_CHANGES,
  TRIMMED_ONLY,
  UNCHANGED_ITEMS,
  type ApplyTextForm,
  type ApplyToProductMessage,
  type ApplyToProductStep,
  type CompareRow,
} from '@/lib/product-draft/apply-to-product';
import { NAME_MAX, SUMMARY_MAX } from '@/lib/product/create';
import {
  AiSuggestionBlock,
  Block,
  ConfirmFactsBlock,
  OperatorFactsBlock,
} from './ProductDraftApplySteps';
import { SuggestionWrite } from './SuggestionWrite';

// AI 초안을 기존 상품에 적용하는 흐름의 단계 화면(#360 PR2). 상태는 `ProductDraftApplyToProductFlow` 가 들고,
// 여기는 값과 핸들러를 받아 그린다(정적 렌더로 시험한다). 운영자 사실 · AI 제안 · 확인할 사실 묶음은 새 상품 적용과 같은 컴포넌트다.

/** 진행 단계 — 실제 순서라 번호를 쓴다. 상품 고르기 화면(서버 페이지)과 흐름이 같이 쓴다 */
export function ApplyToProductStepList({ current }: { current: ApplyToProductStep | 'pick' }) {
  return (
    <ol className="flex flex-wrap gap-x-4 gap-y-1 text-sm" aria-label="진행 단계">
      {APPLY_TO_PRODUCT_STEPS.map((item, position) => (
        <li
          key={item.step}
          aria-current={item.step === current ? 'step' : undefined}
          className={item.step === current ? 'font-semibold text-fg' : 'text-muted-fg'}
        >
          {position + 1}. {item.title}
        </li>
      ))}
    </ol>
  );
}

// ---------- ② 검토 ----------

export function ApplyToProductReviewStep({
  draft,
  categoryName,
  form,
  confirmed,
  errors,
  onFormChange,
  onConfirmedChange,
  onNext,
}: {
  draft: ApplyDraft;
  categoryName: string | null;
  form: ApplyTextForm;
  confirmed: readonly string[];
  errors: FormErrors;
  onFormChange: (patch: Partial<ApplyTextForm>) => void;
  onConfirmedChange: (code: string, checked: boolean) => void;
  onNext: () => void;
}) {
  const suggestion = draft.result?.suggestion;
  const ready = allConfirmed(draft, confirmed);
  return (
    <div className="flex flex-col gap-6">
      <OperatorFactsBlock draft={draft} categoryName={categoryName} />

      <AiSuggestionBlock
        draft={draft}
        note={
          <>
            상품명 · 상세 설명은 아래에서 &quot;제안 쓰기&quot; 를 눌러야 들어갑니다. 요약은 AI
            제안이 없어 직접 씁니다. 검색 태그 · 검색 노출 제목 · 검색 노출 설명은 상품에 저장되지
            않아 참고용입니다. 사진 대체 텍스트 제안은 기존 상품에 옮기지 않습니다.
          </>
        }
      />

      <ConfirmFactsBlock
        draft={draft}
        confirmed={confirmed}
        errors={errors}
        onConfirmedChange={onConfirmedChange}
      />

      <Block tone="operator" title="상품에 쓸 문구 (국문)" badge="지금 상품 값에서 시작">
        <p className="text-xs text-muted-fg">
          처음 값은 지금 상품에 저장된 값입니다. AI 제안은 &quot;제안 쓰기&quot; 를 눌러야 들어가고,
          칸에 값이 있으면 바꿀지 한 번 더 묻습니다.
        </p>
        <TextField
          label={`상품명 (${NAME_MAX}자 이하)`}
          value={form.name}
          onChange={(event) => onFormChange({ name: event.currentTarget.value })}
          errors={errors.name ?? []}
          required
        />
        <SuggestionWrite
          label="상품명"
          text={suggestion?.name ?? null}
          value={suggestion?.name ?? ''}
          current={form.name}
          onWrite={(name) => onFormChange({ name })}
        />
        <TextField
          label={`요약 (선택, ${SUMMARY_MAX}자 이하)`}
          value={form.summary}
          onChange={(event) => onFormChange({ summary: event.currentTarget.value })}
          errors={errors.summary ?? []}
        />
        <DescriptionHtmlField
          value={form.descriptionHtml}
          onChange={(descriptionHtml) => onFormChange({ descriptionHtml })}
          errors={errors.descriptionHtml ?? []}
        />
        <SuggestionWrite
          label="상세 설명"
          text={suggestion?.description ?? null}
          value={descriptionHtmlOf(suggestion?.description ?? '')}
          current={form.descriptionHtml}
          onWrite={(descriptionHtml) => onFormChange({ descriptionHtml })}
        />
      </Block>

      <FieldError messages={errors.form ?? []} />
      <div className="flex flex-wrap items-center gap-3">
        <Button disabled={!ready} onClick={onNext}>
          다음: 확인
        </Button>
        {!ready && (
          <p className="text-sm text-muted-fg">
            직접 확인해야 할 사실을 모두 확인하면 넘어갈 수 있습니다.
          </p>
        )}
      </div>
    </div>
  );
}

// ---------- ③ 확인 ----------

const EMPTY = '(비어 있음)';

function CompareValue({ label, value }: { label: string; value: string }) {
  return (
    <div className="flex min-w-0 flex-col gap-1">
      <span className="text-xs text-muted-fg">{label}</span>
      <p className="max-h-48 overflow-auto whitespace-pre-wrap break-all rounded-md border border-border bg-bg px-3 py-2">
        {value === '' ? EMPTY : value}
      </p>
    </div>
  );
}

export function ApplyToProductConfirmStep({
  rows,
  messages,
  saving,
  reloading,
  reloadFailed,
  uncertain,
  gone,
  draftHref,
  pickHref,
  imagesHref,
  onBack,
  onSubmit,
  onReload,
}: {
  /** 칸별 비교. 본문을 만들 수 없으면 null(적용 버튼을 막는다) */
  rows: CompareRow[] | null;
  /** 실패(`danger` — alert)와 안내(`info` — status)를 나눠 그린다 */
  messages: readonly ApplyToProductMessage[];
  saving: boolean;
  /** 버전 충돌 뒤 상품 상세를 다시 읽는 중 */
  reloading: boolean;
  /** 다시 읽기에 실패했다 — "다시 불러오기" 를 보인다 */
  reloadFailed: boolean;
  /** 적용됐는지 모른다 — 같은 내용으로 다시 적용한다 */
  uncertain: boolean;
  /** 더 적용할 수 없다 — 초안이 끝났거나(`draft`) 상품이 없다(`product`) */
  gone: 'draft' | 'product' | null;
  draftHref: string;
  pickHref: string;
  /** 상품 이미지 수정 화면 — 대체 텍스트는 거기서 고친다 */
  imagesHref: string;
  onBack: () => void;
  onSubmit: () => void;
  onReload: () => void;
}) {
  const busy = saving || reloading;
  const failures = messages.filter((message) => message.tone === 'danger');
  const notices = messages.filter((message) => message.tone === 'info');
  return (
    <div className="flex flex-col gap-6">
      {rows && (
        <section className="flex flex-col gap-3">
          <h3 className="font-semibold">바뀌는 것 (국문)</h3>
          <ul className="flex flex-col gap-4 rounded-md border border-border px-4 py-4 text-sm">
            {rows.map((row) => (
              <li key={row.label} className="flex flex-col gap-2">
                <p className="font-medium">
                  {row.label}
                  {!row.changed && <span className="ml-2 font-normal text-muted-fg">그대로</span>}
                  {row.trimmedOnly && (
                    <span className="ml-2 font-normal text-muted-fg">{TRIMMED_ONLY}</span>
                  )}
                </p>
                {row.changedElsewhere && (
                  <p className="text-xs text-muted-fg">
                    {CHANGED_ELSEWHERE} — 이 화면을 연 뒤 상품 쪽에서도 바뀌었습니다. 적용하면
                    운영자가 고친 값으로 바뀝니다.
                  </p>
                )}
                {row.changed ? (
                  <div className="grid gap-2 sm:grid-cols-2">
                    <CompareValue label="지금 값" value={row.before} />
                    <CompareValue label="바뀔 값" value={row.after} />
                  </div>
                ) : (
                  <CompareValue label="지금 값" value={row.before} />
                )}
              </li>
            ))}
          </ul>
          {rows.every((row) => !row.changed) && (
            <p role="status" className="rounded-md bg-muted px-4 py-3 text-sm">
              {NOTHING_CHANGES}
            </p>
          )}
          <p className="text-xs text-muted-fg">
            상세 설명은 저장할 때 허용되지 않은 태그 · 속성이 빠져 실제 저장 값이 조금 다를 수
            있습니다.
          </p>
        </section>
      )}

      <section className="flex flex-col gap-2 rounded-md bg-muted px-4 py-3 text-sm">
        <h3 className="font-semibold">바뀌지 않는 것</h3>
        <p>이 적용은 국문 상품명 · 요약 · 상세 설명만 바꿉니다. 아래는 그대로입니다.</p>
        <ul className="list-disc space-y-1 pl-5">
          {UNCHANGED_ITEMS.map((item) => (
            <li key={item}>{item}</li>
          ))}
        </ul>
        <p>
          {ALT_TEXT_NOTE}{' '}
          <Link href={imagesHref} className="text-fg underline underline-offset-4">
            이미지 수정 화면
          </Link>
        </p>
      </section>

      {notices.length > 0 && (
        <div role="status" className="rounded-md bg-muted px-4 py-3 text-sm">
          <ul className="space-y-1">
            {notices.map((message) => (
              <li key={message.text}>{message.text}</li>
            ))}
          </ul>
        </div>
      )}
      {failures.length > 0 && (
        <div role="alert" className="rounded-md bg-bg px-4 py-3 text-sm text-danger">
          <ul className="space-y-1">
            {failures.map((message) => (
              <li key={message.text}>{message.text}</li>
            ))}
          </ul>
          {reloadFailed && (
            <button
              type="button"
              disabled={busy}
              onClick={onReload}
              className="mt-2 text-fg underline underline-offset-4 disabled:opacity-50"
            >
              다시 불러오기
            </button>
          )}
        </div>
      )}

      <div className="flex flex-wrap items-center gap-3">
        {gone !== null ? (
          <Link
            href={gone === 'product' ? pickHref : draftHref}
            className="text-sm text-fg underline underline-offset-4"
          >
            {gone === 'product' ? '다른 상품 고르기' : '초안 화면으로 돌아가기'}
          </Link>
        ) : (
          <>
            {/* 결과 모름 중에는 이전을 막는다 — 내용을 바꾸면 다시 적용이 같은 결과라는 보장이 사라진다 */}
            <Button variant="secondary" disabled={busy || uncertain} onClick={onBack}>
              이전
            </Button>
            <Button disabled={busy || rows === null || reloadFailed} onClick={onSubmit}>
              {saving
                ? '적용 중…'
                : reloading
                  ? '지금 값 불러오는 중…'
                  : uncertain
                    ? '같은 내용으로 다시 적용'
                    : '이 상품에 적용'}
            </Button>
          </>
        )}
      </div>
      {uncertain && gone === null && (
        <p className="text-sm text-muted-fg">
          적용 결과를 확인하기 전에는 내용을 바꾸지 않도록 이전 단계로 돌아갈 수 없습니다. 같은
          내용으로 다시 적용하면 이미 적용됐을 때도 상품을 다시 바꾸지 않습니다.
        </p>
      )}
    </div>
  );
}
