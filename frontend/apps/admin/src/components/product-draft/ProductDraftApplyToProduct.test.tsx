import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { toApplyDraft } from '@/lib/product-draft/apply';
import {
  ALT_TEXT_NOTE,
  CHANGED_ELSEWHERE,
  dangerMessages,
  infoMessage,
  initialApplyToProductState,
  NOTHING_CHANGES,
  textFormFor,
  toApplyTarget,
  TRIMMED_ONLY,
  type ApplyTarget,
  type CompareRow,
} from '@/lib/product-draft/apply-to-product';
import { REFERENCE_ONLY } from '@/lib/product-draft/detail';
import { draftFixture, readyDraftFixture } from '@/lib/product-draft/test-fixtures';
import { adminProduct } from '@/lib/product/test-fixtures';
import { ApplyTargetUnavailable, ApplyUnavailable } from './ApplyUnavailable';
import { ProductDraftApplyToProductFlow } from './ProductDraftApplyToProductFlow';
import {
  ApplyToProductConfirmStep,
  ApplyToProductReviewStep,
  ApplyToProductStepList,
} from './ProductDraftApplyToProductSteps';

vi.mock('next/navigation', () => ({
  useRouter: () => ({ replace: vi.fn(), refresh: vi.fn() }),
}));

const draft = toApplyDraft(readyDraftFixture());
const target = toApplyTarget(adminProduct()) as ApplyTarget;
const noop = () => undefined;
const PICK_LINK =
  /<a[^>]*href="\/products\/drafts\/\d+\/apply-to-product"[^>]*>다른 상품 고르기<\/a>/;
const DRAFT_LINK = /<a[^>]*href="\/products\/drafts\/\d+"[^>]*>초안 화면으로 돌아가기<\/a>/;

const review = (patch: Partial<Parameters<typeof ApplyToProductReviewStep>[0]> = {}) =>
  renderToStaticMarkup(
    <ApplyToProductReviewStep
      draft={draft}
      categoryName="상의 > 저고리"
      form={textFormFor(target, initialApplyToProductState(target))}
      confirmed={[]}
      errors={{}}
      onFormChange={noop}
      onConfirmedChange={noop}
      onNext={noop}
      {...patch}
    />,
  );

const plain = { trimmedOnly: false, changedElsewhere: false };
const rows: CompareRow[] = [
  {
    field: 'name',
    label: '상품명',
    before: '테스트 저고리',
    after: '새 이름',
    changed: true,
    ...plain,
  },
  {
    field: 'summary',
    label: '요약',
    before: '가볍게 입는 저고리',
    after: '가볍게 입는 저고리',
    changed: false,
    ...plain,
  },
  {
    field: 'descriptionHtml',
    label: '상세 설명',
    before: '',
    after: '<p>새 설명</p>',
    changed: true,
    ...plain,
  },
];

const confirm = (patch: Partial<Parameters<typeof ApplyToProductConfirmStep>[0]> = {}) =>
  renderToStaticMarkup(
    <ApplyToProductConfirmStep
      rows={rows}
      messages={[]}
      saving={false}
      reloading={false}
      reloadFailed={false}
      uncertain={false}
      gone={null}
      draftHref="/products/drafts/4611686018427387904"
      pickHref="/products/drafts/4611686018427387904/apply-to-product"
      imagesHref="/products/4611686018427387904/edit/images"
      onBack={noop}
      onSubmit={noop}
      onReload={noop}
      {...patch}
    />,
  );

