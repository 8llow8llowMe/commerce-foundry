import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import {
  confirmSummary,
  initialApplyState,
  suggestionWrite,
  toApplyDraft,
  type ConfirmSummary,
} from '@/lib/product-draft/apply';
import { REFERENCE_ONLY } from '@/lib/product-draft/detail';
import { draftFixture, readyDraftFixture } from '@/lib/product-draft/test-fixtures';
import { ApplyUnavailable, unavailableNote } from './ApplyUnavailable';
import { afterApplied, ProductDraftApplyFlow } from './ProductDraftApplyFlow';
import { ConfirmStep, ProductInfoStep, ReviewStep } from './ProductDraftApplySteps';
import { onSuggestionClick, SuggestionView, SuggestionWrite } from './SuggestionWrite';

vi.mock('next/navigation', () => ({
  useRouter: () => ({ replace: vi.fn(), refresh: vi.fn() }),
}));

const draft = toApplyDraft(readyDraftFixture());
const noop = () => undefined;

const review = (patch: Partial<Parameters<typeof ReviewStep>[0]> = {}, target = draft) =>
  renderToStaticMarkup(
    <ReviewStep
      draft={target}
      categoryName="상의 > 저고리"
      altTexts={['']}
      confirmed={[]}
      errors={{}}
      onAltChange={noop}
      onConfirmedChange={noop}
      onNext={noop}
      {...patch}
    />,
  );

const productInfo = (name = '린넨 저고리', description = '') =>
  renderToStaticMarkup(
    <ProductInfoStep
      draft={draft}
      form={{ ...initialApplyState(draft).form, name, descriptionHtml: description }}
      errors={{}}
      onFormChange={noop}
      onValid={noop}
      onBack={noop}
    />,
  );

