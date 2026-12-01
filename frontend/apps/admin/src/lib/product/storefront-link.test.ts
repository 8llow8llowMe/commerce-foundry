import { describe, expect, it } from 'vitest';
import { storefrontProductLink } from './storefront-link';

const product = { productId: '4611686018427387904', visible: true };

describe('storefrontProductLink', () => {
  it.each(['https://shop.example.test/', 'http://localhost:3000', 'https://en.example.test'])(
    '설정된 호스트의 정식 상품 경로로 연결한다 (%s)',
    (configured) => {
      expect(storefrontProductLink(product, configured)).toEqual({
        kind: 'link',
        href: `${new URL(configured).origin}/products/${product.productId}`,
      });
    },
  );

  it.each([
    'javascript:alert(1)',
    '//shop.example.test',
    'https://shop.example.test/path',
    'https://shop.example.test/one/..',
    'https://shop.example.test?param=1',
    'https://shop.example.test/#',
    'https://user:pass@shop.example.test',
    'https://@shop.example.test',
    'https://example.test\\evil.example.test',
    'https://shop.exa\nmple.test',
    'https://',
  ])('설정값이 정식 HTTP(S) origin이 아니면 링크를 만들지 않는다 (%s)', (configured) => {
    expect(storefrontProductLink(product, configured)).toEqual({ kind: 'invalidOrigin' });
  });

  it('주소 미설정, 숨긴 상품, 유효하지 않은 상품 아이디를 구분한다', () => {
    expect(storefrontProductLink(product, undefined)).toEqual({ kind: 'missing' });
    expect(storefrontProductLink(product, ' ')).toEqual({ kind: 'missing' });
    expect(
      storefrontProductLink({ ...product, visible: false }, 'https://shop.example.test'),
    ).toEqual({
      kind: 'hidden',
    });
    for (const productId of ['12/3', '0', '9223372036854775808']) {
      expect(storefrontProductLink({ ...product, productId }, 'https://shop.example.test')).toEqual(
        {
          kind: 'invalidProduct',
        },
      );
    }
  });
});