describe('② 검토', () => {
  it('운영자 사실 · AI 제안 · 확인할 사실을 따로 묶고 확인 전에는 다음 버튼을 막는다', () => {
    const html = review();
    expect(html).toContain('내가 입력한 사실');
    expect(html).toContain('AI 제안');
    expect(html).toContain('직접 확인해야 할 사실');
    expect(html.match(/type="checkbox"/g)).toHaveLength(2);
    expect(html).toMatch(/<button[^>]*disabled=""[^>]*>다음: 확인<\/button>/);
    expect(review({ confirmed: ['MATERIALS', 'ORIGIN'] })).not.toMatch(
      /<button[^>]*disabled=""[^>]*>다음: 확인<\/button>/,
    );
  });

  it('칸의 처음 값은 지금 상품 값이고 AI 제안은 칸에 들어가지 않는다(제안 쓰기로만)', () => {
    const html = review();
    expect(html).toContain('value="테스트 저고리"');
    expect(html).toContain('value="가볍게 입는 저고리"');
    expect(html).toContain('&lt;p&gt;소재 &lt;strong&gt;면&lt;/strong&gt;&lt;/p&gt;</textarea>');
    expect(html).not.toContain('value="AI 제안 저고리"');
    expect(html).not.toContain('&lt;p&gt;가벼운 린넨');
    // 값이 있는 칸이라 "제안 쓰기" 를 눌러도 확인을 받는다 — 상품명 · 상세 설명 두 칸
    expect(html.match(/>제안 쓰기<\/button>/g)).toHaveLength(2);
  });

  it('요약 제안 칸 · 대체 텍스트 칸이 없고, 검색 태그 · SEO 는 참고 정보로 읽기 전용이다', () => {
    const html = review();
    expect(html).not.toContain('aria-label="AI 제안 요약"');
    expect(html).not.toContain('대체 텍스트 (선택');
    expect(html.split(REFERENCE_ONLY)).toHaveLength(4);
    expect(html).toContain('요약은 AI 제안이');
    expect(html).toContain('사진 대체 텍스트 제안은 기존 상품에 옮기지 않습니다');
  });

  it('칸 오류 · 확인 칸 오류를 보인다', () => {
    const html = review({
      errors: {
        name: ['상품명을 입력해 주세요.'],
        confirmed: ['확인해 주세요.'],
        form: ['폼 문구'],
      },
    });
    expect(html).toContain('상품명을 입력해 주세요.');
    expect(html).toContain('확인해 주세요.');
    expect(html).toContain('폼 문구');
  });
});

describe('③ 확인', () => {
  it('바뀐 칸은 지금 값 → 바뀔 값, 그대로인 칸은 "그대로" 다', () => {
    const html = confirm();
    expect(html).toContain('바뀌는 것 (국문)');
    expect(html).toContain('지금 값');
    expect(html).toContain('바뀔 값');
    expect(html).toContain('새 이름');
    expect(html).toMatch(/요약<span[^>]*>그대로<\/span>/);
    expect(html).toContain('(비어 있음)');
    // 상세 설명 HTML 은 렌더링하지 않고 글자로 보인다
    expect(html).toContain('&lt;p&gt;새 설명&lt;/p&gt;');
    expect(html).not.toContain(NOTHING_CHANGES);
  });

  it('바뀌지 않는 것과 대체 텍스트 안내 · 이미지 수정 화면 링크를 보인다', () => {
    const html = confirm();
    expect(html).toContain('바뀌지 않는 것');
    for (const item of [
      '판매 상태',
      '스토어 노출',
      '가격',
      '재고 수량',
      '옵션 · SKU',
      '카테고리',
      '이미지',
    ]) {
      expect(html).toContain(`<li>${item}</li>`);
    }
    expect(html).toContain(ALT_TEXT_NOTE);
    expect(html).toMatch(/<a[^>]*href="\/products\/\d+\/edit\/images"[^>]*>이미지 수정 화면<\/a>/);
  });

  it('바뀌는 칸이 없으면 그 사실을 알린다', () => {
    const same = rows.map((row) => ({ ...row, changed: false }));
    expect(confirm({ rows: same })).toContain(NOTHING_CHANGES);
  });

  it('이전 · "이 상품에 적용" 버튼, 적용 중에는 둘 다 막는다', () => {
    expect(confirm()).toMatch(/<button[^>]*>이 상품에 적용<\/button>/);
    const saving = confirm({ saving: true });
    expect(saving).toMatch(/<button[^>]*disabled=""[^>]*>이전<\/button>/);
    expect(saving).toMatch(/<button[^>]*disabled=""[^>]*>적용 중…<\/button>/);
  });

  it('결과 모름이면 "같은 내용으로 다시 적용" 이고 이전을 막는다', () => {
    const html = confirm({
      uncertain: true,
      messages: dangerMessages(['적용 결과를 확인하지 못했습니다.']),
    });
    expect(html).toMatch(/<button[^>]*disabled=""[^>]*>이전<\/button>/);
    expect(html).toMatch(/<button(?![^>]*disabled="")[^>]*>같은 내용으로 다시 적용<\/button>/);
    expect(html).toContain('role="alert"');
    expect(html).toContain('이전 단계로 돌아갈 수 없습니다');
  });

  it('지금 값을 다시 불러오는 중에는 적용을 막고, 실패하면 "다시 불러오기" 를 보인다', () => {
    expect(confirm({ reloading: true })).toMatch(
      /<button[^>]*disabled=""[^>]*>지금 값 불러오는 중…<\/button>/,
    );
    const failed = confirm({
      reloadFailed: true,
      messages: dangerMessages(['불러오지 못했습니다.']),
    });
    expect(failed).toMatch(/<button[^>]*>다시 불러오기<\/button>/);
    expect(failed).toMatch(/<button[^>]*disabled=""[^>]*>이 상품에 적용<\/button>/);
  });

  it('안내(다시 읽기 성공)는 status · 중립 색, 실패는 alert · 위험 색으로 나눠 보인다', () => {
    const info = confirm({ messages: infoMessage('다시 불러왔습니다.') });
    expect(info).toMatch(
      /<div role="status" class="[^"]*bg-muted[^"]*"><ul[^>]*><li>다시 불러왔습니다\./,
    );
    expect(info).not.toContain('role="alert"');
    expect(info).not.toContain('text-danger');
    const failure = confirm({ messages: dangerMessages(['실패했습니다.']) });
    expect(failure).toMatch(
      /<div role="alert" class="[^"]*text-danger[^"]*"><ul[^>]*><li>실패했습니다\./,
    );
  });

  it('비교 행 — 앞뒤 공백만 다르면 "앞뒤 공백 정리", 다른 곳에서도 바뀐 칸이면 그 사실을 붙인다', () => {
    const marked = rows.map((row) =>
      row.field === 'name'
        ? { ...row, trimmedOnly: true }
        : row.field === 'descriptionHtml'
          ? { ...row, changedElsewhere: true }
          : row,
    );
    const html = confirm({ rows: marked });
    expect(html).toMatch(new RegExp(`상품명<span[^>]*>${TRIMMED_ONLY}</span>`));
    expect(html.split(CHANGED_ELSEWHERE)).toHaveLength(2);
    expect(confirm()).not.toContain(CHANGED_ELSEWHERE);
    expect(confirm()).not.toContain(TRIMMED_ONLY);
  });

  it('gone 이면 적용 버튼 없이 초안 화면 · 다른 상품 고르기 링크만 보인다', () => {
    const draftGone = confirm({ gone: 'draft' });
    expect(draftGone).not.toContain('이 상품에 적용');
    expect(draftGone).toMatch(DRAFT_LINK);
    const productGone = confirm({ gone: 'product' });
    expect(productGone).toMatch(/<a[^>]*href="[^"]*\/apply-to-product"[^>]*>다른 상품 고르기<\/a>/);
  });

  it('본문을 만들 수 없으면(비교 없음) 적용 버튼을 막는다', () => {
    const html = confirm({ rows: null });
    expect(html).toMatch(/<button[^>]*disabled=""[^>]*>이 상품에 적용<\/button>/);
  });
});

