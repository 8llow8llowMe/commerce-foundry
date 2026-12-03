import { describe, expect, it } from 'vitest';
import { isUnavailableCategoryLink, readUnavailableCategoryIds } from './category-availability';

const row = (categoryId: string, hasSellableProducts: boolean) => ({
  categoryId,
  hasSellableProducts,
});

describe('readUnavailableCategoryIds', () => {
  it('정상 응답에서 false만 반영하며 누락과 중복 충돌은 유지한다', () => {
    const unavailable = readUnavailableCategoryIds([
      row('1', false),
      row('2', true),
      row('3', false),
      row('3', true),
      row('4', false),
      row('4', false),
    ]);
    expect([...unavailable]).toEqual(['1', '4']);
  });

  it.each([[null], [{}], [[row('1', false), { categoryId: '2', hasSellableProducts: 'false' }]]])(
    '판정 형식이 어긋나면 적용하지 않는다 (%j)',
    (body) => expect(readUnavailableCategoryIds(body).size).toBe(0),
  );
});

describe('isUnavailableCategoryLink', () => {
  const unavailable = new Set(['42']);
  it.each([
    '/shop?category=42',
    '/ko/shop?category=42',
    '/shop/?sort=PRICE_ASC&category=42#catalog',
  ])('확인된 빈 카테고리의 내부 SHOP 링크를 식별한다 (%s)', (href) =>
    expect(isUnavailableCategoryLink(href, unavailable)).toBe(true),
  );

  it.each([
    '/shop',
    '/shop?category=43',
    '/shop?category=43&category=42',
    '/shop#?category=42',
    '/shop/featured?category=42',
    '/en/shop?category=42',
    'https://example.test/shop?category=42',
  ])('일반·다른 시장·외부의 링크는 유지한다 (%s)', (href) =>
    expect(isUnavailableCategoryLink(href, unavailable)).toBe(false),
  );
});
