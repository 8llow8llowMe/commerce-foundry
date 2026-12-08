import { apiFetch } from '@cf/api-client';
import { expect, it } from 'vitest';
import {
  DRAFT_PATH,
  DRAFT_VERSIONS_PATH,
  decodeDocument,
  draftWriteProblem,
  readDraft,
  readDraftVersion,
  readDraftVersions,
  referenceProblem,
} from '@/app/grid-preview-prototype/grid-preview-draft';
import { toEditorBlocks } from '@/app/grid-preview-prototype/grid-preview-model';
import { createSyntheticDraftFetch } from '@/app/grid-preview-prototype/synthetic-draft-fetch';

const product = { type: 'product', desktopSpan: 6, mobileSpan: 12, productId: '9007199254740993' };
const look = { type: 'look', desktopSpan: 4, mobileSpan: 9, lookId: '9223372036854775807' };

it('룩 ID는 양수 Java Long의 십진 문자열로만 받는다', () => {
  for (const id of ['1', '9007199254740993', look.lookId]) {
    expect(referenceProblem('look', id)).toBeNull();
  }
  for (const id of [
    '',
    '-1',
    '+1',
    '01',
    '0',
    '1.0',
    '1e2',
    ' 1',
    '1 ',
    '1\n',
    '１',
    '9223372036854775808',
  ]) {
    expect(referenceProblem('look', id)).toBe('유효한 룩 ID를 숫자로 입력해 주세요.');
  }
  const document = { schemaVersion: 1, blocks: [look] };
  expect(decodeDocument(JSON.stringify(document))).toEqual(document);
});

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
  { ...look, lookId: 1 },
  { ...look, lookId: '01' },
  { ...look, html: '<p>룩</p>' },
  { ...look, url: 'https://example.invalid/look' },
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

it('합성 전송기는 초안과 이력을 인스턴스별로 보관하고 게시·복원 경로를 지원하지 않는다', async () => {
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
  const history = await readDraftVersions(first, signal, 0);
  expect(history.contents.map(({ version }) => version)).toEqual([2, 1]);
  expect(history.contents[0]).not.toHaveProperty('documentJson');
  await expect(readDraftVersions(first, signal, 1)).resolves.toMatchObject({
    page: 1,
    totalElements: 2,
    contents: [],
  });
  await expect(readDraftVersions(second, signal, 0)).resolves.toMatchObject({ totalElements: 1 });
  await expect(readDraftVersion(first, signal, original.slug, 1)).resolves.toMatchObject({
    documentJson: original.documentJson,
  });
  await expect(readDraftVersion(second, signal, original.slug, 2)).rejects.toMatchObject({
    code: 'PAGE_DOCUMENT_001',
    status: 404,
  });
  for (const path of [
    `${DRAFT_PATH}/publication`,
    `${DRAFT_PATH}/restoration`,
    `${DRAFT_PATH}/versions/1/restoration`,
  ]) {
    await expect(first(path, { method: 'POST' })).resolves.toHaveProperty('status', 404);
  }
  for (const [query, code] of [
    ['page=-1', 'PRODUCT_101'],
    ['size=0', 'PRODUCT_102'],
    ['page=1.5', 'PRODUCT_198'],
  ]) {
    await expect(
      apiFetch(`${DRAFT_VERSIONS_PATH}?${query}`, { method: 'GET' }, first),
    ).rejects.toMatchObject({
      status: 400,
      code,
    });
  }
  await expect(
    apiFetch(`${DRAFT_VERSIONS_PATH}/0`, { method: 'GET' }, first),
  ).rejects.toMatchObject({
    status: 400,
    code: 'PAGE_DOCUMENT_111',
  });
  await expect(first(DRAFT_PATH, { method: 'POST' })).resolves.toHaveProperty('status', 405);
});

it.each(['wrongPage', 'wrongOwner', 'duplicatedVersion'] as const)(
  '이력 목록의 잘못된 %s 응답을 거부한다',
  async (mode) => {
    const transport = createSyntheticDraftFetch();
    const signal = new AbortController().signal;
    const invalid: typeof fetch = async (input, init) => {
      const response = await transport(input, init);
      const envelope = await response.json();
      const body = envelope.dataBody;
      switch (mode) {
        case 'wrongPage':
          body.page = 1;
          break;
        case 'wrongOwner':
          body.contents[0].pageId = '5';
          break;
        case 'duplicatedVersion':
          body.contents.push(body.contents[0]);
          body.totalElements = 2;
          break;
      }
      return Response.json(envelope);
    };
    await expect(readDraftVersions(invalid, signal, 0)).rejects.toMatchObject({
      kind: 'invalidResponse',
    });
  },
);