describe('흐름 · 단계 · 안내', () => {
  it('처음에는 ② 검토를 그리고 ① 상품 고르기 · 고른 상품 이름 · 다른 상품 고르기를 둔다', () => {
    const html = renderToStaticMarkup(
      <ProductDraftApplyToProductFlow draft={draft} categoryName={null} target={target} />,
    );
    expect(html).toContain('AI 초안을 기존 상품에 적용');
    expect(html).toContain('1. 상품 고르기');
    expect(html).toMatch(/<li[^>]*aria-current="step"[^>]*>2\. 검토<\/li>/);
    expect(html).toMatch(/<h2[^>]*tabindex="-1"[^>]*>2\. 검토<\/h2>/);
    expect(html).toContain('테스트 저고리');
    expect(html).toMatch(PICK_LINK);
    // 화면 글자에는 상품 · 초안 아이디가 보이지 않는다
    expect(html.replace(/href="[^"]*"/g, '')).not.toContain('4611686018427387904');
  });

  it('단계 목록은 고르기 화면에서 ① 이 현재다', () => {
    expect(renderToStaticMarkup(<ApplyToProductStepList current="pick" />)).toMatch(
      /<li[^>]*aria-current="step"[^>]*>1\. 상품 고르기<\/li>/,
    );
  });

  it('READY 가 아닌 초안은 기존 상품 적용 문구로 안내한다', () => {
    const html = renderToStaticMarkup(
      <ApplyUnavailable
        draftId={draftFixture().draftId}
        status={{ code: 'REJECTED', name: '거절', description: '' }}
        appliedProductId={null}
        mode="existing"
      />,
    );
    expect(html).toContain('지금은 상품에 적용할 수 없는 초안입니다');
    expect(html).toContain('거절한 초안은 상품에 적용할 수 없습니다');
  });

  it('고른 상품을 쓸 수 없으면 다른 상품 고르기 · 초안 화면 링크를 보인다', () => {
    const html = renderToStaticMarkup(
      <ApplyTargetUnavailable draftId="4611686018427387904" message="상품이 없습니다." />,
    );
    expect(html).toContain('상품이 없습니다.');
    expect(html).toMatch(PICK_LINK);
    expect(html).toMatch(DRAFT_LINK);
  });
});
