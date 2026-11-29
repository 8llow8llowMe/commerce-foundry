import { Button, Checkbox, FieldError, TextField } from '@cf/ui';
import Link from 'next/link';
import type { ReactNode } from 'react';
import { ProductCreateForm } from '@/components/product/ProductCreateForm';
import type { FormErrors } from '@/lib/api-errors';
import {
  allConfirmed,
  confirmErrorTarget,
  descriptionHtmlOf,
  suggestedAltText,
  unconfirmedFactsOf,
  type ApplyDraft,
  type ConfirmSummary,
} from '@/lib/product-draft/apply';
import { filledFacts, REFERENCE_ONLY, warningPhrase } from '@/lib/product-draft/detail';
import {
  ALT_TEXT_MAX,
  type ProductCreateForm as ProductCreateFormValue,
} from '@/lib/product/create';
import { SuggestionWrite } from './SuggestionWrite';

// AI 초안 적용 흐름의 단계 화면(#360). 상태는 `ProductDraftApplyFlow` 가 들고, 여기는 값과 핸들러를 받아 그린다(정적 렌더로 시험한다).

export const imageLabelOf = (draft: Pick<ApplyDraft, 'images'>, index: number) =>
  draft.images[index]?.imageType === 'THUMBNAIL' ? '대표 사진' : `사진 ${index + 1}`;

/** 입력한 사실 · AI 제안 · 확인이 필요한 사실을 눈으로 가르는 묶음 */
const TONES = {
  operator: 'border border-border',
  ai: 'border border-border bg-muted',
  check: 'border border-danger',
} as const;

export function Block({
  tone,
  title,
  badge,
  children,
}: {
  tone: keyof typeof TONES;
  title: string;
  badge: string;
  children: ReactNode;
}) {
  return (
    <section className={`flex flex-col gap-3 rounded-md px-4 py-4 ${TONES[tone]}`}>
      <div className="flex flex-wrap items-center gap-2">
        <h3 className="font-semibold">{title}</h3>
        <span className="rounded-md border border-border bg-bg px-2 py-0.5 text-xs text-muted-fg">
          {badge}
        </span>
      </div>
      {children}
    </section>
  );
}

// ---------- 검토 묶음(새 상품 · 기존 상품 적용 공용) ----------

/** 운영자가 초안에 입력한 사실 */
export function OperatorFactsBlock({
  draft,
  categoryName,
}: {
  draft: ApplyDraft;
  categoryName: string | null;
}) {
  const operator = filledFacts(draft.facts, categoryName);
  return (
    <Block tone="operator" title="내가 입력한 사실" badge="운영자 입력">
      {operator.length === 0 ? (
        <p className="text-sm text-muted-fg">입력한 사실이 없습니다.</p>
      ) : (
        <dl className="grid grid-cols-[max-content_1fr] gap-x-6 gap-y-2 text-sm">
          {operator.map(([label, value]) => (
            <div key={label} className="contents">
              <dt className="text-muted-fg">{label}</dt>
              <dd className="whitespace-pre-line break-all">{value}</dd>
            </div>
          ))}
        </dl>
      )}
      <p className="text-xs text-muted-fg">
        소재 · 치수 · 원산지 · 인증은 여기에 적은 값만 사실입니다. AI 는 사진으로 정하지 않습니다.
      </p>
    </Block>
  );
}

