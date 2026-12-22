import { apiFetch } from '@cf/api-client';
import { expect, it, vi } from 'vitest';
import {
  DRAFT_PATH,
  DRAFT_VERSIONS_PATH,
  decodeDocument,
  decodeSnapshot,
  decodeVersionDocument,
  draftContentProblem,
  draftWriteProblem,
  heroTitleProblem,
  imageAltProblem,
  localizedBodyProblem,
  readDraft,
  readDraftVersion,
  readDraftVersions,
  referenceProblem,
  saveDraft,
} from '@/app/grid-preview-prototype/grid-preview-draft';
import {
  createTopLevelBlock,
  sampleBlocks,
  toDocument,
  toEditorBlocks,
  updateBlockSpan,
  updateLocalizedTitle,
  updateImageAlt,
  updateImageDecorative,
  updateLocalizedBody,
} from '@/app/grid-preview-prototype/grid-preview-model';
import { createSyntheticDraftFetch } from '@/app/grid-preview-prototype/synthetic-draft-fetch';

const product = { type: 'product', desktopSpan: 6, mobileSpan: 12, productId: '9007199254740993' };
const look = { type: 'look', desktopSpan: 4, mobileSpan: 9, lookId: '9223372036854775807' };
const spacer = { type: 'spacer', desktopSpan: 5, mobileSpan: 12, size: 'md' };
const hero = {
  type: 'hero',
  desktopSpan: 7,
  mobileSpan: 12,
  title: { ko: ' 봄 기획전 ', en: 'Spring collection' },
} as const;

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
  { ...spacer, size: undefined },
  { ...spacer, size: 32 },
  { ...spacer, size: 'constructor' },
  { ...spacer, desktopSpan: 13 },
  { ...spacer, style: { height: '32px' } },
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

it.each([1, 2])(
  '스키마 %d의 그룹 안팎 여백을 같은 버전과 지정 필드로 직렬화한다',
  (schemaVersion) => {
    const expected = {
      schemaVersion,
      blocks: [
        spacer,
        {
          type: 'group',
          desktopSpan: 12,
          mobileSpan: 12,
          children: [
            { ...spacer, size: 'sm' },
            { ...spacer, size: 'lg' },
          ],
        },
      ],
    };
    const decoded = decodeDocument(JSON.stringify(expected));
    expect(decoded).toEqual(expected);
    if (!decoded) throw new Error('여백을 읽을 수 없습니다.');
    expect(JSON.stringify(toDocument(toEditorBlocks(decoded), decoded.schemaVersion))).toBe(
      JSON.stringify(expected),
    );
  },
);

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

const ASSET_ID = '0f8fad5b-d9cb-469f-a165-70867728950e';
const decorativeImage = {
  type: 'image',
  desktopSpan: 6,
  mobileSpan: 12,
  assetId: ASSET_ID,
  decorative: true,
};
const meaningfulImage = {
  type: 'image',
  desktopSpan: 4,
  mobileSpan: 6,
  assetId: '7c9e6679-7425-40de-944b-e07fc1f90ae7',
  decorative: false,
  alt: { ko: '봄 기획전 대표 사진', en: 'Spring collection hero photo' },
};
const schema2 = {
  schemaVersion: 2,
  blocks: [
    decorativeImage,
    { type: 'group', desktopSpan: 12, mobileSpan: 12, children: [product, meaningfulImage] },
  ],
};

it('스키마 2의 두 이미지 형태를 읽고 다시 직렬화해도 이미지 필드와 스키마 버전이 바뀌지 않는다', () => {
  const text = JSON.stringify(schema2);
  const document = decodeDocument(text);
  expect(document).toEqual(schema2);
  const items = toEditorBlocks(document!);
  expect(items.map(({ key, label }) => [key, label])).toEqual([
    ['image', '이미지'],
    ['group', '그룹'],
  ]);
  expect(JSON.stringify(toDocument(items, document!.schemaVersion))).toBe(text);

  // 칸 수만 바꾸면 이미지의 자산 ID·장식 여부·대체 텍스트는 그대로다
  const moved = updateBlockSpan(items, 'image', 'desktopSpan', 3);
  const nested = updateBlockSpan(moved, 'group', 'mobileSpan', 7, [1]);
  expect(toDocument(nested, 2)).toEqual({
    schemaVersion: 2,
    blocks: [
      { ...decorativeImage, desktopSpan: 3 },
      {
        type: 'group',
        desktopSpan: 12,
        mobileSpan: 12,
        children: [product, { ...meaningfulImage, mobileSpan: 7 }],
      },
    ],
  });
});

