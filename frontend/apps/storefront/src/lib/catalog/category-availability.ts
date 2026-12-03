import { categoryTrail, parseShopQuery } from './shop-query';
import type { CategoryItem } from './types';

export const NO_UNAVAILABLE_CATEGORIES: ReadonlySet<string> = new Set();

/** 형식이 맞는 응답에서 명시적으로 false이며 상충하는 값이 없는 ID만 숨긴다. */
export function readUnavailableCategoryIds(body: unknown): ReadonlySet<string> {
  if (!Array.isArray(body)) return NO_UNAVAILABLE_CATEGORIES;

  const unavailable = new Set<string>();
  const available = new Set<string>();
  for (const entry of body as unknown[]) {
    if (typeof entry !== 'object' || entry === null) return NO_UNAVAILABLE_CATEGORIES;
    const { categoryId, hasSellableProducts } = entry as Record<string, unknown>;
    if (
      typeof categoryId !== 'string' ||
      !/^[1-9]\d{0,18}$/.test(categoryId) ||
      typeof hasSellableProducts !== 'boolean'
    ) {
      return NO_UNAVAILABLE_CATEGORIES;
    }
    (hasSellableProducts ? available : unavailable).add(categoryId);
  }

  for (const id of available) unavailable.delete(id);
  return unavailable;
}

/** 북마크로 들어온 선택 경로를 포함해 필터에 표시할 공개 트리를 만든다. */
export function shopFilterCategories(
  categories: CategoryItem[],
  selectedId: string | null,
  unavailable: ReadonlySet<string>,
): CategoryItem[] {
  if (unavailable.size === 0) return categories;
  const selectedTrail = new Set(
    categoryTrail(categories, selectedId).map((item) => item.categoryId),
  );

  const filter = (nodes: CategoryItem[]): CategoryItem[] =>
    nodes.flatMap((node) => {
      const children = filter(node.children);
      return unavailable.has(node.categoryId) && !selectedTrail.has(node.categoryId)
        ? children
        : [{ ...node, children }];
    });
  return filter(categories);
}

/** 홈 CTA에서 현재 로케일의 SHOP 카테고리를 가리키는 내부 링크만 판정한다. */
export function isUnavailableCategoryLink(href: string, unavailable: ReadonlySet<string>): boolean {
  if (!/^\/(?:ko\/)?shop\/?\?/.test(href)) return false;
  const search = href.slice(href.indexOf('?') + 1).split('#', 1)[0];
  const { categoryId } = parseShopQuery({
    category: new URLSearchParams(search).getAll('category'),
  });
  return categoryId !== null && unavailable.has(categoryId);
}
