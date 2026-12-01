import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import ProductCreatePage from '@/app/(console)/products/new/page';
import { emptyProductForm } from '@/lib/product/create';
import { PRODUCT_NEW_TOUR } from '@/lib/tour/tours';
import { afterProductCreated, handOffValid, ProductCreateForm } from './ProductCreateForm';

vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));

/** 서버 렌더는 effect 를 돌리지 않아 카테고리가 늘 불러오는 중이다 — 불러온 뒤 화면은 카테고리 초기 상태만 바꿔 그린다 */
const categoriesLoaded = vi.hoisted(() => ({ value: false }));
vi.mock('react', async (importOriginal) => {
  const react = await importOriginal<typeof import('react')>();
  const useState = ((initial: unknown) =>
    react.useState(
      categoriesLoaded.value &&
        typeof initial === 'object' &&
        (initial as { kind?: unknown } | null)?.kind === 'loading'
        ? { kind: 'ok', rows: [] }
        : initial,
    )) as typeof react.useState;
  return { ...react, default: { ...react, useState }, useState };
});

const render = (loaded: boolean) => {
  categoriesLoaded.value = loaded;
  return renderToStaticMarkup(<ProductCreateForm />);
};

describe('ProductCreateForm', () => {
  it('일반 등록 화면에는 서식 편집기를 띄우고 AI 초안 적용에는 HTML 입력을 남긴다', () => {
    const standalone = renderToStaticMarkup(<ProductCreatePage />);
    expect(standalone).toContain('contentEditable="false"');
    expect(standalone).toContain('상세 설명 서식');
    expect(standalone).not.toContain('상세 설명 HTML (선택)');

    const draftApply = renderToStaticMarkup(<ProductCreateForm onValid={vi.fn()} />);
    expect(draftApply).not.toContain('contentEditable');
    expect(draftApply).toContain('상세 설명 HTML (선택)');
  });

  it('수동 등록의 첫 숨김 상태는 오류 색 없이 안내로 표시한다', () => {
    const html = renderToStaticMarkup(<ProductCreatePage />);
    const note = html.match(/<p[^>]*role="status"[^>]*>노출이 꺼져 있습니다[^<]*<\/p>/)?.[0];
    expect(note).toContain('border-border');
    expect(note).toContain('bg-muted');
    expect(note).not.toContain('danger');
    expect(html).not.toContain('<dialog');
  });

  it('카테고리를 불러오면 상품 등록 투어(#228 product-new-v2)가 가리키는 앵커를 모두 한 번씩 정의 순서로 단다', () => {
    const anchors = [...render(true).matchAll(/data-tour="([^"]+)"/g)].map((match) => match[1]);
    // 정의와 폼이 어긋나면 필수 요소가 없어 투어가 시작하지 않는다 — 폼에 없는 앵커 · 정의에 없는 앵커 둘 다 잡는다
    expect(anchors).toEqual(PRODUCT_NEW_TOUR.steps.map((step) => step.target));
  });

  it('카테고리를 불러오는 중(권한 확인 전)에는 앵커를 달지 않는다 — 투어가 403 권한 안내 위에 남지 않게', () => {
    expect(render(false)).not.toContain('data-tour');
  });

  it('이미지 업로드 칸(BE #9 F2)은 투어의 이미지 단계가 가리킨다', () => {
    const html = render(true);
    const imageSection = html.match(/<section[^>]*>(?:(?!<\/section>).)*type="file"/s)?.[0] ?? '';
    expect(imageSection).toMatch(/^<section[^>]*data-tour="product-images"/);
  });

  it('대표 이미지 업로드 칸을 켜 두고 추가 이미지 칸을 더할 수 있다', () => {
    const html = render(false);
    expect(html).toMatch(/<input(?=[^>]*type="file")(?![^>]*disabled="")[^>]*>/);
    expect(html).toContain('대표 이미지 (선택)');
    expect(html).toContain('추가 이미지 칸 더하기');
    expect(html).not.toContain('서버 기능이 준비되면 열립니다');
  });

  it('AI 초안으로 시작하는 링크(#360)를 둔다', () => {
    expect(render(false)).toMatch(
      /<a[^>]*href="\/products\/drafts\/new"[^>]*>AI 초안으로 시작<\/a>/,
    );
  });

  it('맞춤 제작은 꺼진 채 항목 없이 시작하고 등록 화면에서 켜고 항목을 더할 수 있다', () => {
    const html = render(true);
    expect(html).toContain('맞춤 제작 (선택)');
    expect(html).toContain('맞춤 제작 상품 — 켜면 고객이 주문할 때 아래 항목을 입력합니다');
    expect(html).toContain('입력 항목이 없습니다.');
    expect(html).toContain('입력 항목 더하기');
  });

  it('등록에 성공하면 시작 체크리스트(#358) 업무 상태를 다시 읽게 한 뒤 상세로 옮긴다 — 화면에서 완료로 바꾸지 않는다', () => {
    const order: string[] = [];
    const tasks = { invalidate: vi.fn(() => order.push('invalidate')) };
    const replace = vi.fn((href: string) => order.push(href));
    afterProductCreated(
      { product: { productId: '42' }, descriptionHtmlSanitized: false } as Parameters<
        typeof afterProductCreated
      >[0],
      replace,
      tasks,
    );
    expect(order).toEqual(['invalidate', '/products/42']);
  });

  describe('검증 통과 본문의 갈림(handOffValid)', () => {
    const request = { name: '린넨 저고리' } as Parameters<typeof handOffValid>[0];

    it('onValid 가 있으면 본문을 넘기고 true — 폼은 등록 API 를 부르지 않는다', () => {
      const onValid = vi.fn();
      expect(handOffValid(request, onValid)).toBe(true);
      expect(onValid).toHaveBeenCalledTimes(1);
      expect(onValid).toHaveBeenCalledWith(request);
    });

    it('onValid 가 없으면 false — 기존 등록 화면처럼 이 폼이 등록 API 를 부른다', () => {
      expect(handOffValid(request, undefined)).toBe(false);
    });
  });

  describe('선택 props(AI 초안 적용 #360 이 재사용) — 안 주면 기존 등록 화면 그대로', () => {
    const renderWith = (props: Parameters<typeof ProductCreateForm>[0]) => {
      categoriesLoaded.value = true;
      return renderToStaticMarkup(<ProductCreateForm {...props} />);
    };

    it('props 없이는 기본 머리 · 이미지 칸 · 등록 버튼 · 취소 링크가 그대로다', () => {
      const html = render(true);
      expect(html).toContain('href="/shipping-policies/domestic"');
      expect(html).toContain('같은 내용으로 두 번 등록하면 상품이 두 개 생깁니다.');
      expect(html).toContain('type="file"');
      expect(html).toMatch(/<button[^>]*type="submit"[^>]*>상품 등록<\/button>/);
      expect(html).toMatch(/<a[^>]*href="\/products"[^>]*>취소<\/a>/);
      expect(html).toContain('aria-labelledby=');
      expect(html).not.toContain('aria-label="상품 정보"');
    });

    it('initialForm 으로 처음 값을 정하고 initialErrors 를 처음부터 보인다', () => {
      const html = renderWith({
        initialForm: { ...emptyProductForm(), name: '초안 상품명' },
        initialErrors: { name: ['상품명 오류'] },
      });
      expect(html).toMatch(/<input[^>]*value="초안 상품명"/);
      expect(html).toContain('상품명 오류');
    });

    it('header · imagesSection · submitLabel · cancel · fieldExtras 로 해당 자리만 바꾼다', () => {
      const html = renderWith({
        header: <p>바꾼 머리</p>,
        imagesSection: <section>바꾼 이미지 칸</section>,
        submitLabel: '다음',
        cancel: <span>바꾼 취소</span>,
        fieldExtras: {
          afterName: (field) => <i>이름 아래 {field.value || '(빈 칸)'}</i>,
          afterDescription: () => <i>설명 아래</i>,
        },
      });
      expect(html).toContain('바꾼 머리');
      expect(html).not.toContain('같은 내용으로 두 번 등록하면');
      expect(html).toContain('바꾼 이미지 칸');
      expect(html).not.toContain('type="file"');
      expect(html).toMatch(/<button[^>]*type="submit"[^>]*>다음<\/button>/);
      expect(html).toContain('바꾼 취소');
      expect(html).not.toMatch(/<a[^>]*href="\/products"[^>]*>취소<\/a>/);
      expect(html).toContain('이름 아래 (빈 칸)');
      expect(html).toContain('설명 아래');
      expect(html).toContain('aria-label="상품 정보"');
      expect(html).not.toContain('aria-labelledby=');
    });
  });
});