it('이미지가 없는 스키마 2와 스키마 1은 각자의 버전으로 왕복한다', () => {
  for (const schemaVersion of [1, 2] as const) {
    const source = { schemaVersion, blocks: [product, look] };
    const document = decodeDocument(JSON.stringify(source));
    expect(document?.schemaVersion).toBe(schemaVersion);
    expect(toDocument(toEditorBlocks(document!), document!.schemaVersion)).toEqual(source);
  }
  expect(decodeDocument(JSON.stringify({ schemaVersion: 3, blocks: [] }))).toBeNull();
  expect(decodeDocument(JSON.stringify({ schemaVersion: '2', blocks: [] }))).toBeNull();
});

it.each([
  ['스키마 1의 이미지', 1, decorativeImage],
  ['장식 여부 누락', 2, { ...decorativeImage, decorative: undefined }],
  ['문자열 장식 여부', 2, { ...decorativeImage, decorative: 'true' }],
  ['null 장식 여부', 2, { ...decorativeImage, decorative: null }],
  ['장식 이미지의 alt', 2, { ...decorativeImage, alt: meaningfulImage.alt }],
  ['장식 이미지의 null alt', 2, { ...decorativeImage, alt: null }],
  ['장식 이미지의 빈 alt', 2, { ...decorativeImage, alt: {} }],
  ['의미 있는 이미지의 alt 누락', 2, { ...meaningfulImage, alt: undefined }],
  ['영문 alt 누락', 2, { ...meaningfulImage, alt: { ko: '사진' } }],
  ['다른 언어 키', 2, { ...meaningfulImage, alt: { ko: '사진', en: 'Photo', ja: '写真' } }],
  ['대문자 언어 키', 2, { ...meaningfulImage, alt: { KO: '사진', en: 'Photo' } }],
  ['빈 alt', 2, { ...meaningfulImage, alt: { ko: '', en: 'Photo' } }],
  ['앞뒤 공백 alt', 2, { ...meaningfulImage, alt: { ko: ' 사진', en: 'Photo' } }],
  ['전각 공백 alt', 2, { ...meaningfulImage, alt: { ko: '사진\u3000', en: 'Photo' } }],
  ['채움 문자만 있는 alt', 2, { ...meaningfulImage, alt: { ko: '\u3164', en: 'Photo' } }],
  ['결합 기호만 있는 alt', 2, { ...meaningfulImage, alt: { ko: '\u0301', en: 'Photo' } }],
  ['161단위 alt', 2, { ...meaningfulImage, alt: { ko: '가'.repeat(161), en: 'Photo' } }],
  ['꺾쇠 alt', 2, { ...meaningfulImage, alt: { ko: '<b>사진</b>', en: 'Photo' } }],
  ['짝 없는 서로게이트 alt', 2, { ...meaningfulImage, alt: { ko: '사진\ud800', en: 'Photo' } }],
  ['폭 없는 공백 alt', 2, { ...meaningfulImage, alt: { ko: '사\u200b진', en: 'Photo' } }],
  ['BOM alt', 2, { ...meaningfulImage, alt: { ko: '\ufeff사진', en: 'Photo' } }],
  ['앞쪽 줄 바꿈 없는 공백 alt', 2, { ...meaningfulImage, alt: { ko: '\u00a0사진', en: 'Photo' } }],
  ['맨 앞 줄 구분자 alt', 2, { ...meaningfulImage, alt: { ko: '\u2028사진', en: 'Photo' } }],
  ['맨 뒤 줄 구분자 alt', 2, { ...meaningfulImage, alt: { ko: '사진\u2028', en: 'Photo' } }],
  ['숫자 alt', 2, { ...meaningfulImage, alt: { ko: 1, en: 'Photo' } }],
  ['대문자 자산 ID', 2, { ...decorativeImage, assetId: ASSET_ID.toUpperCase() }],
  ['URL 자산', 2, { ...decorativeImage, assetId: 'https://example.invalid/a.png' }],
  ['추가 필드', 2, { ...decorativeImage, url: 'https://example.invalid/a.png' }],
])('잘못된 이미지 블록(%s)이 있으면 문서를 읽지 않는다', (_reason, schemaVersion, block) => {
  const blocks = [JSON.parse(JSON.stringify(block))];
  expect(decodeDocument(JSON.stringify({ schemaVersion, blocks }))).toBeNull();
  const nested = [{ type: 'group', desktopSpan: 12, mobileSpan: 12, children: blocks }];
  expect(decodeDocument(JSON.stringify({ schemaVersion, blocks: nested }))).toBeNull();
});