/** AI 제안(읽기 전용) · 경고. `note` 는 제안이 어디서 어떻게 들어가는지 화면별 안내다 */
export function AiSuggestionBlock({ draft, note }: { draft: ApplyDraft; note: ReactNode }) {
  const { facts, result } = draft;
  const suggestion = result?.suggestion;
  const aiRows: [label: string, value: string | null, reference?: boolean][] = suggestion
    ? [
        ['상품명', suggestion.name],
        ['상품 설명', suggestion.description],
        [
          '검색 태그',
          suggestion.searchTags.length > 0 ? suggestion.searchTags.join(', ') : null,
          true,
        ],
        ['검색 노출 제목', suggestion.seoTitle, true],
        ['검색 노출 설명', suggestion.seoDescription, true],
      ]
    : [];
  const aiFilled = aiRows.filter(([, value]) => value !== null && value !== '');
  return (
    <Block tone="ai" title="AI 제안" badge="검토 전 · 상품에 아직 없음">
      {result && result.warnings.length > 0 && (
        // 화면을 열 때부터 있는 정보라 알림(role="alert")이 아니라 제목을 붙인 목록이다
        <div className="flex flex-col gap-2 rounded-md border border-danger bg-bg px-4 py-3 text-sm">
          <h4 className="font-semibold">AI 제안 경고 {result.warnings.length}건</h4>
          <ul className="flex flex-col gap-1">
            {result.warnings.map((warning) => {
              const phrase = warningPhrase(warning, facts);
              return (
                <li key={`${warning.code}-${warning.index}`}>
                  <span className="font-medium">{warning.name}</span>
                  {phrase ? ` "${phrase}"` : ''} — {warning.description}
                </li>
              );
            })}
          </ul>
        </div>
      )}
      {aiFilled.length === 0 ? (
        <p className="text-sm text-muted-fg">제안된 문구가 없습니다.</p>
      ) : (
        <dl className="grid grid-cols-[max-content_1fr] gap-x-6 gap-y-2 text-sm">
          {aiFilled.map(([label, value, reference]) => (
            <div key={label} className="contents">
              <dt className="text-muted-fg">{label}</dt>
              <dd className="whitespace-pre-line break-words">
                {value}
                {reference && <span className="block text-xs text-muted-fg">{REFERENCE_ONLY}</span>}
              </dd>
            </div>
          ))}
        </dl>
      )}
      <p className="text-xs text-muted-fg">{note}</p>
    </Block>
  );
}

/** 직접 확인해야 할 사실 — 모두 확인해야 다음 단계로 간다 */
export function ConfirmFactsBlock({
  draft,
  confirmed,
  errors,
  onConfirmedChange,
}: {
  draft: ApplyDraft;
  confirmed: readonly string[];
  errors: FormErrors;
  onConfirmedChange: (code: string, checked: boolean) => void;
}) {
  const unconfirmed = unconfirmedFactsOf(draft);
  const errorTarget = confirmErrorTarget(unconfirmed, confirmed);
  return (
    <Block tone="check" title="직접 확인해야 할 사실" badge="모두 확인해야 다음 단계로">
      {unconfirmed.length === 0 ? (
        <p className="text-sm text-muted-fg">확인이 필요한 사실이 없습니다.</p>
      ) : (
        <div className="flex flex-col gap-3">
          {unconfirmed.map((fact) => (
            <Checkbox
              key={fact.code}
              checked={confirmed.includes(fact.code)}
              onChange={(event) => onConfirmedChange(fact.code, event.currentTarget.checked)}
              // 오류는 아직 확인하지 않은 첫 체크박스에 한 번 붙여 그 칸과 연결한다(aria-describedby)
              errors={fact.code === errorTarget ? (errors.confirmed ?? []) : []}
              label={
                <>
                  <span className="font-medium">{fact.name}</span> — {fact.description}{' '}
                  <span className="text-muted-fg">직접 확인했습니다.</span>
                </>
              }
            />
          ))}
        </div>
      )}
    </Block>
  );
}

// ---------- ① 검토 ----------

