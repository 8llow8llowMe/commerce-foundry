import { loadCatalogReferences } from './catalog-page-document-references';
import { PageDocumentBlocksGrid } from './PageDocumentGrid';
import { readPageDocumentBlocks } from './page-document-grid';

/** 공개 카탈로그에서 페이지 문서의 참조를 읽어 서버에서 그린다. */
export async function CatalogPageDocumentGrid({ documentJson }: { documentJson: string }) {
  const blocks = readPageDocumentBlocks(documentJson);
  const references = await loadCatalogReferences(blocks);
  return <PageDocumentBlocksGrid blocks={blocks} {...references} />;
}
