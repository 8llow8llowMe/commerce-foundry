import type { Metadata } from 'next';
import { BrandAssetsEditor } from '@/components/store/BrandAssetsEditor';

export const metadata: Metadata = { title: '브랜드 이미지' };

/** 쇼핑몰 설정 > 브랜드 이미지(#601). 헤더 로고 · 사이트 아이콘의 업로드 · 초안 저장 · 게시 · 되돌리기 */
export default function StoreBrandAssetsPage() {
  return <BrandAssetsEditor />;
}