describe('① 검토', () => {
  it('운영자 사실 · AI 제안 · 직접 확인해야 할 사실을 따로 묶어 보인다', () => {
    const html = review();
    expect(html).toContain('내가 입력한 사실');
    expect(html).toContain('운영자 입력');
    expect(html).toContain('린넨 100%');
    expect(html).toContain('상의 &gt; 저고리');
    expect(html).toContain('>AI 제안<');
    expect(html).toContain('검토 전 · 상품에 아직 없음');
    expect(html).toContain('직접 확인해야 할 사실');
    // 세 묶음은 서로 다른 토큰 클래스 테두리/배경을 쓴다
    expect(html).toContain('border-danger');
    expect(html).toContain('bg-muted');
  });

  it('검색 태그 · 검색 노출 제목 · 설명 칸마다 "상품에 저장되지 않는 참고 정보입니다" 를 보인다', () => {
    const html = review();
    expect(html.match(new RegExp(REFERENCE_ONLY, 'g'))?.length).toBeGreaterThanOrEqual(3);
    for (const label of ['검색 태그', '검색 노출 제목', '검색 노출 설명']) {
      const row = html.match(new RegExp(`<dt[^>]*>${label}</dt><dd[^>]*>.*?</dd>`))?.[0] ?? '';
      expect(row).toContain(REFERENCE_ONLY);
    }
    // 상품에 들어가는 제안 칸에는 붙지 않는다
    const name = html.match(/<dt[^>]*>상품명<\/dt><dd[^>]*>.*?<\/dd>/)?.[0] ?? '';
    expect(name).not.toContain(REFERENCE_ONLY);
  });

  it('미확인 사실마다 체크박스를 두고 모두 확인하기 전에는 다음 단계 버튼을 막는다', () => {
    const none = review();
    expect(none.match(/type="checkbox"/g)).toHaveLength(2);
    expect(none).not.toMatch(/<input[^>]*checked=""/);
    expect(none).toMatch(/<button[^>]*disabled=""[^>]*>다음: 상품 정보<\/button>/);

    const one = review({ confirmed: ['MATERIALS'] });
    expect(one.match(/checked=""/g)).toHaveLength(1);
    expect(one).toMatch(/<button[^>]*disabled=""[^>]*>다음: 상품 정보<\/button>/);

    const all = review({ confirmed: ['MATERIALS', 'ORIGIN'] });
    expect(all.match(/checked=""/g)).toHaveLength(2);
    expect(all).not.toMatch(/<button[^>]*disabled=""[^>]*>다음: 상품 정보<\/button>/);
  });

  it('확인할 사실이 없으면 체크박스 없이 바로 넘어갈 수 있다', () => {
    const html = review({}, toApplyDraft(readyDraftFixture({ result: null })));
    expect(html).not.toContain('type="checkbox"');
    expect(html).toContain('확인이 필요한 사실이 없습니다');
    expect(html).not.toMatch(/<button[^>]*disabled=""[^>]*>다음: 상품 정보<\/button>/);
  });

  it('사진마다 대체 텍스트 칸이 있고 AI 제안은 값으로 들어 있지 않다(제안 쓰기를 눌러야 들어간다)', () => {
    const html = review();
    expect(html).toContain('대표 사진 대체 텍스트 (선택, 200자 이하)');
    expect(html).toContain('alt="대표 사진"');
    expect(html).toMatch(/<input[^>]*value=""/);
    expect(html).not.toContain('value="AI 제안 대체 텍스트"');
    expect(html).toContain('aria-label="AI 제안 대표 사진 대체 텍스트"');
    expect(html).toMatch(/<button[^>]*>제안 쓰기<\/button>/);
  });

  it('운영자가 대체 텍스트를 입력해 두면 그 값이 그대로 칸에 있고 제안은 자동으로 바꾸지 않는다', () => {
    const html = review({ altTexts: ['내가 쓴 대체 텍스트'] });
    expect(html).toContain('value="내가 쓴 대체 텍스트"');
    expect(html).not.toContain('value="AI 제안 대체 텍스트"');
  });

  it('확인 칸 오류는 아직 확인하지 않은 첫 체크박스에 한 번 붙어 그 체크박스와 연결된다', () => {
    const html = review({ confirmed: ['MATERIALS'], errors: { confirmed: ['확인 칸 오류 문구'] } });
    expect(html.match(/확인 칸 오류 문구/g)).toHaveLength(1);
    const boxes = [...html.matchAll(/<input[^>]*type="checkbox"[^>]*>/g)].map((match) => match[0]);
    expect(boxes).toHaveLength(2);
    // 첫 칸(소재)은 확인했다 — 오류는 둘째 칸(원산지)에 붙는다
    expect(boxes[0]).not.toContain('aria-invalid');
    const describedBy = boxes[1]?.match(/aria-describedby="([^"]+)"/)?.[1];
    expect(boxes[1]).toContain('aria-invalid="true"');
    expect(describedBy).toBeTruthy();
    expect(html).toContain(`id="${describedBy}"`);
  });

  it('검토 단계에 붙은 폼 전체 문구도 보인다', () => {
    expect(review({ errors: { form: ['폼 전체 문구'] } })).toContain('폼 전체 문구');
  });

  it('경고는 알림(role="alert")이 아니라 제목을 붙인 목록이다', () => {
    const warned = review(
      {},
      toApplyDraft(
        readyDraftFixture({
          result: {
            ...readyDraftFixture().result!,
            warnings: [
              {
                code: 'MUST_AVOID_USED',
                name: '제외 표현 사용',
                description: '안 됩니다.',
                index: 0,
              },
            ],
          },
        }),
      ),
    );
    expect(warned).not.toContain('role="alert"');
    expect(warned).toMatch(/<h4[^>]*>AI 제안 경고 1건<\/h4><ul/);
  });

  it('경고와 서버 오류 문구를 보인다', () => {
    const html = review({
      errors: { confirmed: ['확인해 주세요'], 'altTexts.0': ['대체 텍스트 오류'] },
    });
    expect(html).toContain('확인해 주세요');
    expect(html).toContain('대체 텍스트 오류');
    const warned = review(
      {},
      toApplyDraft(
        readyDraftFixture({
          result: {
            ...readyDraftFixture().result!,
            warnings: [
              {
                code: 'MUST_AVOID_USED',
                name: '제외 표현 사용',
                description: '써서는 안 됩니다.',
                index: 0,
              },
            ],
          },
        }),
      ),
    );
    expect(warned).toContain('제외 표현 사용</span> &quot;최고&quot;');
  });
});

