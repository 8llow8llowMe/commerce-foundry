import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { en } from '@/lib/i18n/dictionaries/en';
import { ko } from '@/lib/i18n/dictionaries/ko';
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

  it.each([1, 2])('스키마 %d의 올바른 여백만 문서 순서와 지정 높이로 그린다', (schemaVersion) => {
    const spacer = { type: 'spacer', desktopSpan: 4, mobileSpan: 9, size: 'md' };
    const blocks = [
      textBlock('첫 문구'),
      spacer,
      { ...spacer, style: { height: '17px' } },
      group([
        { ...spacer, size: 'sm' },
        { ...spacer, size: 'constructor' },
        textBlock('그룹 문구'),
      ]),
      { ...spacer, size: 'lg' },
    ];
    const markup = renderToStaticMarkup(
      <PageDocumentGrid documentJson={JSON.stringify({ schemaVersion, blocks })} />,
    );

    expect(Array.from(markup.matchAll(/data-block-type="([^"]+)"/g), (match) => match[1])).toEqual([
      'text',
      'spacer',
      'group',
      'spacer',
      'text',
      'spacer',
    ]);
    expect(Array.from(markup.matchAll(/aria-hidden="true" class="(h-\d+)"/g), (m) => m[1])).toEqual(
      ['h-8', 'h-4', 'h-12'],
    );
    expect(markup).toContain('style="--desktop-span:4;--mobile-span:9"');
    expect(markup).toContain('그룹 문구');
    expect(markup).not.toContain('17px');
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
    expect(html).toContain('><strong>단어 · !</strong></p>');
    expect(html).toContain('><em>가벼운 · 코튼</em></p>');
    expect(html).toContain('><em>봄 · <strong>cotton</strong></em> / linen</p>');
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
    JSON.stringify({ schemaVersion: 3, blocks: [textBlock('미지원 버전 문구')] }),
    JSON.stringify({ schemaVersion: 2.5, blocks: [textBlock('분수 버전 문구')] }),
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

  describe('히어로 블록', () => {
    const hero = {
      type: 'hero',
      desktopSpan: 6,
      mobileSpan: 12,
      title: { ko: '국문 히어로', en: 'English hero' },
    };
    const heroImage = {
      assetId: '0f8fad5b-d9cb-469f-a165-70867728950e',
      decorative: false,
      alt: { ko: '국문 사진', en: 'English photograph' },
    };
    const renderHero = (schemaVersion: number, blocks: unknown[], slug = 'sample-page') =>
      renderToStaticMarkup(
        <PageDocumentGrid
          documentJson={JSON.stringify({ schemaVersion, blocks })}
          slug={slug}
          locale="en"
        />,
      );

    it.each([1, 2])('스키마 %d의 텍스트 히어로에 배치와 언어를 적용한다', (schemaVersion) => {
      const html = renderHero(schemaVersion, [
        hero,
        group([{ ...hero, title: { ko: '국문 기본 제목' } }]),
      ]);
      expect(html).toContain('style="--desktop-span:6;--mobile-span:12"');
      expect(html).toMatch(/<h2 lang="en"[^>]*>English hero<\/h2>/);
      expect(html).toMatch(/<h2 lang="ko"[^>]*>국문 기본 제목<\/h2>/);
      expect(html).not.toContain('국문 히어로');
      expect(html).not.toContain('<img');
    });

    it('구조와 참조가 잘못된 히어로만 생략한다', () => {
      const invalid = [
        { ...hero, title: { en: 'English only' } },
        { ...hero, title: { ko: '국문', en: ' ' } },
        { ...hero, title: { ko: '가'.repeat(101) } },
        { ...hero, desktopSpan: 0 },
        { ...hero, style: { color: 'red' } },
        { ...hero, image: { ...heroImage, assetId: '../unapproved' } },
        { ...hero, image: { ...heroImage, src: 'https://example.test/image.png' } },
        { ...hero, image: { ...heroImage, decorative: true } },
        { ...hero, image: { ...heroImage, alt: { ...heroImage.alt, fr: 'inconnu' } } },
        ...[' ', 'English photograph ', '<foto>', 'a\u200B', '\u2800', 'a'.repeat(161)].map(
          (en) => ({ ...hero, image: { ...heroImage, alt: { ...heroImage.alt, en } } }),
        ),
      ];
      const leading = textBlock('앞 문구');
      const trailing = textBlock('뒤 문구');
      const html = renderHero(2, [leading, ...invalid, trailing]);
      expect(html).toMatch(/앞 문구.*뒤 문구/);
      expect(html).not.toMatch(/data-block-type="hero"|<img/);
      expect(renderHero(1, [leading, { ...hero, image: heroImage }, trailing])).toBe(html);
    });

    it('히어로와 일반 이미지는 같은 출처 경로와 우선순위 예산을 공유한다', () => {
      const standalone = {
        type: 'image',
        ...spans,
        assetId: '7c9e6679-7425-40de-944b-e07fc1f90ae7',
        decorative: true,
      };
      const heroWithImage = { ...hero, image: heroImage };
      const html = renderHero(2, [hero, group([heroWithImage, standalone])]);
      const images = Array.from(html.matchAll(/<img\b[^>]*>/g), ([tag]) => tag);
      expect(images).toHaveLength(2);
      expect(images[0]).toContain(`src="/api/v1/pages/sample-page/assets/${heroImage.assetId}"`);
      expect(images[0]).toContain('alt="English photograph"');
      expect(images[0]).toContain('loading="eager"');
      expect(images[0]).toContain('fetchPriority="high"');
      expect(images[1]).toContain('loading="lazy"');
      expect(images[1]).not.toContain('fetchPriority');
      const withoutSlug = renderHero(2, [heroWithImage], '../not-a-slug');
      expect(withoutSlug).toContain('English hero');
      expect(withoutSlug).not.toContain('<img');
    });
  });

  describe.each(['story', 'detail'])('%s 블록', (type) => {
    const editorial = {
      type,
      desktopSpan: 7,
      mobileSpan: 12,
      title: { ko: '국문 이야기', en: 'English story' },
      body: { ko: '첫 문단.\n\n둘째 문단.' },
    };
    const photo = {
      assetId: '2cd9b4b5-777e-464b-a26a-53332b1be8ec',
      decorative: false,
      alt: { ko: '국문 사진', en: 'English photograph' },
    };
    const renderEditorial = (schemaVersion: number, blocks: unknown[]) =>
      renderToStaticMarkup(
        <PageDocumentGrid
          documentJson={JSON.stringify({ schemaVersion, blocks })}
          slug="sample-page"
          locale="en"
        />,
      );

    it.each([1, 2])('스키마 %d에서 제목과 본문의 언어를 각각 선택한다', (schemaVersion) => {
      const second = {
        ...editorial,
        title: { ko: '국문 제목' },
        body: { ko: '국문', en: 'English copy' },
      };
      const html = renderEditorial(schemaVersion, [editorial, group([second])]);

      expect(html).toContain('style="--desktop-span:7;--mobile-span:12"');
      expect(html).toContain(`data-page-document-${type}=""`);
      expect(html).toMatch(/<h2 lang="en"[^>]*>English story<\/h2>/);
      expect(html).toMatch(/<p lang="ko"[^>]*>첫 문단\.\n\n둘째 문단\.<\/p>/);
      expect(html).toMatch(/<h2 lang="ko"[^>]*>국문 제목<\/h2>/);
      expect(html).toMatch(/<p lang="en"[^>]*>English copy<\/p>/);
      expect(html).not.toContain('<img');
    });

    it('본문·이미지·스키마에 어긋나는 블록만 건너뛴다', () => {
      const atLimit = '가'.repeat(2048);
      const valid = { ...editorial, body: { ko: atLimit } };
      const invalid = [
        { ...editorial, body: { en: 'English only' } },
        { ...editorial, body: { ko: '국문', en: ' \n\u2800' } },
        { ...editorial, body: { ko: `${atLimit}가` } },
        { ...editorial, body: { ko: '\uD83D\n\uDE00' } },
        { ...editorial, body: { ko: '본문\r끝' } },
        { ...editorial, body: { ko: '<b>본문</b>' } },
        { ...editorial, style: { color: 'red' } },
        { ...editorial, image: { ...photo, assetId: '../unapproved-image' } },
        { ...editorial, image: { ...photo, src: 'https://example.test/photo.png' } },
      ];
      const leading = textBlock('앞 문구');
      const trailing = textBlock('뒤 문구');
      const html = renderEditorial(2, [leading, valid, ...invalid, trailing]);
      const types = Array.from(html.matchAll(/data-block-type="([^"]+)"/g), (match) => match[1]);
      expect(types).toEqual(['text', type, 'text']);
      expect(html).toMatch(/앞 문구.*뒤 문구/);
      expect(html).toContain(atLimit);
      expect(html).not.toContain('<img');

      expect(renderEditorial(1, [leading, { ...editorial, image: photo }, trailing])).toBe(
        renderEditorial(1, [leading, trailing]),
      );
    });

    it('관리 사진은 같은 출처 경로와 히어로·이미지의 우선순위 예산을 공유한다', () => {
      const standalone = { type: 'image', ...spans, ...photo };
      const editorialPhoto = { ...photo, assetId: '0f8fad5b-d9cb-469f-a165-70867728950e' };
      const hero = { type: 'hero', ...spans, title: { ko: '다른 제목' }, image: photo };
      const html = renderEditorial(2, [
        group([{ ...editorial, image: editorialPhoto }]),
        standalone,
        hero,
      ]);
      const images = Array.from(html.matchAll(/<img\b[^>]*>/g), ([tag]) => tag);

      expect(images).toHaveLength(3);
      expect(images[0]).toContain(
        `src="/api/v1/pages/sample-page/assets/${editorialPhoto.assetId}"`,
      );
      expect(images[0]).toContain('alt="English photograph"');
      expect(images[0]).toContain('loading="eager"');
      for (const image of images.slice(1)) {
        expect(image).toContain('loading="lazy"');
        expect(image).not.toContain('fetchPriority');
      }
    });
  });

  describe('스키마 2 이미지 블록', () => {
    const slug = 'sample-page';
    const assetA = '0f8fad5b-d9cb-469f-a165-70867728950e';
    const assetB = '7c9e6679-7425-40de-944b-e07fc1f90ae7';
    const assetC = '16fd2706-8baf-433b-82eb-8c7fada847da';
    const src = (assetId: string) => `/api/v1/pages/${slug}/assets/${assetId}`;
    const meaningful = (
      assetId: string,
      alt: unknown = { ko: '국문 설명', en: 'English alt' },
    ) => ({
      type: 'image',
      ...spans,
      assetId,
      decorative: false,
      alt,
    });
    const decorative = (assetId: string) => ({
      type: 'image',
      ...spans,
      assetId,
      decorative: true,
    });
    const v2 = (blocks: unknown[]) => JSON.stringify({ schemaVersion: 2, blocks });
    const renderV2 = (blocks: unknown[], locale: 'ko' | 'en' = 'ko', withSlug = true) =>
      renderToStaticMarkup(
        <LocaleProvider
          locale={locale}
          prefix={locale === 'en' ? '/en' : ''}
          dict={locale === 'en' ? en : ko}
        >
          <PageDocumentGrid
            documentJson={v2(blocks)}
            locale={locale}
            slug={withSlug ? slug : undefined}
          />
        </LocaleProvider>,
      );
    const images = (html: string) => Array.from(html.matchAll(/<img\b[^>]*>/g), ([tag]) => tag);

    it.each([
      ['ko', '국문 설명'],
      ['en', 'English alt'],
    ] as const)('%s 화면은 같은 출처 상대 경로와 그 언어의 대체 텍스트로 그린다', (locale, alt) => {
      const html = renderV2([textBlock('앞 문구'), meaningful(assetA)], locale);
      const [tag] = images(html);
      expect(tag).toContain(`src="${src(assetA)}"`);
      expect(tag).toContain(`alt="${alt}"`);
      expect(tag).toContain('class="block h-auto w-full"');
      expect(html).not.toContain(locale === 'ko' ? 'English alt' : '국문 설명');
      expect(html).toContain('data-block-type="image"');
      expect(html).toMatch(/앞 문구.*data-block-type="image"/);
    });

    it('장식 이미지는 alt="" 이고 상태 문구 자리를 두지 않는다', () => {
      const html = renderV2([decorative(assetA)]);
      const [tag] = images(html);
      expect(tag).toContain('alt=""');
      expect(html).not.toContain('role="status"');
    });

    it('문서 순서의 첫 이미지만 eager, 나머지는 lazy', () => {
      const html = renderV2([
        textBlock('문구'),
        group([decorative(assetA), meaningful(assetB)]),
        meaningful(assetC),
      ]);
      const tags = images(html);
      expect(tags.map((tag) => /src="[^"]*\/([^/"]+)"/.exec(tag)![1])).toEqual([
        assetA,
        assetB,
        assetC,
      ]);
      expect(tags[0]).toContain('loading="eager"');
      expect(tags[0]).toContain('fetchPriority="high"');
      expect(tags.slice(1).every((tag) => tag.includes('loading="lazy"'))).toBe(true);
      expect(tags.slice(1).some((tag) => tag.includes('fetchPriority'))).toBe(false);
    });

    it('스키마 1 의 image 블록은 모르는 블록으로 건너뛴다', () => {
      const html = renderToStaticMarkup(
        <PageDocumentGrid
          documentJson={documentJson([meaningful(assetA), textBlock('스키마 1 문구')])}
          slug={slug}
          locale="ko"
        />,
      );
      expect(html).toContain('스키마 1 문구');
      expect(html).not.toMatch(/<img\b|data-block-type="image"/);
    });

    it('계약과 다른 이미지 블록만 건너뛰고 형제 순서를 지킨다', () => {
      const html = renderV2([
        textBlock('첫 문구'),
        meaningful(assetA.toUpperCase()),
        meaningful('not-a-uuid'),
        { ...decorative(assetA), alt: { ko: '장식', en: 'decor' } },
        { ...decorative(assetA), decorative: 'true' },
        { type: 'image', ...spans, assetId: assetA },
        { type: 'image', ...spans, assetId: assetA, decorative: false },
        meaningful(assetA, null),
        meaningful(assetA, { ko: '국문만' }),
        meaningful(assetA, { ko: ' ', en: 'blank ko' }),
        meaningful(assetA, { ko: 1, en: 'number ko' }),
        meaningful(assetA, ['국문', 'English']),
        { ...meaningful(assetB), desktopSpan: 13 },
        meaningful(assetC, { ko: '유효 국문', en: 'valid', ja: '무시' }),
        textBlock('끝 문구'),
      ]);
      expect(html.match(/data-block-type=/g)).toHaveLength(3);
      expect(images(html)).toHaveLength(1);
      expect(html).toContain(`src="${src(assetC)}"`);
      expect(html).toContain('alt="유효 국문"');
      expect(html).toMatch(/첫 문구.*유효 국문.*끝 문구/);
      expect(html).not.toMatch(/장식|국문만|blank ko|number ko|무시/);
    });

    it('slug 나 locale 이 없으면(단독 미리보기) 이미지 블록을 생략한다', () => {
      expect(renderV2([meaningful(assetA), textBlock('문구')], 'ko', false)).not.toMatch(
        /<img\b|data-block-type="image"/,
      );
      const noLocale = renderToStaticMarkup(
        <PageDocumentGrid documentJson={v2([meaningful(assetA)])} slug={slug} />,
      );
      expect(noLocale).toBe('');
    });

    it('slug 형식이 틀리면 이미지 주소를 만들지 않는다', () => {
      const html = renderToStaticMarkup(
        <PageDocumentGrid documentJson={v2([meaningful(assetA)])} slug="../admin" locale="ko" />,
      );
      expect(html).toBe('');
    });

    it('스키마 2 문서의 스키마 1 블록도 그대로 그린다', () => {
      const html = renderV2([group([textBlock('그룹 안 문구')]), textBlock('뒤 문구')]);
      expect(html).toMatch(/그룹 안 문구.*뒤 문구/);
    });
  });
});
