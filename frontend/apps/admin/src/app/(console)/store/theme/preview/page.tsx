import type { Metadata } from 'next';
import { StoreThemePreview } from '@/components/store/StoreThemePreview';
import { themeDraftSaveAccess } from '@/lib/store-theme/draft-access';

export const metadata: Metadata = { title: '스토어 테마 미리보기' };

const THEME_DRAFT_SAVE_ENABLED = false;

export default async function StoreThemePreviewPage() {
  const canSaveDraft = await themeDraftSaveAccess(THEME_DRAFT_SAVE_ENABLED);
  return <StoreThemePreview canSaveDraft={canSaveDraft} />;
}
