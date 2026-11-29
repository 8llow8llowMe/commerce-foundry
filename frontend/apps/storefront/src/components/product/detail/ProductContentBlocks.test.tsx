import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { ProductContentBlock, ProductImage } from '@/lib/catalog/types';
import { en } from '@/lib/i18n/dictionaries/en';
import { ko } from '@/lib/i18n/dictionaries/ko';
import { ProductContentBlocks } from './ProductContentBlocks';

const image = (imageId: string, altText: string | null = null): ProductImage => ({
  imageId,
  url: `https://img.test/${imageId}.jpg`,
  width: 900,
  height: 1200,
  altText,
  mediaType: 'IMAGE',
  posterUrl: null,
  displayOrder: 0,
});

const block = (overrides: Partial<ProductContentBlock> = {}): ProductContentBlock => ({
  type: { code: 'CRAFT', name: '제작 공정', description: null },
  title: '손바느질로 마감한 깃',
  bodyHtml: null,
  images: [],
  fit: null,
  ...overrides,
});

const render = (blocks: ProductContentBlock[] | undefined, labels = ko.product.contentBlocks) =>
  renderToStaticMarkup(<ProductContentBlocks blocks={blocks} labels={labels} />);

describe('ProductContentBlocks', () => {
  it('블록이 없으면(빈 배열 · 필드 없음) 아무것도 그리지 않는다', () => {
    expect(render([])).toBe('');
    expect(render(undefined)).toBe('');
  });

  it('서버가 준 순서대로 섹션을 그리고 유형 이름과 제목을 보인다', () => {
    const html = render([
      block({ title: '첫째' }),
      block({ type: { code: 'MATERIAL', name: '소재', description: null }, title: '둘째' }),
      block({ type: { code: 'FIT', name: '착용 정보', description: null }, title: '셋째' }),
    ]);
    expect(html.match(/<section/g)).toHaveLength(3);
    expect(html.indexOf('첫째')).toBeLessThan(html.indexOf('둘째'));
    expect(html.indexOf('둘째')).toBeLessThan(html.indexOf('셋째'));
    expect(html).toContain('>제작 공정<');
    expect(html).toContain('>소재<');
    expect(html).toMatch(/<h2 id="content-block-0"[^>]*>첫째<\/h2>/);
    expect(html).toContain('aria-labelledby="content-block-2"');
  });

  it('착용 정보는 모델 키 · 착용 사이즈 사실 줄로, 메모는 그 아래에 둔다', () => {
    const html = render([
      block({
        type: { code: 'FIT', name: '착용 정보', description: null },
        fit: { modelHeightCm: 165, wornSize: 'M', note: '어깨가 넓어 한 치수 크게 입었습니다' },
      }),
    ]);
    expect(html).toContain('<dt class="text-xs text-muted-fg">모델 키</dt>');
    expect(html).toContain('>165cm<');
    expect(html).toContain('>착용 사이즈<');
    expect(html).toContain('>M<');
    expect(html.indexOf('165cm')).toBeLessThan(html.indexOf('어깨가 넓어'));
  });

  it('메모가 없으면 메모 줄을 그리지 않고, FIT 이 아닌 블록에는 착용 줄이 없다', () => {
    const withFit = render([block({ fit: { modelHeightCm: 170, wornSize: 'L', note: null } })]);
    expect(withFit).toContain('170cm');
    expect(withFit).not.toContain('whitespace-pre-line');
    expect(render([block()])).not.toContain('<dl');
  });

  it('영문 사전은 영문 라벨을 쓴다', () => {
    const html = render(
      [block({ fit: { modelHeightCm: 165, wornSize: 'M', note: null } })],
      en.product.contentBlocks,
    );
    expect(html).toContain('Model height');
    expect(html).toContain('165 cm');
    expect(html).toContain('Size worn');
  });

  it('본문이 null 이면 본문 영역을 그리지 않는다', () => {
    expect(render([block({ bodyHtml: null })])).not.toContain('leading-7');
    expect(render([block({ bodyHtml: '   ' })])).not.toContain('leading-7');
  });

  it('본문은 sanitizeProductHtml 을 거친다 — 스크립트 · 이벤트 속성은 사라지고 서식은 남는다', () => {
    const html = render([
      block({
        bodyHtml:
          '<p onclick="steal()">깃은 <strong>손</strong>으로 감쳤습니다.</p><script>alert(1)</script>',
      }),
    ]);
    expect(html).toContain('<strong>손</strong>');
    expect(html).not.toContain('<script');
    expect(html).not.toContain('alert(1)');
    expect(html).not.toContain('onclick');
  });

  it('제목 · 유형 이름 · 메모는 평문이라 HTML 로 해석하지 않는다', () => {
    const html = render([
      block({
        type: { code: 'FIT', name: '<b>유형</b>', description: null },
        title: '<img src=x onerror=alert(1)>',
        fit: { modelHeightCm: 165, wornSize: 'M', note: '<script>x</script>' },
      }),
    ]);
    expect(html).not.toContain('<b>유형');
    expect(html).not.toContain('<img src=x');
    expect(html).not.toContain('<script>x');
    expect(html).toContain('&lt;img src=x onerror=alert(1)&gt;');
  });

  it('이미지는 4:5 고정 칸에 lazy 로 그리고, 대체 텍스트가 없으면 빈 alt(장식)다', () => {
    const html = render([block({ images: [image('a', '깃 안쪽 박음질'), image('b')] })]);
    expect(html.match(/aspect-\[4\/5\]/g)).toHaveLength(2);
    expect(html).toContain('alt="깃 안쪽 박음질"');
    expect(html).toContain('alt=""');
    expect(html.match(/loading="lazy"/g)).toHaveLength(2);
    expect(html).toContain('width="900"');
    expect(html).toContain('grid-cols-2');
  });

  it('이미지 한 장은 한 열이고, 영상이 섞여 오면 거른다', () => {
    const one = render([block({ images: [image('a')] })]);
    expect(one).not.toContain('grid-cols-2');
    const withVideo = render([
      block({
        images: [image('a'), { ...image('v'), mediaType: 'VIDEO', url: 'https://img.test/v.mp4' }],
      }),
    ]);
    expect(withVideo).not.toContain('v.mp4');
    expect(withVideo.match(/<img/g)).toHaveLength(1);
  });

  it('이미지가 없는 블록은 두 칸 격자 없이 가운데 한 칸이다', () => {
    const html = render([block({ images: [] })]);
    expect(html).not.toContain('lg:grid-cols-12');
    expect(html).toContain('max-w-3xl');
    expect(html).not.toContain('<img');
  });
});