it('대체 텍스트 안쪽 공백과 160단위 값은 그대로 받는다', () => {
  const alt = { ko: '봄  기획전\u2028사진', en: 'a'.repeat(160) };
  const document = decodeDocument(
    JSON.stringify({ schemaVersion: 2, blocks: [{ ...meaningfulImage, alt }] }),
  );
  expect(document?.blocks[0]).toMatchObject({ alt });
});

const snapshot = {
  pageId: '9007199254740993',
  slug: 'image-page',
  version: 3,
  title: '이미지 페이지',
  authoredBy: '9007199254740995',
  createdAt: '2026-12-01T00:00:00Z',
};

it('응답의 스키마 버전과 원문의 스키마 버전이 같을 때만 초안·버전을 연다', () => {
  const documentJson = JSON.stringify(schema2);
  expect(decodeSnapshot({ ...snapshot, schemaVersion: 2, documentJson }, snapshot.pageId)).toEqual({
    slug: snapshot.slug,
    title: snapshot.title,
    version: snapshot.version,
    documentJson,
    document: schema2,
  });
  expect(() =>
    decodeSnapshot({ ...snapshot, schemaVersion: 1, documentJson }, snapshot.pageId),
  ).toThrow();
  expect(decodeVersionDocument({ schemaVersion: 2, documentJson })).toEqual(schema2);
  expect(decodeVersionDocument({ schemaVersion: 1, documentJson })).toBeNull();
  expect(
    decodeVersionDocument({ schemaVersion: 3, documentJson: '{"schemaVersion":3}' }),
  ).toBeNull();
});

it('스키마 2 초안의 배치 편집은 스키마 2로 저장하고 이미지 필드를 그대로 보낸다', async () => {
  const documentJson = JSON.stringify(schema2);
  const base = decodeSnapshot({ ...snapshot, schemaVersion: 2, documentJson }, snapshot.pageId);
  const items = updateBlockSpan(toEditorBlocks(base.document), 'image', 'mobileSpan', 4);
  const saved = JSON.stringify({
    ...schema2,
    blocks: [{ ...decorativeImage, mobileSpan: 4 }, schema2.blocks[1]],
  });
  const fetchImpl = vi.fn<typeof fetch>(async () =>
    Response.json({
      dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
      dataBody: { ...snapshot, version: 4, schemaVersion: 2, documentJson: saved },
    }),
  );
  const result = await saveDraft(
    fetchImpl,
    new AbortController().signal,
    base,
    items,
    snapshot.pageId,
  );
  expect(result.version).toBe(4);
  expect(JSON.parse(String(fetchImpl.mock.calls[0]?.[1]?.body))).toEqual({
    expectedVersion: 3,
    title: snapshot.title,
    documentJson: saved,
  });
});

it('대체 텍스트 입력 오류는 판독 규칙과 같은 판정을 쓴다', () => {
  for (const text of [
    '',
    ' ',
    ' 사진',
    '사진\u3000',
    '\u3164',
    '\u0301',
    '가'.repeat(161),
    '<b>사진</b>',
    '사진\ud800',
    '사\u200b진',
    '\ufeff사진',
    '\u00a0사진',
    '\u2028사진',
    '사진\u2028',
  ]) {
    expect(imageAltProblem(text)).not.toBeNull();
    const document = {
      schemaVersion: 2,
      blocks: [{ ...meaningfulImage, alt: { ko: text, en: 'A' } }],
    };
    expect(decodeDocument(JSON.stringify(document))).toBeNull();
  }
  for (const text of ['사진', '봄  기획전\u2028사진', 'a'.repeat(160)]) {
    expect(imageAltProblem(text)).toBeNull();
  }
});

