import { errorEnvelope, type ApiEnvelope } from '@cf/api-client';
import {
  DRAFT_CONFLICT,
  DRAFT_PAGE_ID,
  DRAFT_PATH,
  DRAFT_VERSIONS_PATH,
  HISTORY_PAGE_SIZE,
  decodeDraftWrite,
  draftWriteProblem,
} from '@/app/grid-preview-prototype/grid-preview-draft';
import { sampleBlocks, toDocument } from '@/app/grid-preview-prototype/grid-preview-model';

const NO_STORE = { 'cache-control': 'no-store' };

export function createSyntheticDraftFetch(initialBlocks = sampleBlocks): typeof fetch {
  let draft = {
    pageId: DRAFT_PAGE_ID,
    slug: 'grid-preview-sample',
    version: 1,
    title: '페이지 그리드 샘플',
    schemaVersion: 1,
    documentJson: JSON.stringify(toDocument(initialBlocks)),
    authoredBy: '9007199254740995',
    createdAt: '2026-01-01T00:00:00Z',
  };

  const versions = [draft];

  return async (input, init) => {
    init?.signal?.throwIfAborted();
    if (typeof input === 'string' && init?.method === 'GET') {
      const [path, search] = input.split('?');
      if (path === DRAFT_VERSIONS_PATH) {
        const params = new URLSearchParams(search);
        const page = queryInt(params.get('page'), 0);
        const size = queryInt(params.get('size'), HISTORY_PAGE_SIZE);
        if (page === null || size === null) {
          return failure(400, 'PRODUCT_198', '버전 이력 페이지의 숫자 형식을 확인해 주세요.');
        }
        if (page < 0) return failure(400, 'PRODUCT_101', '버전 이력 페이지를 확인해 주세요.');
        if (size < 1 || size > 100) {
          return failure(400, 'PRODUCT_102', '버전 이력 페이지 크기를 확인해 주세요.');
        }
        const end = versions.length - page * size;
        const contents =
          end <= 0
            ? []
            : versions
                .slice(Math.max(0, end - size), end)
                .reverse()
                .map(({ pageId, version, title, schemaVersion, authoredBy, createdAt }) => ({
                  pageId,
                  version,
                  title,
                  schemaVersion,
                  authoredBy,
                  createdAt,
                }));
        return success({
          contents,
          page,
          size,
          totalElements: versions.length,
          totalPages: Math.ceil(versions.length / size),
        });
      }
      const versionSegment = path?.slice(DRAFT_VERSIONS_PATH.length + 1);
      if (
        path?.startsWith(`${DRAFT_VERSIONS_PATH}/`) &&
        versionSegment &&
        !versionSegment.includes('/')
      ) {
        const version = queryInt(versionSegment, 0);
        if (version === null)
          return failure(400, 'PRODUCT_198', '버전 번호의 형식을 확인해 주세요.');
        if (version < 1)
          return failure(400, 'PAGE_DOCUMENT_111', '양수 버전 번호를 입력해 주세요.');
        const saved = versions[version - 1];
        return saved
          ? success(saved)
          : failure(404, 'PAGE_DOCUMENT_001', '버전을 찾을 수 없습니다.');
      }
    }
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
        versions.push(draft);
        break;
      }
      default:
        return failure(405, 'COMMON_002', '지원하지 않는 요청입니다.');
    }

    return success(draft);
  };
}

function queryInt(value: string | null, fallback: number): number | null {
  if (value === null) return fallback;
  if (!/^[+-]?[0-9]+$/.test(value)) return null;
  const number = Number(value);
  return number >= -2_147_483_648 && number <= 2_147_483_647 ? number : null;
}

function success<T>(data: T) {
  const envelope: ApiEnvelope<T> = {
    dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
    dataBody: data,
  };
  return Response.json(envelope, { headers: NO_STORE });
}

function failure(status: number, code: string, message: string) {
  return Response.json(errorEnvelope(code, message), { status, headers: NO_STORE });
}