export function ReviewStep({
  draft,
  categoryName,
  altTexts,
  confirmed,
  errors,
  onAltChange,
  onConfirmedChange,
  onNext,
}: {
  draft: ApplyDraft;
  categoryName: string | null;
  altTexts: readonly string[];
  confirmed: readonly string[];
  errors: FormErrors;
  onAltChange: (index: number, value: string) => void;
  onConfirmedChange: (code: string, checked: boolean) => void;
  onNext: () => void;
}) {
  const ready = allConfirmed(draft, confirmed);

  return (
    <div className="flex flex-col gap-6">
      <OperatorFactsBlock draft={draft} categoryName={categoryName} />

      <AiSuggestionBlock
        draft={draft}
        note={
          <>
            상품명 · 상세 설명은 다음 단계에서 &quot;제안 쓰기&quot; 를 눌러야 들어갑니다. 사진 대체
            텍스트는 아래에서 씁니다. 검색 태그 · 검색 노출 제목 · 검색 노출 설명은 상품에 저장되지
            않아 참고용입니다.
          </>
        }
      />

      <ConfirmFactsBlock
        draft={draft}
        confirmed={confirmed}
        errors={errors}
        onConfirmedChange={onConfirmedChange}
      />

      <Block
        tone="operator"
        title={`사진 ${draft.images.length}장 · 대체 텍스트`}
        badge="운영자 입력"
      >
        {draft.images.length === 0 ? (
          <p className="text-sm text-muted-fg">초안에 넣은 사진이 없습니다.</p>
        ) : (
          <ul className="flex flex-col gap-5">
            {draft.images.map((image, index) => {
              const label = imageLabelOf(draft, index);
              const suggested = suggestedAltText(draft, index);
              const current = altTexts[index] ?? '';
              return (
                <li key={image.url} className="flex flex-col gap-3 sm:flex-row sm:items-start">
                  {/* 상품 미디어 공개 주소라 next/image 최적화 대상이 아니다 */}
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img
                    src={image.url}
                    alt={label}
                    className="h-28 w-28 shrink-0 rounded-md border border-border bg-muted object-cover"
                  />
                  <div className="flex min-w-0 flex-1 flex-col gap-2">
                    <TextField
                      label={`${label} 대체 텍스트 (선택, ${ALT_TEXT_MAX}자 이하)`}
                      value={current}
                      onChange={(event) => onAltChange(index, event.currentTarget.value)}
                      errors={errors[`altTexts.${index}`] ?? []}
                    />
                    <SuggestionWrite
                      label={`${label} 대체 텍스트`}
                      text={suggested}
                      value={suggested ?? ''}
                      current={current}
                      onWrite={(value) => onAltChange(index, value)}
                    />
                  </div>
                </li>
              );
            })}
          </ul>
        )}
      </Block>

      {draft.missingRequiredInputs.length > 0 && (
        <p className="text-sm text-muted-fg">
          다음 단계에서 채울 것: {draft.missingRequiredInputs.map((item) => item.name).join(', ')}.
          가격 · 옵션 · 재고도 다음 단계에서 입력합니다.
        </p>
      )}

      <FieldError messages={errors.form ?? []} />
      <div className="flex flex-wrap items-center gap-3">
        <Button disabled={!ready} onClick={onNext}>
          다음: 상품 정보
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

// ---------- ② 상품 정보 ----------

/**
 * 상품 등록 폼(`ProductCreateForm`)을 그대로 쓴다. 값은 폼이 들고 `onFormChange` 로 바깥에 알려 단계를 오가도 지킨다.
 * 이미지 칸은 "초안 사진이 그대로 붙습니다" 로 바꾸고, 제출은 검증만 하고 본문을 확인 단계로 넘긴다(`onValid`).
 * 상품명은 운영자 상품명 후보로 시작하고, AI 제안은 "제안 쓰기" 를 눌러야 들어간다(값이 있으면 확인을 받는다).
 */
export function ProductInfoStep({
  draft,
  form,
  errors,
  onFormChange,
  onValid,
  onBack,
}: {
  draft: ApplyDraft;
  form: ProductCreateFormValue;
  errors: FormErrors;
  onFormChange: (form: ProductCreateFormValue) => void;
  onValid: () => void;
  onBack: () => void;
}) {
  const suggestion = draft.result?.suggestion;
  return (
    <ProductCreateForm
      initialForm={form}
      initialErrors={errors}
      onFormChange={onFormChange}
      onValid={onValid}
      header={
        <p className="text-sm text-muted-fg">
          상품 등록과 같은 입력입니다. 상품명은 입력한 상품명 후보로 시작하고, AI 제안은 &quot;제안
          쓰기&quot; 를 눌러야 들어갑니다. 가격 · 옵션 · 재고는 직접 입력합니다.
        </p>
      }
      imagesSection={
        <section className="flex flex-col gap-2">
          <h2 className="font-semibold">이미지</h2>
          <p className="rounded-md bg-muted px-4 py-3 text-sm">
            초안 사진 {draft.images.length}장이 그대로 붙습니다. 이 화면에서는 사진을 바꾸지
            않습니다. 사진을 바꾸려면 새 초안을 요청해 주세요.
          </p>
        </section>
      }
      fieldExtras={{
        afterName: (field) => (
          <SuggestionWrite
            label="상품명"
            text={suggestion?.name ?? null}
            value={suggestion?.name ?? ''}
            current={field.value}
            onWrite={field.write}
          />
        ),
        afterDescription: (field) => (
          <SuggestionWrite
            label="상세 설명"
            text={suggestion?.description ?? null}
            value={descriptionHtmlOf(suggestion?.description ?? '')}
            current={field.value}
            onWrite={field.write}
          />
        ),
      }}
      submitLabel="다음: 확인"
      cancel={
        <Button variant="secondary" onClick={onBack}>
          이전
        </Button>
      }
    />
  );
}

// ---------- ③ 확인 ----------

export function ConfirmStep({
  summary,
  messages,
  saving,
  uncertain,
  gone,
  detailHref,
  onBack,
  onSubmit,
}: {
  summary: ConfirmSummary | null;
  messages: readonly string[];
  saving: boolean;
  /** 등록됐는지 모른다 — 같은 내용으로 다시 등록한다 */
  uncertain: boolean;
  /** 이 초안으로는 더 등록할 수 없다 */
  gone: boolean;
  detailHref: string;
  onBack: () => void;
  onSubmit: () => void;
}) {
  return (
    <div className="flex flex-col gap-6">
      {summary && (
        <>
          <dl className="grid grid-cols-[max-content_1fr] gap-x-6 gap-y-2 rounded-md border border-border px-4 py-4 text-sm">
            {summary.rows.map(([label, value]) => (
              <div key={label} className="contents">
                <dt className="text-muted-fg">{label}</dt>
                <dd className="break-words">{value}</dd>
              </div>
            ))}
          </dl>
          <p role="status" className="rounded-md bg-muted px-4 py-3 text-sm">
            {summary.publicNote}
          </p>
        </>
      )}
      {messages.length > 0 && (
        <div role="alert" className="rounded-md bg-muted px-4 py-3 text-sm text-danger">
          <ul className="space-y-1">
            {messages.map((message) => (
              <li key={message}>{message}</li>
            ))}
          </ul>
        </div>
      )}
      <div className="flex flex-wrap items-center gap-3">
        {gone ? (
          <Link href={detailHref} className="text-sm text-fg underline underline-offset-4">
            초안 화면으로 돌아가기
          </Link>
        ) : (
          <>
            {/* 결과 모름 중에는 이전을 막는다 — 내용을 바꾸면 다시 등록이 같은 상품을 돌려준다는 보장이 사라진다 */}
            <Button variant="secondary" disabled={saving || uncertain} onClick={onBack}>
              이전
            </Button>
            <Button disabled={saving || summary === null} onClick={onSubmit}>
              {saving ? '등록 중…' : uncertain ? '같은 내용으로 다시 등록' : '상품 등록'}
            </Button>
          </>
        )}
      </div>
      {uncertain && !gone && (
        <p className="text-sm text-muted-fg">
          등록 결과를 확인하기 전에는 내용을 바꾸지 않도록 이전 단계로 돌아갈 수 없습니다. 결과를
          모르는 채로 내용을 바꿔 등록하면 상품이 두 개 생길 수 있습니다.
        </p>
      )}
    </div>
  );
}
