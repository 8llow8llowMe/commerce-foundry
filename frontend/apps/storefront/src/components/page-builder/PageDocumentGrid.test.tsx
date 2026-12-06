import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { en } from '@/lib/i18n/dictionaries/en';
import { PageDocumentGrid } from './PageDocumentGrid';
import {
  fixtureLongWord,
  fixtureLookId,
  fixtureProductId,
  pageDocumentGridFixture,
} from './page-document-grid.fixture';

const spans = { desktopSpan: 12, mobileSpan: 12 };
const textBlock = (text: string, marks: unknown[] = []) => ({
  type: 'text',
  ...spans,
  runs: [{ text, marks }],
});
const group = (children: unknown[]) => ({ type: 'group', ...spans, children });
const documentJson = (blocks: unknown[]) => JSON.stringify({ schemaVersion: 1, blocks });
const render = (blocks: unknown[]) =>
  renderToStaticMarkup(
    <PageDocumentGrid {...pageDocumentGridFixture} documentJson={documentJson(blocks)} />,
  );

describe('PageDocumentGrid', () => {
  it('그룹 안팎에서 문서 순서를 지키고 기존 상품 카드와 룩 이미지를 서버 HTML에 그린다', () => {
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(() => {
      throw new Error('문서 렌더링 중 네트워크 요청');
    });
    try {
      const html = renderToStaticMarkup(
        <LocaleProvider locale="en" prefix="/en" dict={en}>
          <PageDocumentGrid {...pageDocumentGridFixture} />
        </LocaleProvider>,
      );
      expect(Array.from(html.matchAll(/data-block-type="([^"]+)"/g), (match) => match[1])).toEqual([
        'text',
        'product',
        'look',
        'group',
        'text',
        'group',
        'product',
        'look',
      ]);
      expect(html.match(/data-page-document-lanes/g)).toHaveLength(3);
      expect(html).toContain('style="--desktop-span:6;--mobile-span:12"');
      expect(html).toContain('style="--desktop-span:4;--mobile-span:12"');
      expect(html).toContain('style="--desktop-span:6;--mobile-span:6"');
      expect(html).toContain(fixtureLongWord);
      expect(html).toContain('<strong>가벼운 코튼</strong>');
      expect(html).toContain('<em>좁은 칸에서도 줄바꿈되는 긴 문구</em>');
      expect(html).toContain(`href="/en/products/${fixtureProductId}"`);
      expect(html).toContain(`data-reference-id="${fixtureProductId}"`);
      expect(html).toContain(`data-reference-id="${fixtureLookId}"`);
      expect(html).toContain('alt="코튼 셔츠 원피스 예시 이미지"');
      expect(html).toContain('코튼 셔츠 원피스');
      expect(html).toContain('₩79,000');
      expect(html).toContain('<picture>');
      expect(html).toContain('alt="셔츠 원피스와 가방을 연출한 예시 이미지"');
      expect(html).not.toContain('unknown-fixture');
      expect(fetch).not.toHaveBeenCalled();
    } finally {
      fetch.mockRestore();
    }
  });

  it('알 수 없는 블록을 빼고 허용된 평문과 서식만 그린다', () => {
    const html = render([
      {
        ...textBlock('<img src="https://example.invalid/injected">', ['bold', 'italic']),
        className: 'injected-class',
        style: { background: 'injected-style' },
        href: 'https://example.invalid/ignored',
        html: '<script>injected script</script>',
      },
      {
        type: 'unrecognized',
        ...spans,
        children: [textBlock('unknown child')],
        html: '<iframe title="unknown frame"></iframe>',
      },
      textBlock('안전한 다음 문구'),
    ]);
    expect(html).toContain(
      '<em><strong>&lt;img src=&quot;https://example.invalid/injected&quot;&gt;</strong></em>',
    );
    expect(html).toContain('안전한 다음 문구');
    expect(html.match(/data-block-type=/g)).toHaveLength(2);
    expect(html).not.toMatch(/<(img|iframe|script)|injected-(class|style)|unknown child|\/ignored/);
  });

  it('문장부호를 단어로 세지 않고 두 단어 이상인 연속 구절만 기울인다', () => {
    const html = render([
      textBlock('단어 · !', ['bold', 'italic']),
      textBlock('가벼운 · 코튼', ['italic']),
      {
        type: 'text',
        ...spans,
        runs: [
          { text: '봄', marks: ['italic'] },
          { text: ' · ', marks: ['italic'] },
          { text: 'cotton', marks: ['bold', 'italic'] },
          { text: ' / ', marks: [] },
          { text: 'linen', marks: ['italic'] },
        ],
      },
    ]).replaceAll('<!-- -->', '');
    expect(html).toContain('<p><strong>단어 · !</strong></p>');
    expect(html).toContain('<p><em>가벼운 · 코튼</em></p>');
    expect(html).toContain('<p><em>봄 · <strong>cotton</strong></em> / linen</p>');
  });

  it('잘못된 스팬, 텍스트 또는 참조는 건너뛰고 유효한 형제를 계속 그린다', () => {
    const productsById = new Map(pageDocumentGridFixture.productsById);
    const looksById = new Map(pageDocumentGridFixture.looksById);
    const findProduct = vi.spyOn(productsById, 'get');
    const findLook = vi.spyOn(looksById, 'get');
    const raw = documentJson([
      { ...textBlock('문자열 스팬'), desktopSpan: '6' },
      { ...textBlock('너무 넓은 스팬'), desktopSpan: 13 },
      { ...textBlock('분수 스팬'), mobileSpan: 5.5 },
      { ...textBlock('스팬 주입'), mobileSpan: '1;display:none' },
      textBlock('알 수 없는 서식', ['underline']),
      textBlock('중복 서식', ['bold', 'bold']),
      textBlock('x'.repeat(2049)),
      { type: 'text', ...spans, runs: [] },
      { type: 'group', ...spans, children: null },
      { type: 'product', ...spans, productId: 9007199254740992 },
      { type: 'look', ...spans, lookId: '9223372036854775808' },
      { type: 'look', ...spans, lookId: '01' },
      { ...textBlock('최소 스팬'), desktopSpan: 1, mobileSpan: 1 },
      null,
    ]);
    const html = renderToStaticMarkup(
      <PageDocumentGrid documentJson={raw} productsById={productsById} looksById={looksById} />,
    );
    expect(findProduct).not.toHaveBeenCalled();
    expect(findLook).not.toHaveBeenCalled();
    expect(html.match(/data-block-type=/g)).toHaveLength(1);
    expect(html).toContain('style="--desktop-span:1;--mobile-span:1"');
    expect(html).toContain('최소 스팬');
  });

  it('없는 참조와 빈 그룹을 생략하고 앞뒤 문구를 보존한다', () => {
    const html = render([
      textBlock('앞 문구'),
      { type: 'product', ...spans, productId: '9007199254740994' },
      group([{ type: 'look', ...spans, lookId: '9223372036854775806' }]),
      group([]),
      textBlock('뒤 문구'),
    ]);
    expect(html.match(/data-block-type=/g)).toHaveLength(2);
    expect(html).toMatch(/앞 문구.*뒤 문구/);
    expect(html).not.toMatch(/data-reference-id|<a\b|<img\b/);
  });

  it.each([
    '',
    '{"schemaVersion":1,',
    JSON.stringify({ schemaVersion: 2, blocks: [textBlock('미지원 버전 문구')] }),
    JSON.stringify({ schemaVersion: '1', blocks: [textBlock('문자열 버전 문구')] }),
    '{"schemaVersion":1,"blocks":{}}',
    '{"schemaVersion":1,"blocks":[]}',
    '[{"schemaVersion":1,"blocks":[]}]',
  ])('유효하지 않거나 빈 문서는 표시하지 않는다 (%s)', (raw) => {
    expect(renderToStaticMarkup(<PageDocumentGrid documentJson={raw} />)).toBe('');
  });

  it('원문 UTF-8 길이 65,536바이트를 경계로 제한한다', () => {
    const padded = (padding: string) =>
      documentJson([textBlock('한글'), { type: 'unknown', padding }]);
    const budget = 65_536 - Buffer.byteLength(padded(''));
    const padding = '가'.repeat(Math.floor(budget / 3)) + ' '.repeat(budget % 3);
    expect(Buffer.byteLength(padded(padding))).toBe(65_536);
    expect(renderToStaticMarkup(<PageDocumentGrid documentJson={padded(padding)} />)).toContain(
      '한글',
    );
    expect(renderToStaticMarkup(<PageDocumentGrid documentJson={padded(padding + '가')} />)).toBe(
      '',
    );
  });

  it('4단계까지 깊이 우선 순서로 그린다', () => {
    const html = render([
      group([group([group([group([textBlock('5단계 문구')]), textBlock('4단계 문구')])])]),
      textBlock('루트의 다음 문구'),
    ]);
    expect(html.match(/data-block-type="group"/g)).toHaveLength(3);
    expect(html).toMatch(/4단계 문구.*루트의 다음 문구/);
    expect(html).not.toContain('5단계 문구');
  });

  it('전체 블록 예산에 그룹과 건너뛴 항목도 센다', () => {
    const html = render([
      group(Array.from({ length: 57 }, () => textBlock('그룹 문구'))),
      null,
      textBlock('60번째 블록'),
      textBlock('61번째 블록'),
    ]);
    expect(html).toContain('60번째 블록');
    expect(html).not.toContain('61번째 블록');
  });
});
