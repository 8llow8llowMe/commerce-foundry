import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { REFERENCE_ONLY } from '@/lib/product-draft/detail';
import { draftFixture, readyDraftFixture } from '@/lib/product-draft/test-fixtures';
import { ProductDraftDetailView } from './ProductDraftDetailView';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn() }) }));

const render = (
  patch: Parameters<typeof draftFixture>[0] = {},
  categoryName: string | null = null,
) =>
  renderToStaticMarkup(
    <ProductDraftDetailView draft={draftFixture(patch)} categoryName={categoryName} />,
  );

describe('ProductDraftDetailView', () => {
  it('상태 · 시각 · 생성 준비 중 안내 · 부족한 입력 · 사실 · 사진을 보인다', () => {
    const html = render({}, '상의 > 저고리');
    expect(html).toContain('생성 대기');
    expect(html).toMatch(/<button[^>]*>생성 시작<\/button>/);
    expect(html).toContain('요청 시각');
    expect(html).toContain('보관 만료');
    expect(html).toContain('카테고리</span> — 상품 카테고리를 골라 주세요.');
    expect(html).toContain('린넨 저고리');
    expect(html).toContain('린넨 100%');
    expect(html).toContain('상의 &gt; 저고리');
    expect(html).toContain('alt="대표 사진"');
    expect(html).toContain('새로고침');
    expect(html).toContain('초안 거절');
  });

  it('초안 · 회원 아이디와 상태 코드를 보이지 않는다(#305)', () => {
    const html = render();
    expect(html).not.toContain('4611686018427387904');
    expect(html).not.toContain('9876543210123');
    expect(html).not.toContain('REQUESTED');
  });

  it('입력하지 않은 사실 칸은 그리지 않는다', () => {
    const html = render();
    expect(html).not.toContain('원산지');
    expect(html).not.toContain('인증');
  });

  it.each([
    ['APPLIED', '적용 완료'],
    ['REJECTED', '거절'],
    ['EXPIRED', '기간 만료'],
  ])('%s 초안은 거절 버튼이 없다', (code, name) => {
    const html = render({
      status: { code, name, description: '' },
      rejectedAt: code === 'REJECTED' ? '2026-11-02T03:00:00Z' : null,
    });
    expect(html).not.toContain('초안 거절');
    expect(html).toContain('새로고침');
    if (code === 'REJECTED') expect(html).toContain('거절 시각');
  });

  it('부족한 입력이 없으면 그 절을 그리지 않는다', () => {
    expect(render({ missingRequiredInputs: [] })).not.toContain('더 넣어야 할 것');
  });

  it('생성 중이면 결과 확인 버튼을, 실패면 실패 안내를 보인다', () => {
    const generating = render({
      status: { code: 'GENERATING', name: '생성 중', description: '만들고 있습니다.' },
    });
    expect(generating).toMatch(/<button[^>]*>결과 확인<\/button>/);
    expect(generating).not.toMatch(/<button[^>]*>생성 시작<\/button>/);

    const failed = render({
      status: { code: 'FAILED', name: '생성 실패', description: '실패했습니다.' },
      failureNotice: '초안을 만들지 못했습니다. 새 초안을 요청해 주세요.',
    });
    expect(failed).toContain('초안을 만들지 못했습니다. 새 초안을 요청해 주세요.');
    expect(failed).not.toMatch(/<button[^>]*>(결과 확인|생성 시작)<\/button>/);
  });

  it('검토 대기면 제안 · 사진 대체 텍스트 · 확인할 사실 · 표현 경고를 평문으로 보인다', () => {
    const html = render({
      status: { code: 'READY', name: '검토 대기', description: '검토해 주세요.' },
      result: {
        suggestion: {
          name: '린넨 생활한복 저고리',
          description: '가벼운 린넨 저고리<script>',
          searchTags: ['저고리', '린넨'],
          seoTitle: null,
          seoDescription: '',
          imageAlts: [{ index: 0, altText: '아이보리 린넨 저고리 정면' }],
        },
        unconfirmedFacts: [
          { code: 'MATERIAL', name: '소재', description: '소재를 확인해 주세요.' },
        ],
        warnings: [
          {
            code: 'MUST_AVOID_USED',
            name: '제외 표현 사용',
            description: '제안에 쓰지 않을 표현이 있습니다.',
            index: 0,
          },
        ],
      },
    });
    expect(html).toContain('AI 제안');
    expect(html).toContain('린넨 생활한복 저고리');
    expect(html).toContain('가벼운 린넨 저고리&lt;script&gt;');
    expect(html).toContain('저고리, 린넨');
    expect(html).not.toContain('검색 노출 제목');
    expect(html).not.toContain('검색 노출 설명');
    expect(html).toContain('대표 사진: 아이보리 린넨 저고리 정면');
    expect(html).toContain('직접 확인해야 할 사실');
    expect(html).toContain('제외 표현 사용</span> &quot;최고&quot;');
    expect(html).not.toMatch(/<button[^>]*>(결과 확인|생성 시작)<\/button>/);
  });

  it('검색 태그 · 검색 노출 제목 · 설명 칸에는 "상품에 저장되지 않는 참고 정보" 를 적고 상품명 · 설명 칸에는 적지 않는다', () => {
    const html = render(readyDraftFixture());
    expect(html.match(new RegExp(REFERENCE_ONLY, 'g'))).toHaveLength(3);
    for (const label of ['상품명', '상품 설명']) {
      const row = html.match(new RegExp(`<dt[^>]*>${label}</dt><dd[^>]*>.*?</dd>`))?.[0] ?? '';
      expect(row).not.toContain(REFERENCE_ONLY);
    }
  });
});

