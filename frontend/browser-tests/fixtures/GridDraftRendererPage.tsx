import { readFile } from 'node:fs/promises';
import { PageDocumentGrid } from '@/components/page-builder/PageDocumentGrid';
import { pageDocumentGridFixture } from '@/components/page-builder/page-document-grid.fixture';

export default async function GridDraftRendererPage() {
  const documentJson = await readFile('src/app/grid-draft-contract.test/saved-draft.json', 'utf8');

  // The document's look IDs deliberately have no preview in this fixture.
  return (
    <main>
      <PageDocumentGrid
        documentJson={documentJson}
        productsById={pageDocumentGridFixture.productsById}
      />
    </main>
  );
}
