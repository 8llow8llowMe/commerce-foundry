import { isLongId } from './query';

export type StorefrontProductLink =
  | { kind: 'link'; href: string }
  | { kind: 'hidden' | 'missing' | 'invalidOrigin' | 'invalidProduct' };

const ROOT_ORIGIN = /^https?:\/\/[^/?#@\\\s]+\/?$/i;

/** 설정한 호스트의 언어를 쓰고, 언어 호스트가 아니면 스토어 기본 언어를 쓴다. */
export function storefrontProductLink(
  product: { productId: string; visible: boolean },
  configured: string | undefined,
): StorefrontProductLink {
  if (!product.visible) return { kind: 'hidden' };
  if (!configured || configured.trim() === '') return { kind: 'missing' };
  if (
    !ROOT_ORIGIN.test(configured) ||
    Array.from(configured).some((char) => char.charCodeAt(0) < 32 || char.charCodeAt(0) === 127)
  ) {
    return { kind: 'invalidOrigin' };
  }

  let origin: string;
  try {
    origin = new URL(configured).origin;
  } catch {
    return { kind: 'invalidOrigin' };
  }

  if (!isLongId(product.productId)) return { kind: 'invalidProduct' };
  return { kind: 'link', href: `${origin}/products/${product.productId}` };
}
