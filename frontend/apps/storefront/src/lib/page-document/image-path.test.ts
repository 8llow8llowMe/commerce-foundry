import { describe, expect, it } from 'vitest';
import { isPageAssetId, isPageSlug, matchPageImagePath, pageImageSrc } from './image-path';

const ASSET_ID = '0f8fad5b-d9cb-469f-a165-70867728950e';

describe('page image path', () => {
  it('렌더러가 만든 src 를 BFF 가 그대로 받는다', () => {
    const src = pageImageSrc('sample-page', ASSET_ID);
    expect(src).toBe(`/api/v1/pages/sample-page/assets/${ASSET_ID}`);
    expect(matchPageImagePath(src!)).toBe(src);
  });

  it('slug 는 80자까지, 소문자 · 숫자 · 단일 하이픈만', () => {
    expect(isPageSlug('a'.repeat(80))).toBe(true);
    expect(matchPageImagePath(`/api/v1/pages/${'a'.repeat(80)}/assets/${ASSET_ID}`)).not.toBeNull();
    for (const slug of ['a'.repeat(81), 'UPPER', 'two--parts', '-lead', 'trail-', '', 'a_b']) {
      expect(isPageSlug(slug)).toBe(false);
      expect(pageImageSrc(slug, ASSET_ID)).toBeNull();
    }
  });

  it('자산 ID 는 소문자 정규 UUID 만', () => {
    expect(isPageAssetId(ASSET_ID)).toBe(true);
    for (const id of [
      ASSET_ID.toUpperCase(),
      ASSET_ID.replaceAll('-', ''),
      `{${ASSET_ID}}`,
      `${ASSET_ID} `,
      42,
      null,
    ]) {
      expect(isPageAssetId(id)).toBe(false);
    }
    expect(pageImageSrc('sample-page', ASSET_ID.toUpperCase())).toBeNull();
  });

  it.each([
    `/api/v1/pages/sample-page/assets/${ASSET_ID}/`,
    `/api/v1/pages/sample-page/assets/${ASSET_ID.toUpperCase()}`,
    `/api/v1/pages/sample%2Dpage/assets/${ASSET_ID}`,
    `/api/v1/pages/sample-page/assets/${encodeURIComponent(ASSET_ID).replace('0', '%30')}`,
    `/api/v1/pages/sample-page/assets/../assets/${ASSET_ID}`,
    `/api/v1/pages/sample-page/assets/..%2F${ASSET_ID}`,
    `/api/v1/pages/sample-page//assets/${ASSET_ID}`,
    `/api/v1/pages/sample-page/assets/${ASSET_ID};x`,
    `/api/v1/admin/pages/sample-page/assets/${ASSET_ID}`,
    `/en/api/v1/pages/sample-page/assets/${ASSET_ID}`,
  ])('원문 경로를 디코드 · 정규화하지 않는다 (%s)', (pathname) => {
    expect(matchPageImagePath(pathname)).toBeNull();
  });
});
