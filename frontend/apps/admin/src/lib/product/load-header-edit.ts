'use server';

import { sanitizeProductHtml } from '@cf/sanitize';
import { serverFetch } from '@/lib/server-api';
import { adminProductPath, loadProductDetail, type AdminProductDetail } from './detail';
import { isLongId } from './query';
import { reloadFailure } from './section';

function headerEditData(product: AdminProductDetail) {
  return {
    kind: 'ok' as const,
    product,
    initialDescriptionHtml: sanitizeProductHtml(product.descriptionHtml ?? ''),
  };
}

/** 기존 상품 조회와 같은 권한으로 읽고, 편집기 표시용 HTML을 따로 정제한다. */
export async function loadProductHeaderEdit(productId: string) {
  const loaded = await loadProductDetail(productId, serverFetch);
  return loaded.kind === 'ok' ? headerEditData(loaded.product) : loaded;
}

/** 최신 내용 재조회는 상품 삭제가 확인된 경우에만 편집 화면에서 나간다. */
export async function reloadProductHeaderEdit(productId: string) {
  if (!isLongId(productId)) return { kind: 'failed' as const };
  try {
    return headerEditData(await serverFetch<AdminProductDetail>(adminProductPath(productId)));
  } catch (cause) {
    return { kind: reloadFailure(cause) };
  }
}