describe('제안 쓰기 칸', () => {
  const view = (mode: ReturnType<typeof suggestionWrite>, confirming = false) =>
    renderToStaticMarkup(
      <SuggestionView
        label="상품명"
        text="AI 제안 저고리"
        mode={mode}
        confirming={confirming}
        onWrite={noop}
        onReplace={noop}
        onCancel={noop}
      />,
    );

  it('빈 칸 · 값이 있는 칸 모두 제안 쓰기 버튼이 있고 검토 전 제안이라고 알린다', () => {
    for (const mode of ['write', 'confirm'] as const) {
      const html = view(mode);
      expect(html).toMatch(/<button[^>]*>제안 쓰기<\/button>/);
      expect(html).toContain('검토 전 제안입니다');
      expect(html).not.toContain('바꾸기');
    }
  });

  it('값이 있는 칸에서 누르면 바꿀지 확인을 받는다 — 확인 전에는 쓰지 않는다', () => {
    const html = view('confirm', true);
    expect(html).toContain('지금 입력한 값을 AI 제안으로 바꿉니다. 바꿀까요?');
    expect(html).toMatch(/<button[^>]*>바꾸기<\/button>/);
    expect(html).toMatch(/<button[^>]*>그만두기<\/button>/);
    expect(html).not.toMatch(/<button[^>]*>제안 쓰기<\/button>/);
  });

  it('값이 있는 칸에서 "제안 쓰기" 를 누르면 onWrite 가 바로 불리지 않고 확인 상자만 열린다', () => {
    const write = vi.fn();
    const ask = vi.fn();
    onSuggestionClick(suggestionWrite('린넨 저고리', 'AI 제안 저고리'), { write, ask });
    expect(write).not.toHaveBeenCalled();
    expect(ask).toHaveBeenCalledTimes(1);
  });

  it('빈 칸에서는 바로 쓰고, 같은 값이면 아무것도 부르지 않는다', () => {
    const write = vi.fn();
    const ask = vi.fn();
    onSuggestionClick(suggestionWrite('', 'AI 제안 저고리'), { write, ask });
    expect(write).toHaveBeenCalledTimes(1);
    expect(ask).not.toHaveBeenCalled();
    onSuggestionClick(suggestionWrite('AI 제안 저고리', 'AI 제안 저고리'), { write, ask });
    expect(write).toHaveBeenCalledTimes(1);
    expect(ask).not.toHaveBeenCalled();
  });

  it('확인 상자의 "바꾸기" · 닫은 뒤의 "제안 쓰기" 가 포커스 대상이다', () => {
    expect(view('confirm', true)).toMatch(/<button[^>]*data-focus="confirm"[^>]*>바꾸기<\/button>/);
    expect(view('confirm')).toMatch(/<button[^>]*data-focus="trigger"[^>]*>제안 쓰기<\/button>/);
  });

  it('이미 같은 값이면 쓸 필요가 없다', () => {
    const html = view('same');
    expect(html).toContain('이미 이 제안과 같은 값입니다');
    expect(html).not.toMatch(/<button[^>]*>제안 쓰기<\/button>/);
  });

  it('칸의 지금 값으로 모드를 고른다 — 빈 칸 · 다른 값 · 같은 값, 제안이 비면 그리지 않는다', () => {
    const box = (current: string, text: string | null = 'AI 제안 저고리') =>
      renderToStaticMarkup(
        <SuggestionWrite
          label="상품명"
          text={text}
          value={text ?? ''}
          current={current}
          onWrite={noop}
        />,
      );
    expect(box('')).toMatch(/<button[^>]*>제안 쓰기<\/button>/);
    expect(box('린넨 저고리')).toMatch(/<button[^>]*>제안 쓰기<\/button>/);
    expect(box('린넨 저고리')).not.toContain('바꿀까요');
    expect(box('AI 제안 저고리')).toContain('이미 이 제안과 같은 값입니다');
    expect(box('', null)).toBe('');
    expect(box('', '  ')).toBe('');
  });
});

describe('② 상품 정보', () => {
  it('처음 상품명은 운영자 상품명 후보이고 AI 제안은 칸에 들어가지 않는다', () => {
    const html = productInfo();
    expect(html).toMatch(/<input[^>]*value="린넨 저고리"/);
    expect(html).not.toMatch(/<input[^>]*value="AI 제안 저고리"/);
    expect(html).toMatch(/<textarea[^>]*><\/textarea>/);
    // 제안은 칸 밖의 제안 상자에 있다
    expect(html).toContain('aria-label="AI 제안 상품명"');
    expect(html).toContain('aria-label="AI 제안 상세 설명"');
    expect(html).toContain('AI 제안 저고리');
  });

  it('운영자가 입력한 상품명 · 설명은 제안이 있어도 그대로다', () => {
    const html = productInfo('내가 정한 이름', '<p>내가 쓴 설명</p>');
    expect(html).toMatch(/<input[^>]*value="내가 정한 이름"/);
    expect(html).toContain('&lt;p&gt;내가 쓴 설명&lt;/p&gt;</textarea>');
    expect(html).not.toMatch(/<input[^>]*value="AI 제안 저고리"/);
    expect(html).not.toContain('가벼운 린넨 저고리입니다.</textarea>');
  });

  it('이미지 업로드 칸 대신 초안 사진이 그대로 붙는다는 안내를 보이고 다음 단계 버튼을 둔다', () => {
    const html = productInfo();
    expect(html).toContain('초안 사진 1장이 그대로 붙습니다');
    expect(html).not.toContain('type="file"');
    expect(html).toMatch(/<button[^>]*type="submit"[^>]*>다음: 확인<\/button>/);
    expect(html).toMatch(/<button[^>]*>이전<\/button>/);
    // 가격 · 옵션 · SKU · 노출 · 판매 상태 · 설명은 상품 등록 폼 그대로다
    for (const text of ['판매가', '옵션', '옵션 조합(SKU)', '스토어에 노출', '판매 상태']) {
      expect(html).toContain(text);
    }
  });
});