it('완성되지 않은 이미지 블록은 저장을 막고 이유를 알려 준다', () => {
  const added = [...sampleBlocks, createTopLevelBlock(sampleBlocks, 'image', ASSET_ID, false)];
  expect(draftContentProblem(added)).toBe(
    '이미지의 국문·영문 대체 텍스트를 입력하거나 장식 이미지로 표시한 뒤 초안을 저장해 주세요.',
  );
  const koOnly = updateImageAlt(added, 'image', 'ko', '봄 사진');
  expect(draftContentProblem(koOnly)).not.toBeNull();
  expect(draftContentProblem(updateImageAlt(koOnly, 'image', 'en', 'Spring photo'))).toBeNull();
  expect(draftContentProblem(updateImageDecorative(added, 'image', true))).toBeNull();
  const notUploaded = [...sampleBlocks, createTopLevelBlock(sampleBlocks, 'image', '', false)];
  expect(draftContentProblem(notUploaded)).toBe('이미지를 올린 뒤 초안을 저장해 주세요.');
});

it.each([1, 2] as const)(
  '스키마 %d에서 히어로 제목을 읽고 편집 중 비운 영문은 저장 원문에서 뺀다',
  (schemaVersion) => {
    const group = { type: 'group', desktopSpan: 12, mobileSpan: 12, children: [hero] };
    const original = { schemaVersion, blocks: [group] };
    const decoded = decodeDocument(JSON.stringify(original));
    expect(decoded).toEqual(original);
    if (!decoded) throw new Error('히어로 문서를 읽을 수 없습니다.');
    const edited = updateLocalizedTitle(toEditorBlocks(decoded), 'group', 'en', '', [0]);
    expect(draftContentProblem(edited)).toBeNull();
    expect(toDocument(edited, schemaVersion)).toEqual({
      schemaVersion,
      blocks: [{ ...group, children: [{ ...hero, title: { ko: hero.title.ko } }] }],
    });
  },
);

it('공백·보이지 않는 글자만 있는 제목과 계약 밖 히어로 필드를 거절한다', () => {
  const rejected = [
    { ...hero, title: { en: 'English only' } },
    { ...hero, title: { ko: '　' } },
    { ...hero, title: { ko: '\u3164\u0300' } },
    { ...hero, title: { ko: '제목', en: '' } },
    { ...hero, title: { ko: '제목', en: '  ' } },
    { ...hero, title: { ko: '제목', en: null } },
    { ...hero, title: { ko: '제목', en: '😀'.repeat(51) } },
    { ...hero, title: { ko: '제목', en: '<b>Hero</b>' } },
    { ...hero, title: { ko: '제목', ja: '任意' } },
    { ...hero, href: '/products' },
    { ...hero, image: null },
    { ...hero, image: { assetId: ASSET_ID, decorative: true, alt: { ko: '사진', en: 'Photo' } } },
    { ...hero, image: { assetId: ASSET_ID, decorative: false, alt: { ko: '사진' } } },
    { ...hero, image: { assetId: ASSET_ID, decorative: true, url: '/image.png' } },
  ];
  for (const block of rejected) {
    expect(decodeDocument(JSON.stringify({ schemaVersion: 2, blocks: [block] }))).toBeNull();
  }
  expect(heroTitleProblem('😀'.repeat(50), true)).toBeNull();
  expect(heroTitleProblem(' ', false)).not.toBeNull();
  expect(heroTitleProblem('\ufeff', false)).not.toBeNull();
});

it('두 형태의 관리 이미지는 스키마 2 히어로에서만 읽고 직렬화한다', () => {
  const blocks = [
    { ...hero, image: { assetId: ASSET_ID, decorative: true } },
    { ...hero, image: { assetId: ASSET_ID, decorative: false, alt: { ko: '사진', en: 'Photo' } } },
  ];
  expect(decodeDocument(JSON.stringify({ schemaVersion: 1, blocks }))).toBeNull();
  const stored = JSON.stringify({ schemaVersion: 2, blocks });
  const decoded = decodeDocument(stored);
  if (!decoded) throw new Error('관리 이미지 참조를 읽을 수 없습니다.');
  expect(JSON.stringify(toDocument(toEditorBlocks(decoded)))).toBe(stored);
});

