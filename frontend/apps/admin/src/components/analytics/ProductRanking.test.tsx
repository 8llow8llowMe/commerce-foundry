import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { ProductName } from '@/lib/analytics/product-names';
import { rankingRows } from '@/lib/analytics/series';
import { ProductRanking } from './ProductRanking';

describe('ProductRanking', () => {
  const rows = rankingRows([
    { productId: '11', views: 1200 },
    { productId: '12', views: 300 },
    { productId: '13', views: 300 },
  ]);
  const names = new Map<string, ProductName>([
    ['11', { kind: 'ok', name: '여름 저고리' }],
    ['12', { kind: 'missing' }],
  ]);

  it('순위 · 이름(상세 링크) · 조회수 · 1위 대비 막대를 그리고, 고른 줄을 표시한다', () => {
    const html = renderToStaticMarkup(
      <ProductRanking rows={rows} names={names} selectedId="11" onSelect={() => undefined} />,
    );
    expect(html).toContain('href="/products/11"');
    expect(html).toContain('여름 저고리');
    expect(html).toContain('1,200');
    expect(html).toContain('width:100%');
    expect(html).toContain('width:25%');
    expect(html).toContain('aria-pressed="true"');
    expect(html).toContain('aria-label="여름 저고리 일별 추이 보기"');
    // 같은 조회수는 같은 순위
    expect(html.match(/>2<\/td>/g)).toHaveLength(2);
  });

  it('없는 상품은 링크 없이 "상품 {아이디}" 와 이유, 아직 못 읽은 이름은 불러오는 중이다', () => {
    const html = renderToStaticMarkup(
      <ProductRanking rows={rows} names={names} selectedId="11" onSelect={() => undefined} />,
    );
    expect(html).not.toContain('href="/products/12"');
    expect(html).toContain('상품 12');
    expect(html).toContain('삭제됐거나 찾을 수 없음');
    expect(html).toContain('href="/products/13"');
    expect(html).toContain('이름 불러오는 중…');
  });
});