describe('③ 확인', () => {
  const summary = (): ConfirmSummary => ({
    rows: [
      ['상품명', '린넨 저고리'],
      ['판매가', '59,000원'],
      ['사진', '초안 사진 1장이 그대로 붙습니다 (대체 텍스트 0장)'],
    ],
    publicNote: '스토어 노출이 꺼져 있어 등록해도 고객에게 보이지 않습니다.',
  });
  const confirm = (patch: Partial<Parameters<typeof ConfirmStep>[0]> = {}) =>
    renderToStaticMarkup(
      <ConfirmStep
        summary={summary()}
        messages={[]}
        saving={false}
        uncertain={false}
        gone={false}
        detailHref="/products/drafts/42"
        onBack={noop}
        onSubmit={noop}
        {...patch}
      />,
    );

  it('바뀐 값 요약과 공개 상태 안내, 이전 · 상품 등록 버튼을 보인다', () => {
    const html = confirm();
    expect(html).toContain('린넨 저고리');
    expect(html).toContain('59,000원');
    expect(html).toContain('고객에게 보이지 않습니다');
    expect(html).toMatch(/<button[^>]*>이전<\/button>/);
    expect(html).toMatch(/<button[^>]*>상품 등록<\/button>/);
  });

  it('등록 중에는 두 버튼을 막고, 결과 모름이면 "같은 내용으로 다시 등록" 으로 바꾼다', () => {
    const saving = confirm({ saving: true });
    expect(saving.match(/disabled=""/g)).toHaveLength(2);
    expect(saving).toContain('등록 중…');
    const unknown = confirm({
      uncertain: true,
      messages: ['등록 결과를 확인하지 못했습니다.'],
    });
    expect(unknown).toMatch(/<button[^>]*>같은 내용으로 다시 등록<\/button>/);
    expect(unknown).toContain('role="alert"');
    expect(unknown).toContain('등록 결과를 확인하지 못했습니다.');
  });

  it('결과 모름 중에는 "이전" 을 막고 이유를 알린다(다시 등록은 열어 둔다)', () => {
    const unknown = confirm({ uncertain: true });
    expect(unknown).toMatch(/<button[^>]*disabled=""[^>]*>이전<\/button>/);
    expect(unknown).not.toMatch(/<button[^>]*disabled=""[^>]*>같은 내용으로 다시 등록<\/button>/);
    expect(unknown).toContain('이전 단계로 돌아갈 수 없습니다');
    const known = confirm();
    expect(known).not.toMatch(/<button[^>]*disabled=""[^>]*>이전<\/button>/);
    expect(known).not.toContain('이전 단계로 돌아갈 수 없습니다');
  });

  it('더 등록할 수 없는 초안(gone)은 등록 버튼 없이 초안 화면으로 돌아가는 링크만 보인다', () => {
    const html = confirm({ gone: true, messages: ['이미 상품으로 등록했습니다.'] });
    expect(html).not.toContain('<button');
    expect(html).toMatch(/<a[^>]*href="\/products\/drafts\/42"[^>]*>초안 화면으로 돌아가기<\/a>/);
  });

  it('요약을 만들 수 없으면 등록 버튼을 막는다', () => {
    expect(confirm({ summary: null })).toMatch(/<button[^>]*disabled=""[^>]*>상품 등록<\/button>/);
  });

  it('요약은 서버로 보낼 본문에서 만든다(금액은 입력값 표시만)', () => {
    const state = initialApplyState(draft);
    const built = confirmSummary(draft, {
      generationNo: draft.generationNo,
      product: {
        name: state.form.name,
        categoryId: '10',
        saleStatus: 'ON_SALE',
        visible: true,
        salePrice: { amount: 59000, currency: 'KRW' },
        preorder: false,
        optionGroups: [],
        skus: [],
      },
      imageAltTexts: ['정면'],
      confirmedFacts: ['MATERIALS', 'ORIGIN'],
    });
    expect(Object.fromEntries(built.rows)['판매가']).toBe('59,000원');
  });
});

