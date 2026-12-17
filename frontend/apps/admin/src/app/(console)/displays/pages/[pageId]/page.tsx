import { notFound } from 'next/navigation';
import { GridPublicationEditor } from '@/app/grid-preview-prototype/GridPreviewPrototype';
import { pageImageBlockEnabled } from '@/lib/env';
import { isLongId } from '@/lib/product/query';

export default async function AdminPageDocument({ params }: PageProps<'/displays/pages/[pageId]'>) {
  const { pageId } = await params;
  if (!isLongId(pageId)) notFound();

  return (
    <GridPublicationEditor key={pageId} pageId={pageId} imageEditing={pageImageBlockEnabled} />
  );
}
