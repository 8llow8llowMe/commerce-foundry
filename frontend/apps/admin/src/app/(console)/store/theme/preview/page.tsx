import type { Metadata } from 'next';
import { StoreThemePreview } from '@/components/store/StoreThemePreview';

export const metadata: Metadata = { title: '스토어 테마 미리보기' };

export default function StoreThemePreviewPage() {
  return <StoreThemePreview />;
}