describe('READY 가 아닌 초안', () => {
  it.each([
    ['APPLIED', '적용 완료', '이미 상품에 적용한 초안'],
    ['EXPIRED', '기간 만료', '보관 기간이 지난 초안'],
    ['REJECTED', '거절', '거절한 초안은 상품으로 등록할 수 없습니다'],
    ['GENERATING', '생성 중', '검토 대기 상태가 되면'],
  ])('%s 는 단계 화면 대신 상태 안내와 초안 화면 링크를 보인다', (code, name, text) => {
    const html = renderToStaticMarkup(
      <ApplyUnavailable
        draftId={draftFixture().draftId}
        status={{ code, name, description: '' }}
        appliedProductId={null}
      />,
    );
    expect(html).not.toContain('적용한 상품 보기');
    expect(html).toContain('지금은 상품으로 등록할 수 없는 초안입니다');
    expect(html).toContain(name);
    expect(html).toContain(text);
    expect(html).toMatch(
      /<a[^>]*href="\/products\/drafts\/4611686018427387904"[^>]*>초안 화면으로 돌아가기<\/a>/,
    );
    expect(html).not.toContain('type="checkbox"');
    expect(html.replace(/href="[^"]*"/g, '')).not.toContain('4611686018427387904');
    expect(unavailableNote({ code, name, description: '' })).toContain(text);
  });

  it('적용됨이고 적용한 상품 아이디가 있으면 그 상품 링크를 바로 보인다(아이디는 주소에만)', () => {
    const status = { code: 'APPLIED', name: '적용 완료', description: '' };
    const html = renderToStaticMarkup(
      <ApplyUnavailable draftId="4611686018427387904" status={status} appliedProductId="555777" />,
    );
    // 새 상품 · 기존 상품 적용 어느 쪽이든 맞는 문구다(#360 PR2)
    expect(html).toMatch(/<a[^>]*href="\/products\/555777"[^>]*>적용한 상품 보기<\/a>/);
    expect(html.replace(/href="[^"]*"/g, '')).not.toContain('555777');
    // 적용됨이 아니면 아이디가 와도 상품 링크를 두지 않는다
    const expired = renderToStaticMarkup(
      <ApplyUnavailable
        draftId="4611686018427387904"
        status={{ code: 'EXPIRED', name: '기간 만료', description: '' }}
        appliedProductId="555777"
      />,
    );
    expect(expired).not.toContain('적용한 상품 보기');
  });
});

describe('등록 성공 처리(afterApplied)', () => {
  it('보존한 입력을 먼저 지우고 시작 체크리스트를 다시 읽게 한 뒤 상품 상세로 옮긴다', () => {
    const order: string[] = [];
    afterApplied(
      { product: { productId: '42' }, descriptionHtmlSanitized: false } as Parameters<
        typeof afterApplied
      >[0],
      {
        clear: () => order.push('clear'),
        replace: (href) => order.push(href),
        tasks: { invalidate: () => order.push('invalidate') },
      },
    );
    expect(order).toEqual(['clear', 'invalidate', '/products/42']);
  });
});

describe('ProductDraftApplyFlow', () => {
  it('처음에는 ① 검토 단계를 그리고 단계 번호 · 현재 단계(aria-current) · 단계 제목 포커스 대상을 둔다', () => {
    const html = renderToStaticMarkup(
      <ProductDraftApplyFlow draft={draft} categoryName="상의 > 저고리" />,
    );
    expect(html).toContain('AI 초안으로 상품 등록');
    expect(html).toMatch(/<li[^>]*aria-current="step"[^>]*>1\. 검토<\/li>/);
    expect(html).toContain('2. 상품 정보');
    expect(html).toContain('3. 확인');
    expect(html).toMatch(/<h2[^>]*tabindex="-1"[^>]*>1\. 검토<\/h2>/);
    expect(html).toContain('내가 입력한 사실');
    expect(html).not.toContain('다음: 확인');
    expect(html).toMatch(/<a[^>]*href="\/products\/drafts\/4611686018427387904"/);
  });
});