describe('다시 만들기 · 상품으로 등록하기(#360 PR1)', () => {
  const linkTo = (draftId: string) =>
    new RegExp(`<a[^>]*href="/products/drafts/${draftId}/apply"[^>]*>상품으로 등록하기</a>`);

  it('검토 대기면 "상품으로 등록하기" 링크와 "n / 3회 만들었습니다" · 다시 만들기 버튼이 보인다', () => {
    const html = render(readyDraftFixture({ generationNo: 2 }));
    expect(html).toMatch(linkTo('4611686018427387904'));
    expect(html).toContain('2 / 3회 만들었습니다.');
    expect(html).toMatch(/<button[^>]*>다시 만들기<\/button>/);
    // 화면 글자에는 초안 아이디가 보이지 않는다 — 주소(href)에만 있다
    expect(html.replace(/href="[^"]*"/g, '')).not.toContain('4611686018427387904');
  });

  it('더 만들 수 없으면(회차 소진) 다시 만들기 버튼 없이 그 사실을 안내하고 등록 링크는 남는다', () => {
    const html = render(readyDraftFixture({ generationNo: 3, regenerationAvailable: false }));
    expect(html).toContain('3 / 3회 만들었습니다. 지금은 다시 만들 수 없습니다.');
    expect(html).not.toMatch(/<button[^>]*>다시 만들기<\/button>/);
    expect(html).toMatch(linkTo('4611686018427387904'));
  });

  it('실패면 다시 만들 수 있을 때만 버튼이 보이고 등록 링크는 없다', () => {
    const failed = {
      status: { code: 'FAILED', name: '생성 실패', description: '실패했습니다.' },
      generationNo: 1,
    };
    const available = render(draftFixture({ ...failed, regenerationAvailable: true }));
    expect(available).toMatch(/<button[^>]*>다시 만들기<\/button>/);
    expect(available).toContain('1 / 3회 만들었습니다.');
    expect(available).not.toContain('상품으로 등록하기');
    const unavailable = render(draftFixture({ ...failed, regenerationAvailable: false }));
    expect(unavailable).not.toMatch(/<button[^>]*>다시 만들기<\/button>/);
  });

  it.each([
    ['REQUESTED', '생성 대기'],
    ['GENERATING', '생성 중'],
    ['REJECTED', '거절'],
    ['EXPIRED', '기간 만료'],
  ])('%s 초안에는 등록 링크 · 다시 만들기 · 회차 안내가 없다', (code, name) => {
    const html = render(
      draftFixture({
        status: { code, name, description: '' },
        generationNo: 1,
        regenerationAvailable: true,
      }),
    );
    expect(html).not.toContain('상품으로 등록하기');
    expect(html).not.toContain('기존 상품에 적용하기');
    expect(html).not.toMatch(/<button[^>]*>다시 만들기<\/button>/);
    expect(html).not.toContain('회 만들었습니다');
  });

  it('적용한 초안은 적용한 상품으로 가는 링크만 보인다(새 상품 · 기존 상품 어느 쪽이든)', () => {
    const html = render(
      draftFixture({
        status: { code: 'APPLIED', name: '적용 완료', description: '' },
        generationNo: 1,
        appliedProductId: '4611686018427387906',
      }),
    );
    expect(html).toMatch(
      /<a[^>]*href="\/products\/4611686018427387906"[^>]*>적용한 상품 보기<\/a>/,
    );
    expect(html).not.toContain('만든 상품 보기');
    expect(html).not.toContain('상품으로 등록하기');
    expect(html).not.toContain('기존 상품에 적용하기');
    expect(html).not.toMatch(/<button[^>]*>다시 만들기<\/button>/);
  });
});

describe('기존 상품에 적용하기(#360 PR2)', () => {
  const linkTo = (draftId: string) =>
    new RegExp(
      `<a[^>]*href="/products/drafts/${draftId}/apply-to-product"[^>]*>기존 상품에 적용하기</a>`,
    );

  it('검토 대기면 "상품으로 등록하기" 옆에 "기존 상품에 적용하기" 링크가 있다', () => {
    const html = render(readyDraftFixture());
    expect(html).toMatch(linkTo('4611686018427387904'));
    expect(html.indexOf('>상품으로 등록하기<')).toBeLessThan(
      html.indexOf('>기존 상품에 적용하기<'),
    );
  });

  it('실패 초안에는 기존 상품 적용 링크가 없다(적용됨 · 생성 전은 위에서 본다)', () => {
    const failed = render(
      draftFixture({
        status: { code: 'FAILED', name: '생성 실패', description: '' },
        generationNo: 1,
      }),
    );
    expect(failed).not.toMatch(linkTo('4611686018427387904'));
  });
});
