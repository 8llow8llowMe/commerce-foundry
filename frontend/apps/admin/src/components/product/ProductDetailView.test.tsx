import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { storefrontProductLink } from '@/lib/product/storefront-link';
import { adminProduct } from '@/lib/product/test-fixtures';
import { helpTopicFor } from '@/lib/tour/tours';
import { ProductDetailView } from './ProductDetailView';

vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn(), refresh: vi.fn() }) }));

const render = (product = adminProduct(), origin?: string) =>
  renderToStaticMarkup(
    <ProductDetailView
      product={product}
      categories={null}
      customerLink={storefrontProductLink(product, origin)}
    />,
  );

describe('ProductDetailView', () => {
  it('상품 상세 투어(#228 product-detail-v1)가 가리키는 앵커를 모두 한 번씩 정의 순서로 단다', () => {
    const anchors = [...render().matchAll(/data-tour="([^"]+)"/g)].map((match) => match[1]);
    expect(anchors).toEqual(helpTopicFor('/products/42').tour?.steps.map((step) => step.target));
  });

  it('공개된 판매 종료 상품은 고객 화면 링크와 주문 불가 안내를 함께 표시한다', () => {
    const html = render(
      adminProduct({
        visible: true,
        saleStatus: { code: 'STOP_SELLING', name: '판매 종료', description: '' },
      }),
      'https://en.example.test/',
    );
    expect(html).toContain('href="https://en.example.test/products/4611686018427387904"');
    expect(html).toMatch(
      /<a[^>]*target="_blank"[^>]*rel="noopener noreferrer"[^>]*>고객 화면에서 보기/,
    );
    expect(html).toContain('판매가 종료되어 주문할 수 없습니다.');
  });

  it('숨김이나 스토어 주소 설정 문제는 각각 안내하고 고객 화면 링크를 열지 않는다', () => {
    const cases = [
      [render(adminProduct(), 'https://shop.example.test'), '스토어 노출이 꺼져 있어'],
      [render(adminProduct({ visible: true })), '스토어 주소를 설정하면'],
      [
        render(adminProduct({ visible: true }), 'https://shop.example.test/path'),
        '스토어 주소 설정을 확인해 주세요',
      ],
    ] as const;
    for (const [html, message] of cases) {
      expect(html).toContain(message);
      expect(html).not.toMatch(/<a[^>]*>고객 화면에서 보기/);
      expect(html).not.toContain('https://shop.example.test/path');
    }
  });

  it('숨긴 상품의 저장된 상태 · 가격을 서버 이름과 formatMoney 로 보인다', () => {
    const html = render();
    expect(html).toContain('테스트 저고리');
    expect(html).toContain('title="판매 중인 상품"');
    expect(html).toContain('>판매중<');
    expect(html).toContain('숨김');
    expect(html).toContain('129,000원');
    expect(html).toContain('159,000원');
    expect(html).toContain('제한 없음');
    expect(html).toContain('카테고리 이름을 불러오지 못했습니다.');
  });

  it('아이디 · 코드 원문을 보이지 않는다(#305)', () => {
    const html = render();
    for (const raw of ['4611686018427387904', '9001', 'ON_SALE', 'STOP_SELLING', 'THUMBNAIL']) {
      // 상품 아이디는 관련 화면 링크(href)에만 있다
      expect(html.replaceAll(/href="[^"]*"/g, '')).not.toContain(raw);
    }
  });

  it('옵션 영문 이름을 보이고 번역이 없는 옵션에는 그리지 않는다(#707)', () => {
    const html = render();
    expect(html).toMatch(/색상<span lang="en"[^>]*>\/ Color<\/span>/);
    expect(html).toMatch(/쪽빛<span lang="en"[^>]*>\/ Indigo<\/span>/);
    expect(html).not.toMatch(/사이즈<span lang="en"/);
    expect(html.match(/lang="en"/g)).toHaveLength(2);
  });

  it('은퇴 옵션 · 판매 종료 SKU 를 표시한다', () => {
    const html = render();
    expect(html).toContain('(사용 안 함)');
    expect(html).toContain('색상: 쪽빛 · 사이즈: L');
    expect(html).toContain('(사용 안 하는 옵션)');
    expect(html).toContain('>판매 종료<');
    expect(html).toContain('5,000원');
    expect(html).toContain('450g');
  });

  it('영상은 포스터와 함께 video 로, 이미지는 img 로 그린다', () => {
    const html = render();
    expect(html).toContain('<video src="https://img.test/clip.mp4"');
    expect(html).toContain('poster="https://img.test/poster.jpg"');
    expect(html).toContain('src="https://img.test/thumb.jpg" alt="정면"');
  });

  it('상세 설명 HTML 은 정제해서 넣는다', () => {
    const html = render(
      adminProduct({
        descriptionHtml: '<p onclick="x()">소재</p><script>alert(1)</script>',
      }),
    );
    expect(html).toContain('<p>소재</p>');
    expect(html).not.toContain('<script>');
    expect(html).not.toContain('onclick');
    expect(render(adminProduct({ descriptionHtml: null }))).toContain('상세 설명이 없습니다.');
  });

  it('프리오더 · 맞춤 제작 설정과 입력 항목을 보인다', () => {
    const html = render(
      adminProduct({
        preorder: true,
        expectedShipDate: '2026-11-20',
        customOrder: true,
        customOrderLeadTimeDays: 14,
        customOrderNotice: '치수를 확인해 주세요',
        customOrderFields: [
          {
            fieldKey: 'chest_raw_key',
            label: '가슴둘레',
            inputType: { code: 'NUMBER', name: '숫자', description: '숫자 입력' },
            unit: 'cm',
            required: true,
            minValue: 70,
            maxValue: 130,
            stepValue: null,
            helpText: '겨드랑이 아래를 잽니다',
            displayOrder: 0,
          },
        ],
      }),
    );
    expect(html).toContain('2026. 11. 20.');
    expect(html).toContain('14일');
    expect(html).toContain('치수를 확인해 주세요');
    expect(html).toContain('가슴둘레');
    expect(html).toContain('70 ~ 130 cm');
    expect(html).toContain('겨드랑이 아래를 잽니다');
    expect(html).not.toContain('chest_raw_key');
  });

  it('재고 · 원가 · 사이즈표 링크는 숨긴 상품에도 있다(#837)', () => {
    const hidden = render();
    expect(hidden).toContain('href="/stocks/4611686018427387904"');
    expect(hidden).toContain('href="/sku-costs/4611686018427387904"');
    expect(hidden).toContain('href="/size-charts/4611686018427387904"');
    const shown = render(adminProduct({ visible: true }));
    expect(shown).toContain('href="/stocks/4611686018427387904"');
    expect(shown).toContain('href="/sku-costs/4611686018427387904"');
  });

  it('맨 아래에 되돌릴 수 없다는 안내와 판매 중지 · 삭제 버튼을 둔다(#29) — 확인 단계는 누른 뒤에 연다', () => {
    const html = render();
    expect(html).toContain('판매 중지 · 삭제');
    expect(html).toContain('되돌릴 수 없습니다.');
    expect(html).toContain('판매 중지 · 삭제…');
    expect(html).not.toContain('판매 중지하고 삭제<');
  });

  it('구역별 수정 화면으로 가는 링크를 단다(#29)', () => {
    const html = render(adminProduct());
    const id = adminProduct().productId;
    for (const section of [
      'pricing',
      'categories',
      'images',
      'options',
      'custom-order',
      'content-blocks',
    ]) {
      expect(html).toContain(`href="/products/${id}/edit/${section}"`);
    }
    expect(html).toContain('>상세 콘텐츠 수정<');
    expect(html).toContain(`href="/products/${id}/edit"`);
  });

  it('상세 콘텐츠가 없으면 없다고 알린다(#826)', () => {
    expect(render()).toContain('등록된 상세 콘텐츠가 없습니다.');
  });

  it('상세 콘텐츠는 순서대로 유형 · 제목 · 이미지 수를 요약하고 코드 · 아이디 원문은 보이지 않는다(#826)', () => {
    const media = adminProduct().images[0]!;
    const html = render(
      adminProduct({
        contentBlocks: [
          {
            blockId: '7001',
            type: { code: 'CRAFT', name: '제작 공정', description: '' },
            displayOrder: 1,
            title: '손바느질 깃',
            titleEn: null,
            bodyHtml: null,
            bodyHtmlEn: null,
            images: [media, media],
            fit: null,
          },
          {
            blockId: '7002',
            type: { code: 'FIT', name: '체형별 착용 정보', description: '' },
            displayOrder: 2,
            title: '착용 모습',
            titleEn: null,
            bodyHtml: null,
            bodyHtmlEn: null,
            images: [],
            fit: { modelHeightCm: 165, wornSize: 'M', note: null, noteEn: null },
          },
        ],
      }),
    );
    expect(html).toMatch(
      /제작 공정 · 손바느질 깃 · 이미지 2장<\/li><li>체형별 착용 정보 · 착용 모습<\/li>/,
    );
    expect(html).not.toContain('등록된 상세 콘텐츠가 없습니다.');
    for (const raw of ['7001', '7002', '>CRAFT<', '>FIT<']) expect(html).not.toContain(raw);
  });
});
