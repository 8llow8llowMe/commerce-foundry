import { expect, it, vi } from 'vitest';
import { GridPublicationEditor } from '@/app/grid-preview-prototype/GridPreviewPrototype';
import AdminPageDocument from './page';

vi.mock('next/navigation', () => ({
  notFound: () => {
    throw new Error('NOT_FOUND');
  },
}));
vi.mock('@/app/grid-preview-prototype/GridPreviewPrototype', () => ({
  GridPublicationEditor: () => null,
}));

function renderPage(pageId: string) {
  return AdminPageDocument({
    params: Promise.resolve({ pageId }),
    searchParams: Promise.resolve({}),
  });
}

it('keeps a positive Long page ID as a string when entering the live editor', async () => {
  const id = '9223372036854775807';
  const page = await renderPage(id);
  expect(page.type).toBe(GridPublicationEditor);
  expect(page.props.pageId).toBe(id);
  expect(page.key).toBe(id);
});

it.each(['0', '01', '9223372036854775808', '../versions'])(
  'rejects invalid page ID %s',
  async (pageId) => {
    await expect(renderPage(pageId)).rejects.toThrow('NOT_FOUND');
  },
);
