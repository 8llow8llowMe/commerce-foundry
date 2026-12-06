import { apiFetch } from '@cf/api-client';
import { expect, it } from 'vitest';
import {
  DRAFT_PATH,
  decodeDocument,
  draftWriteProblem,
  readDraft,
} from '@/app/grid-preview-prototype/grid-preview-draft';
import { toEditorBlocks } from '@/app/grid-preview-prototype/grid-preview-model';
import { createSyntheticDraftFetch } from '@/app/grid-preview-prototype/synthetic-draft-fetch';

const product = { type: 'product', desktopSpan: 6, mobileSpan: 12, productId: '9007199254740993' };

it('빈 루트를 읽고 같은 유형의 최상위 블록에 고유한 편집 키를 부여한다', () => {
  const empty = { schemaVersion: 1, blocks: [] };
  expect(decodeDocument(JSON.stringify(empty))).toEqual(empty);
  const repeated = decodeDocument(JSON.stringify({ schemaVersion: 1, blocks: [product, product] }));
  expect(repeated && toEditorBlocks(repeated).map(({ key }) => key)).toEqual([
    'product',
    'product-2',
  ]);
});

it.each([
  { ...product, desktopSpan: 0 },
  { ...product, mobileSpan: 1.5 },
  { ...product, productId: 9007199254740992 },
  { ...product, productId: '9223372036854775808' },
  { ...product, productId: '1\n' },
  { ...product, label: '편집기 메타데이터' },
  { type: 'group', desktopSpan: 12, mobileSpan: 12, children: [] },
  { type: 'text', desktopSpan: 12, mobileSpan: 12, runs: [{ text: '<p>', marks: [] }] },
  {
    type: 'text',
    desktopSpan: 12,
    mobileSpan: 12,
    runs: [{ text: '샘플', marks: ['bold', 'bold'] }],
  },
])('스키마 밖 블록 %j을 거부한다', (block) => {
  expect(decodeDocument(JSON.stringify({ schemaVersion: 1, blocks: [block] }))).toBeNull();
});

it('최대 버전과 UTF-8 문서 상한을 넘긴 편집의 저장을 막는다', () => {
  expect(draftWriteProblem(2_147_483_647, '')).toContain('다음 초안 버전');
  const fitting = '가'.repeat(21_845) + 'a';
  expect(draftWriteProblem(1, fitting)).toBeNull();
  expect(draftWriteProblem(1, fitting + 'a')).toContain('64 KiB');
});

it('합성 전송기는 단일 경로에만 응답하고 인스턴스마다 초안을 따로 보관한다', async () => {
  const first = createSyntheticDraftFetch();
  const second = createSyntheticDraftFetch();
  const signal = new AbortController().signal;
  const original = await readDraft(first, signal);
  const json = {
    expectedVersion: original.version,
    title: '\u00a0',
    documentJson: JSON.stringify({ schemaVersion: 1, blocks: [] }),
  };
  await apiFetch(DRAFT_PATH, { method: 'PUT', json }, first);
  await expect(readDraft(first, signal)).resolves.toMatchObject({ version: 2, title: json.title });
  await expect(readDraft(second, signal)).resolves.toEqual(original);
  await expect(apiFetch(DRAFT_PATH, { method: 'PUT', json }, first)).rejects.toMatchObject({
    code: 'PAGE_DOCUMENT_021',
    status: 409,
  });
  await expect(first(`${DRAFT_PATH}/versions`, { method: 'GET' })).resolves.toHaveProperty(
    'status',
    404,
  );
  await expect(first(DRAFT_PATH, { method: 'POST' })).resolves.toHaveProperty('status', 405);
});
