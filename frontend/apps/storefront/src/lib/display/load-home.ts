import type { Currency } from '@cf/api-client';
import type { HomeSection } from '@cf/ui';
import { loadUnavailableCategoryIds } from '@/lib/catalog/load-category-availability';
import { catalogCurrencyPath } from '@/lib/catalog/shop-query';
import { getI18n } from '@/lib/i18n/server';
import { serverFetch } from '@/lib/server-api';
import { fetchMainLook } from '@/lib/catalog/look-products';
import {
  fallbackLookOf,
  homeBlocksForAvailability,
  replaceFallbackLook,
  resolveHomeBlocks,
  type HomeBlock,
  type HomeLinkLabels,
} from './home-sections';

export const DISPLAY_MAIN_PATH = '/api/v1/displays/main';

/**
 * 메인 전시 응답을 서버 데이터 캐시에 두는 시간(초). BE 응답의 `Cache-Control: max-age=60, public` 과 같은 값이다 —
 * 어드민 변경이 메인에 보이기까지 늦어질 수 있는 시간이다(만료 뒤 첫 요청은 이전 값을 받고 뒤에서 새로 받는다).
 */
export const DISPLAY_MAIN_REVALIDATE_SEC = 60;

/**
 * 지금 언어의 메인 블록. 전시 API 는 공개 · 사용자 무관이라 토큰 없이 부르고 60초 캐시한다.
 * 실패(장애 · 봉투 아님 · 모양 불일치)나 그릴 섹션이 없으면 브랜드 설정(content.home)이다 — 메인이 깨지지 않는다.
 * 200 응답만 캐시되므로 실패는 다음 요청에서 다시 부른다.
 * 그 결과 브랜드 설정 LOOK 이 들어가면 룩 API(#62)의 첫 룩으로 바꾼다 — 운영 룩이 없을 때만 설정 LOOK 이 보인다.
 */
export async function loadHomeBlocks(currency?: Currency): Promise<HomeBlock[]> {
  const { dict, content, locale } = await getI18n();
  const [unavailable, blocks] = await Promise.all([
    loadUnavailableCategoryIds(locale),
    loadDisplayBlocks(content.home, dict.home, currency),
  ]);
  return homeBlocksForAvailability(blocks, unavailable, dict.home.shop);
}

async function loadDisplayBlocks(
  template: HomeSection[],
  labels: HomeLinkLabels,
  currency?: Currency,
): Promise<HomeBlock[]> {
  const body = await serverFetch<unknown>(
    catalogCurrencyPath(DISPLAY_MAIN_PATH, currency),
    { cache: 'force-cache', next: { revalidate: DISPLAY_MAIN_REVALIDATE_SEC } },
    { anonymous: true },
  ).catch(() => null);
  const blocks = resolveHomeBlocks(body, template, labels);
  // 설정 LOOK 이 대신 들어갔을 때만 룩 목록을 부른다 — 전시 API 가 LOOK 을 그리면 부르지 않는다
  const fallback = fallbackLookOf(blocks, template);
  return fallback ? replaceFallbackLook(blocks, fallback, await fetchMainLook(currency)) : blocks;
}
