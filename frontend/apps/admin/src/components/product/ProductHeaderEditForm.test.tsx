import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { adminProduct } from '@/lib/product/test-fixtures';
import { helpTopicFor } from '@/lib/tour/tours';
import { ProductHeaderEditForm } from './ProductHeaderEditForm';

vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));
vi.mock('@/lib/product/load-header-edit', () => ({ reloadProductHeaderEdit: vi.fn() }));

const initialDescription = '<p>소재 <strong>면</strong></p>';

describe('ProductHeaderEditForm', () => {
  it('상세의 값으로 칸을 채우고 바뀐 것이 없으면 저장을 막는다', () => {
    const html = renderToStaticMarkup(
      <ProductHeaderEditForm
        product={adminProduct({
          name: '쪽빛 저고리',
          nameEn: '  Indigo Jeogori  ',
          visible: true,
          descriptionHtml: '<p onclick="bad()">소재 <strong>면</strong></p>',
        })}
        initialDescriptionHtml={initialDescription}
      />,
    );
    expect(html).toContain('value="쪽빛 저고리"');
    expect(html).toContain('value="  Indigo Jeogori  "');
    expect(html).toContain('영문 상품명 (선택, 100자 이하)');
    expect(html).toContain('비워두면 영문 스토어에도 기본 상품명이 표시됩니다.');
    expect(html).toContain('value="가볍게 입는 저고리"');
    expect(html).toContain(initialDescription);
    expect(html).toContain('contentEditable="false"');
    expect(html).not.toContain('onclick');
    expect(html).toMatch(/<input(?=[^>]*type="checkbox")(?=[^>]*checked="")[^>]*>/);
    expect(html).toMatch(/<button(?=[^>]*type="submit")(?=[^>]*disabled="")[^>]*>저장<\/button>/);
    expect(html).toContain('바뀐 내용이 없습니다.');
  });

  it('카테고리 · 가격 · 옵션 · SKU · 이미지는 구역별 수정에서 바꾼다고 알린다', () => {
    const html = renderToStaticMarkup(
      <ProductHeaderEditForm
        product={adminProduct()}
        initialDescriptionHtml={initialDescription}
      />,
    );
    expect(html).toContain('맞춤 제작은 상품 상세의 구역별 수정에서 바꿉니다.');
    expect(html).not.toContain('type="file"');
    expect(html).toContain(`href="/products/${adminProduct().productId}"`);
  });

  it('상품 수정 투어(#228 product-edit-v1)가 가리키는 앵커를 모두 한 번씩 정의 순서로 단다', () => {
    const html = renderToStaticMarkup(
      <ProductHeaderEditForm
        product={adminProduct()}
        initialDescriptionHtml={initialDescription}
      />,
    );
    const anchors = [...html.matchAll(/data-tour="([^"]+)"/g)].map((match) => match[1]);
    const tour = helpTopicFor(`/products/${adminProduct().productId}/edit`).tour;
    expect(tour?.id).toBe('product-edit-v1');
    expect(anchors).toEqual(tour?.steps.map((step) => step.target));
  });
});