const story = {
  type: 'story',
  desktopSpan: 8,
  mobileSpan: 12,
  title: { ko: '국문 스토리', en: 'English story' },
  body: { ko: '첫 단락\n\n다음 단락', en: 'First paragraph\n\nSecond paragraph' },
};

it.each([
  [1, 'story'],
  [2, 'story'],
  [1, 'detail'],
  [2, 'detail'],
] as const)('스키마 %d의 %s 문단을 보존하고 비운 영문 본문만 뺀다', (schemaVersion, type) => {
  const block = { ...story, type };
  const original = { schemaVersion, blocks: [block] };
  const decoded = decodeDocument(JSON.stringify(original));
  expect(decoded).toEqual(original);
  if (!decoded) throw new Error('문서를 읽을 수 없습니다.');
  const edited = updateLocalizedBody(toEditorBlocks(decoded), type, 'en', '');
  expect(draftContentProblem(edited)).toBeNull();
  expect(toDocument(edited, decoded.schemaVersion)).toEqual({
    schemaVersion,
    blocks: [{ ...block, body: { ko: block.body.ko } }],
  });
});

it.each(['story', 'detail'])(
  '%s 본문에는 LF와 2,048 UTF-16 단위까지 허용하고 계약 밖 필드를 거절한다',
  (type) => {
    expect(localizedBodyProblem(`${'😀'.repeat(1023)}\n글`, true)).toBeNull();
    const invalid = [
      { ...story, body: undefined },
      { ...story, body: { en: 'Only English' } },
      { ...story, body: { ko: '본문', en: '' } },
      { ...story, body: { ko: '본문', en: '\n\u3164\u0300' } },
      { ...story, body: { ko: '본문', en: '\ufeff' } },
      { ...story, body: { ko: '본문', en: 'a\r\nb' } },
      { ...story, body: { ko: '본문', en: 'a\tb' } },
      { ...story, body: { ko: '본문', en: '\ud83d\n\ude00' } },
      { ...story, body: { ko: '본문', en: `${'😀'.repeat(1024)}\n` } },
      { ...story, body: { ko: '본문', en: '<b>HTML</b>' } },
      { ...story, body: { ko: '본문', jp: '非対応' } },
      { ...story, layout: 'panel' },
      { ...story, image: { assetId: ASSET_ID, decorative: true, url: '/image.png' } },
    ];
    for (const candidate of invalid) {
      const block = { ...candidate, type };
      expect(decodeDocument(JSON.stringify({ schemaVersion: 2, blocks: [block] }))).toBeNull();
    }
    expect(localizedBodyProblem(' ', false)).not.toBeNull();
    expect(localizedBodyProblem('\ufeff', false)).not.toBeNull();
    expect(localizedBodyProblem('\ud83d\n\ude00', false)).not.toBeNull();

    const blocks = [{ ...story, type, image: { assetId: ASSET_ID, decorative: true } }];
    expect(decodeDocument(JSON.stringify({ schemaVersion: 1, blocks }))).toBeNull();
    expect(decodeDocument(JSON.stringify({ schemaVersion: 2, blocks }))).toEqual({
      schemaVersion: 2,
      blocks,
    });
  },
);

it('스키마 1 초안에 이미지를 더해 저장하면 스키마 2 문서로 보낸다', async () => {
  const documentJson = JSON.stringify(toDocument(sampleBlocks));
  const base = decodeSnapshot({ ...snapshot, schemaVersion: 1, documentJson }, snapshot.pageId);
  const items = updateImageDecorative(
    [...toEditorBlocks(base.document), createTopLevelBlock(sampleBlocks, 'image', ASSET_ID, false)],
    'image',
    true,
  );
  const expected = JSON.stringify(toDocument(items, 1));
  expect(JSON.parse(expected).schemaVersion).toBe(2);
  const fetchImpl = vi.fn<typeof fetch>(async () =>
    Response.json({
      dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
      dataBody: { ...snapshot, version: 4, schemaVersion: 2, documentJson: expected },
    }),
  );
  const saved = await saveDraft(
    fetchImpl,
    new AbortController().signal,
    base,
    items,
    snapshot.pageId,
  );
  expect(saved.document.schemaVersion).toBe(2);
  expect(JSON.parse(String(fetchImpl.mock.calls[0]?.[1]?.body)).documentJson).toBe(expected);
});
