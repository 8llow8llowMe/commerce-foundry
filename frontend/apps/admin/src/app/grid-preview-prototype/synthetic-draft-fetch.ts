import { errorEnvelope, type ApiEnvelope } from '@cf/api-client';
import {
  DRAFT_CONFLICT,
  DRAFT_PAGE_ID,
  DRAFT_PATH,
  decodeDraftWrite,
  draftWriteProblem,
} from '@/app/grid-preview-prototype/grid-preview-draft';
import { sampleBlocks, toDocument } from '@/app/grid-preview-prototype/grid-preview-model';

const NO_STORE = { 'cache-control': 'no-store' };

export function createSyntheticDraftFetch(): typeof fetch {
  let draft = {
    pageId: DRAFT_PAGE_ID,
    slug: 'grid-preview-sample',
    version: 1,
    title: '페이지 그리드 샘플',
    schemaVersion: 1,
    documentJson: JSON.stringify(toDocument(sampleBlocks)),
    authoredBy: '9007199254740995',
    createdAt: '2026-01-01T00:00:00Z',
  };

  return async (input, init) => {
    init?.signal?.throwIfAborted();
    if (input !== DRAFT_PATH) {
      return failure(404, 'PAGE_DOCUMENT_001', '초안을 찾을 수 없습니다.');
    }

    switch (init?.method) {
      case 'GET':
        break;
      case 'PUT': {
        const write = decodeDraftWrite(init?.body);
        if (!write) return failure(400, 'PRODUCT_100', '초안 요청 형식을 확인해 주세요.');
        if (
          write.expectedVersion !== draft.version ||
          draftWriteProblem(draft.version, write.documentJson)
        ) {
          return failure(409, DRAFT_CONFLICT, '최신 초안 버전이 변경되었습니다.');
        }
        draft = {
          ...draft,
          version: draft.version + 1,
          title: write.title,
          documentJson: write.documentJson,
          createdAt: new Date().toISOString(),
        };
        break;
      }
      default:
        return failure(405, 'COMMON_002', '지원하지 않는 요청입니다.');
    }

    const envelope: ApiEnvelope<typeof draft> = {
      dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
      dataBody: draft,
    };
    return Response.json(envelope, { headers: NO_STORE });
  };
}

function failure(status: number, code: string, message: string) {
  return Response.json(errorEnvelope(code, message), { status, headers: NO_STORE });
}
