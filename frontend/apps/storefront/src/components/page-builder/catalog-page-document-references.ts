import type { Money } from '@cf/api-client';
import type { HomeMediaSlot } from '@cf/ui';
import { unstable_rethrow } from 'next/navigation';
import { LOOKS_PATH } from '@/lib/catalog/look-products';
import type { LookImage, ProductListItem, ProductThumbnail, SaleStatus } from '@/lib/catalog/types';
import { safeHref } from '@/lib/display/home-sections';
import { serverFetch } from '@/lib/server-api';
import type { PageDocumentBlock } from './page-document-grid';

const TIMEOUT_MS = 3000;

export async function loadCatalogReferences(blocks: PageDocumentBlock[]) {
  const productIds = new Set<string>();
  const lookIds = new Set<string>();
  collectIds(blocks);

  const productsById = new Map<string, ProductListItem>();
  const looksById = new Map<string, HomeMediaSlot>();
  await Promise.all([
    ...Array.from(productIds, async (id) => {
      const product = readProduct(await fetchDetail(`/api/v1/products/${id}`), id);
      if (product) productsById.set(id, product);
    }),
    ...Array.from(lookIds, async (id) => {
      const look = readLook(await fetchDetail(`${LOOKS_PATH}/${id}`), id);
      if (look) looksById.set(id, look);
    }),
  ]);
  return { productsById, looksById };

  function collectIds(items: PageDocumentBlock[]) {
    for (const block of items) {
      if (block.type === 'group') collectIds(block.children);
      if (block.type === 'product') productIds.add(block.productId);
      if (block.type === 'look') lookIds.add(block.lookId);
    }
  }
}

async function fetchDetail(path: string): Promise<unknown> {
  try {
    return await serverFetch<unknown>(
      path,
      { method: 'GET', cache: 'no-store', signal: AbortSignal.timeout(TIMEOUT_MS) },
      { anonymous: true },
    );
  } catch (cause) {
    unstable_rethrow(cause);
    return null;
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function nonEmptyText(value: unknown): value is string {
  return typeof value === 'string' && value.trim() !== '';
}

function readMoney(value: unknown): Money | null {
  if (!isRecord(value)) return null;
  const { amount, currency } = value;
  if (typeof amount !== 'number' || !Number.isSafeInteger(amount) || amount < 0) return null;
  return currency === 'KRW' || currency === 'USD' ? { amount, currency } : null;
}

function readSaleStatus(value: unknown): SaleStatus | null {
  if (!isRecord(value)) return null;
  const { code, name, description } = value;
  if (code !== 'ON_SALE' && code !== 'SOLD_OUT' && code !== 'STOP_SELLING') return null;
  if (!nonEmptyText(name) || typeof description !== 'string') return null;
  return { code, name, description };
}

function readMediaUrl(value: unknown): string | null {
  if (typeof value !== 'string' || /[\s\\\p{Cc}\p{Cf}\p{Cs}]/u.test(value)) return null;
  if (value.startsWith('/')) return safeHref(value);

  const authority = /^https?:\/\/([^/?#]+)/i.exec(value)?.[1];
  if (!authority || authority.includes('@')) return null;

  try {
    const { protocol } = new URL(value);
    // 공개 미디어 계약은 개발용 루프백 주소에만 HTTP를 허용한다. 정규화 전 호스트를 비교한다.
    const loopback = /^(?:localhost|127\.0\.0\.1|\[::1\])(?::[0-9]+)?$/i.test(authority);
    return protocol === 'https:' || loopback ? value : null;
  } catch {
    return null;
  }
}

function readImage(value: unknown): LookImage | null {
  if (!isRecord(value)) return null;
  const url = readMediaUrl(value.url);
  if (!url) return null;
  return {
    url,
    width: imageSize(value.width),
    height: imageSize(value.height),
    altText: nonEmptyText(value.altText) ? value.altText : null,
  };
}

function imageSize(value: unknown): number | null {
  return typeof value === 'number' && Number.isSafeInteger(value) && value > 0 ? value : null;
}

function readThumbnail(value: unknown): ProductThumbnail | null {
  if (!isRecord(value) || !nonEmptyText(value.imageId)) return null;
  const image = readImage(value);
  return image ? { ...image, imageId: value.imageId } : null;
}

/** 판매중 SKU의 추가금 차이만 본다. 상품 전체가 판매 종료면 상세에서 SKU의 원래 상태를 알 수 없다. */
function hasOptionSurcharge(skus: unknown, salePrice: Money, saleStatus: SaleStatus): boolean {
  if (!Array.isArray(skus) || saleStatus.code === 'STOP_SELLING') return false;

  const amounts = new Set<number>();
  for (const sku of skus) {
    if (!isRecord(sku) || !isRecord(sku.saleStatus)) return false;
    const { code } = sku.saleStatus;
    if (code === 'STOP_SELLING') continue;
    if (code !== 'ON_SALE' && code !== 'SOLD_OUT') return false;
    const price = readMoney(sku.additionalPrice);
    if (!price || price.currency !== salePrice.currency) return false;
    amounts.add(price.amount);
  }
  return amounts.size > 1;
}

function readProduct(value: unknown, id: string): ProductListItem | null {
  if (!isRecord(value) || value.productId !== id || !nonEmptyText(value.name)) return null;
  const salePrice = readMoney(value.salePrice);
  const saleStatus = readSaleStatus(value.saleStatus);
  if (!salePrice || !saleStatus) return null;

  const listPrice = readMoney(value.listPrice);
  const { discountRate } = value;
  if (listPrice) {
    if (
      listPrice.currency !== salePrice.currency ||
      typeof discountRate !== 'number' ||
      !Number.isSafeInteger(discountRate) ||
      discountRate < 1 ||
      discountRate > 100
    ) {
      return null;
    }
  } else if (value.listPrice !== null || discountRate !== null) {
    return null;
  }

  const thumbnail = readThumbnail(value.thumbnail);
  if (value.thumbnail !== null && !thumbnail) return null;
  return {
    productId: id,
    name: value.name,
    thumbnail,
    // 상세 응답에는 hoverImage가 없으므로 이 미리보기에서는 대표 이미지만 표시한다.
    hoverImage: null,
    salePrice,
    listPrice,
    discountRate,
    hasOptionSurcharge: hasOptionSurcharge(value.skus, salePrice, saleStatus),
    saleStatus,
    customOrder: isRecord(value.customOrder),
    preorder: isRecord(value.preorder),
  };
}

function readLook(value: unknown, id: string): HomeMediaSlot | null {
  if (!isRecord(value) || value.lookId !== id || !nonEmptyText(value.title)) return null;
  const image = readImage(value.image);
  if (!image) return null;
  return {
    image: {
      src: image.url,
      alt: image.altText ?? value.title,
      width: image.width ?? undefined,
      height: image.height ?? undefined,
    },
    placeholder: '',
  };
}
