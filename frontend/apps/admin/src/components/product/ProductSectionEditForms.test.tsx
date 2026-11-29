import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import type { CategoryNode } from '@/lib/category/types';
import { adminProduct } from '@/lib/product/test-fixtures';
import { ProductCategoriesEditForm } from './ProductCategoriesEditForm';
import type { AdminContentBlock, AdminProductMedia } from '@/lib/product/detail';
import { ProductContentBlocksEditForm } from './ProductContentBlocksEditForm';
import { ProductCustomOrderEditForm } from './ProductCustomOrderEditForm';
import { ProductImagesEditForm } from './ProductImagesEditForm';
import { ProductPricingEditForm } from './ProductPricingEditForm';

vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));

const saveDisabled = /<button(?=[^>]*type="submit")(?=[^>]*disabled="")[^>]*>저장<\/button>/;

describe('섹션 수정 화면(#29)', () => {
  it('가격 — 서버 금액을 입력 칸에 채우고 바뀐 것이 없으면 저장을 막는다', () => {
    const html = renderToStaticMarkup(<ProductPricingEditForm product={adminProduct()} />);
    expect(html).toContain('value="129000"');
    expect(html).toContain('value="159000"');
    expect(html).toContain('지금 판매가 129,000원');
    expect(html).toMatch(saveDisabled);
    expect(html).toContain(`href="/products/${adminProduct().productId}"`);
  });

  it('카테고리 — 트리에 없는 연결을 알리고 저장할 수 있게 둔다', () => {
    const categories = [
      { categoryId: '101', name: '상의', visible: true, children: [] },
    ] as unknown as CategoryNode[];
    const html = renderToStaticMarkup(
      <ProductCategoriesEditForm product={adminProduct()} categories={categories} />,
    );
    expect(html).toContain('연결된 카테고리 1개를 카테고리 목록에서 찾을 수 없습니다');
    expect(html).not.toMatch(saveDisabled);
  });

  it('이미지 — 기존 대표 이미지를 보이고 영상은 그대로 남는다고 알린다', () => {
    const html = renderToStaticMarkup(<ProductImagesEditForm product={adminProduct()} />);
    expect(html).toContain('src="https://img.test/thumb.jpg"');
    expect(html).toContain('영상 1개는 이 화면에서 바꾸지 않고 그대로 남습니다.');
    expect(html).toContain('value="정면"');
    expect(html).toMatch(saveDisabled);
  });

  it('맞춤 제작 — 저장한 항목의 키는 읽기 전용이다', () => {
    const html = renderToStaticMarkup(
      <ProductCustomOrderEditForm
        product={adminProduct({
          customOrderFields: [
            {
              fieldKey: 'chest',
              label: '가슴둘레',
              inputType: { code: 'NUMBER', name: '숫자', description: '' },
              unit: 'cm',
              required: true,
              minValue: null,
              maxValue: null,
              stepValue: null,
              helpText: null,
              displayOrder: 0,
            },
          ],
        })}
      />,
    );
    expect(html).toMatch(/<input(?=[^>]*value="chest")(?=[^>]*readOnly="")[^>]*>/);
    expect(html).toContain('입력 항목 1개');
    expect(html).toMatch(saveDisabled);
  });

  describe('상세 콘텐츠(#826)', () => {
    const gallery = (imageId: string): AdminProductMedia => ({
      imageId,
      imageType: { code: 'GALLERY', name: '추가', description: '' },
      url: `https://img.test/${imageId}.jpg`,
      width: 800,
      height: 800,
      altText: null,
      displayOrder: 2,
      posterUrl: null,
    });
    const block = (patch: Partial<AdminContentBlock>): AdminContentBlock => ({
      blockId: '7001',
      type: { code: 'CRAFT', name: '제작 공정', description: '' },
      displayOrder: 1,
      title: '손바느질 깃',
      titleEn: null,
      bodyHtml: '<p>본문</p>',
      bodyHtmlEn: null,
      images: [],
      fit: null,
      ...patch,
    });
    const render = (product = adminProduct()) =>
      renderToStaticMarkup(<ProductContentBlocksEditForm product={product} />);

    it('블록이 없으면 안내하고 더하기만 있다 — 저장은 막혀 있다', () => {
      const html = render();
      expect(html).toContain('등록된 상세 콘텐츠가 없습니다.');
      expect(html).toContain('상세 콘텐츠 0개 (10개까지)');
      expect(html).toContain('상세 콘텐츠 더하기');
      expect(html).toMatch(saveDisabled);
      expect(html).toContain('저장할 때 허용되지 않은 태그');
    });

    it('갤러리가 비면 이미지 수정으로 안내한다 — 대표 · 영상은 고르는 목록에 없다', () => {
      const html = render(adminProduct({ contentBlocks: [block({})] }));
      expect(html).toContain('고를 수 있는 추가 이미지가 없습니다.');
      expect(html).toContain(`href="/products/${adminProduct().productId}/edit/images"`);
      expect(html).not.toContain('thumb.jpg');
    });

    it('갤러리 썸네일을 체크 목록으로 보이고 고른 순서를 표시한다', () => {
      const html = render(
        adminProduct({
          images: [...adminProduct().images, gallery('601'), gallery('602'), gallery('603')],
          contentBlocks: [block({ images: [gallery('602'), gallery('601')] })],
        }),
      );
      expect(html).toContain('src="https://img.test/601.jpg"');
      expect(html).toContain('이미지 (선택, 2 / 4장');
      expect(html).toContain('1번째');
      expect(html).toContain('2번째');
      expect(html).toContain('고르기');
      expect(html).not.toContain('src="https://img.test/clip.mp4"');
    });

    it('유형은 한글 이름으로 고르고 FIT 블록에만 착용 정보 칸이 있다', () => {
      const plain = render(adminProduct({ contentBlocks: [block({})] }));
      for (const label of ['제작 공정', '소재', '체형별 착용 정보']) {
        expect(plain).toContain(`>${label}</option>`);
      }
      expect(plain).not.toContain('착용 정보 (모델이 입은 모습)');
      expect(plain).not.toContain('>FIT<');

      const fit = render(
        adminProduct({
          contentBlocks: [
            block({
              type: { code: 'FIT', name: '체형별 착용 정보', description: '' },
              fit: { modelHeightCm: 165, wornSize: 'M', note: '한 치수 크게', noteEn: null },
            }),
          ],
        }),
      );
      expect(fit).toContain('착용 정보 (모델이 입은 모습)');
      expect(fit).toContain('value="165"');
      expect(fit).toContain('value="한 치수 크게"');
    });

    it('순서 바꾸기 · 지우기 버튼에 이름이 있고 처음 · 끝은 막는다', () => {
      const html = render(
        adminProduct({
          contentBlocks: [block({ blockId: '1' }), block({ blockId: '2', title: '두 번째' })],
        }),
      );
      expect(html).toMatch(
        /<button(?=[^>]*disabled="")(?=[^>]*aria-label="상세 콘텐츠 1 위로 옮기기")[^>]*>/,
      );
      expect(html).toMatch(
        /<button(?=[^>]*disabled="")(?=[^>]*aria-label="상세 콘텐츠 2 아래로 옮기기")[^>]*>/,
      );
      expect(html).toContain('aria-label="상세 콘텐츠 2 지우기"');
    });

    it('블록이 10개면 더하기를 막는다', () => {
      const ten = Array.from({ length: 10 }, (_, i) => block({ blockId: `${i + 1}` }));
      const html = render(adminProduct({ contentBlocks: ten }));
      expect(html).toMatch(/<button[^>]*disabled=""[^>]*>상세 콘텐츠 더하기<\/button>/);
    });
  });
});
