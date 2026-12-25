import { describe, expect, it } from 'vitest';
import {
  appendGroupBlock,
  blockAt,
  childKeysOf,
  createTopLevelBlock,
  descendantCount,
  documentSchemaVersion,
  findChildPath,
  moveGroupBlock,
  removeBlock,
  reorderBlocks,
  sampleBlocks,
  toDocument,
  toEditorBlocks,
  updateBlockSpan,
  updateImageAlt,
  updateImageAsset,
  updateImageDecorative,
  updateTextMark,
  type Block,
  type EditorBlock,
} from '@/app/grid-preview-prototype/grid-preview-model';

const ASSET_ID = '0f8fad5b-d9cb-469f-a165-70867728950e';
const NEXT_ASSET_ID = '3c2b1a09-8f7e-4d6c-9b5a-0123456789ab';

describe('그리드 미리보기 문서', () => {
  it('이동한 최상위 순서와 기존 그룹의 하위 문서를 유지한다', () => {
    const moved = reorderBlocks(sampleBlocks, 3, 1);
    expect(moved.map(({ key }) => key)).toEqual(['intro', 'group', 'product', 'look']);
    expect(sampleBlocks.map(({ key }) => key)).toEqual(['intro', 'product', 'look', 'group']);
    expect(toDocument(moved)).toEqual({
      schemaVersion: 1,
      blocks: [
        sampleBlocks[0]?.block,
        sampleBlocks[3]?.block,
        sampleBlocks[1]?.block,
        sampleBlocks[2]?.block,
      ],
    });
  });

  it('같은 자리나 범위를 벗어난 이동을 무시한다', () => {
    expect(reorderBlocks(sampleBlocks, 0, 0)).toBe(sampleBlocks);
    expect(reorderBlocks(sampleBlocks, 0, -1)).toBe(sampleBlocks);
    expect(reorderBlocks(sampleBlocks, 0, sampleBlocks.length)).toBe(sampleBlocks);
  });

  it('PC와 모바일 칸 수를 각각 바꾸고 참조를 문자열로 직렬화한다', () => {
    const desktop = updateBlockSpan(sampleBlocks, 'product', 'desktopSpan', 1);
    expect(desktop[1]?.block).toMatchObject({ desktopSpan: 1, mobileSpan: 12 });

    const mobile = updateBlockSpan(desktop, 'product', 'mobileSpan', 5);
    const json = JSON.stringify(toDocument(mobile));
    expect(JSON.parse(json).blocks.slice(1, 3)).toEqual([
      { type: 'product', desktopSpan: 1, mobileSpan: 5, productId: '9007199254740993' },
      { type: 'look', desktopSpan: 6, mobileSpan: 12, lookId: '9223372036854775807' },
    ]);
    expect(json).not.toContain('"key"');
    expect(json).not.toContain('"label"');
    expect(sampleBlocks[1]?.block).toMatchObject({ desktopSpan: 6, mobileSpan: 12 });
  });

  it('텍스트 구간의 요청된 서식만 바꾸고 기존 서식 순서와 나머지 블록을 보존한다', () => {
    expect(updateTextMark(sampleBlocks, 'intro', 0, 'bold', true)).toBe(sampleBlocks);
    expect(updateTextMark(sampleBlocks, 'intro', 1, 'italic', false)).toBe(sampleBlocks);
    expect(updateTextMark(sampleBlocks, 'intro', 2, 'bold', true)).toBe(sampleBlocks);
    expect(updateTextMark(sampleBlocks, 'product', 0, 'bold', true)).toBe(sampleBlocks);
    expect(updateTextMark(sampleBlocks, 'group', 0, 'bold', true, [1])).toBe(sampleBlocks);

    const italic = updateTextMark(sampleBlocks, 'intro', 1, 'italic', true);
    const both = updateTextMark(italic, 'intro', 1, 'bold', true);
    expect(updateTextMark(both, 'intro', 1, 'italic', true)).toBe(both);
    expect(both[0]?.block).toMatchObject({
      runs: [{ marks: ['bold'] }, { marks: ['italic', 'bold'] }],
    });
    expect(both[3]).toBe(sampleBlocks[3]);
    expect(sampleBlocks[0]?.block).toMatchObject({ runs: [{ marks: ['bold'] }, { marks: [] }] });

    const child = updateTextMark(both, 'group', 0, 'italic', false, [0]);
    expect(child[0]).toBe(both[0]);
    expect(child[3]?.block).toMatchObject({
      children: [{ runs: [{ marks: [] }, { marks: [] }] }, { type: 'group' }],
    });
    expect(sampleBlocks[3]?.block).toMatchObject({
      children: [{ runs: [{ marks: ['italic'] }, { marks: [] }] }, { type: 'group' }],
    });
  });

  it.each([0, 13, 1.5, Number.NaN])('허용 범위 밖 칸 수 %s를 무시한다', (span) => {
    expect(updateBlockSpan(sampleBlocks, 'product', 'desktopSpan', span)).toBe(sampleBlocks);
  });
});

describe('이미지 블록 편집(FE-2)', () => {
  function withImage(): EditorBlock[] {
    return [...sampleBlocks, createTopLevelBlock(sampleBlocks, 'image', ASSET_ID, false)];
  }

  it('확정한 자산으로 의미 있는 이미지를 만들고 판독과 같은 키 순서로 직렬화한다', () => {
    const items = withImage();
    expect(items.at(-1)).toMatchObject({ key: 'image', label: '이미지' });
    expect(JSON.stringify(items.at(-1)?.block)).toBe(
      JSON.stringify({
        type: 'image',
        desktopSpan: 12,
        mobileSpan: 12,
        assetId: ASSET_ID,
        decorative: false,
        alt: { ko: '', en: '' },
      }),
    );
    const again = [...items, createTopLevelBlock(items, 'image', NEXT_ASSET_ID, false)];
    expect(again.at(-1)).toMatchObject({ key: 'image-2', label: '이미지 2' });
  });

  it('스키마 1은 이미지가 생길 때만 2로 올리고, 2는 이미지를 모두 빼도 2를 유지한다', () => {
    expect(toDocument(sampleBlocks, 1).schemaVersion).toBe(1);
    expect(toDocument(withImage(), 1).schemaVersion).toBe(2);
    expect(toDocument(sampleBlocks, 2).schemaVersion).toBe(2);
    const nested = appendGroupBlock(sampleBlocks, 'group', [], 'image', ASSET_ID);
    expect(toDocument(nested, 1).schemaVersion).toBe(2);
    expect(documentSchemaVersion([], 1)).toBe(1);
    expect(documentSchemaVersion([], 2)).toBe(2);
  });

  it('교체·장식 여부·대체 텍스트를 바꾸고 같은 값이면 목록을 그대로 둔다', () => {
    const items = withImage();
    expect(updateImageAsset(items, 'image', ASSET_ID)).toBe(items);
    expect(updateImageAsset(items, 'intro', NEXT_ASSET_ID)).toBe(items);
    const replaced = updateImageAsset(items, 'image', NEXT_ASSET_ID);
    expect(replaced.at(-1)?.block).toMatchObject({ assetId: NEXT_ASSET_ID, decorative: false });

    const typed = updateImageAlt(replaced, 'image', 'ko', '봄 사진');
    expect(typed.at(-1)?.block).toMatchObject({ alt: { ko: '봄 사진', en: '' } });
    expect(updateImageAlt(typed, 'image', 'ko', '봄 사진')).toBe(typed);

    const decorative = updateImageDecorative(typed, 'image', true);
    expect(JSON.stringify(decorative.at(-1)?.block)).toBe(
      JSON.stringify({
        type: 'image',
        desktopSpan: 12,
        mobileSpan: 12,
        assetId: NEXT_ASSET_ID,
        decorative: true,
      }),
    );
    expect(updateImageDecorative(decorative, 'image', true)).toBe(decorative);
    // 장식 이미지는 대체 텍스트를 받지 않는다
    expect(updateImageAlt(decorative, 'image', 'en', 'Photo')).toBe(decorative);

    const restored = updateImageDecorative(decorative, 'image', false, { ko: '봄 사진', en: '' });
    expect(restored.at(-1)?.block).toMatchObject({
      decorative: false,
      alt: { ko: '봄 사진', en: '' },
    });
    expect(updateImageDecorative(decorative, 'image', false).at(-1)?.block).toMatchObject({
      alt: { ko: '', en: '' },
    });
  });

  it('그룹 안 이미지도 경로로 바꾼다', () => {
    const nested = appendGroupBlock(sampleBlocks, 'group', [], 'image', ASSET_ID);
    const group = nested[3]?.block as Extract<Block, { type: 'group' }>;
    expect(group.children.at(-1)).toMatchObject({ type: 'image', assetId: ASSET_ID });
    const edited = updateImageAlt(nested, 'group', 'en', 'Photo', [group.children.length - 1]);
    const editedGroup = edited[3]?.block as Extract<Block, { type: 'group' }>;
    expect(editedGroup.children.at(-1)).toMatchObject({ alt: { ko: '', en: 'Photo' } });
    expect(toEditorBlocks(toDocument(edited, 1)).map(({ key }) => key)).toEqual([
      'intro',
      'product',
      'look',
      'group',
    ]);
  });

  it('위쪽 블록을 지우고, 그룹을 지우면 하위 블록도 함께 사라진다', () => {
    expect(descendantCount(sampleBlocks[3]!.block)).toBe(4);
    expect(descendantCount(sampleBlocks[0]!.block)).toBe(0);
    expect(blockAt(sampleBlocks, 'group', [1, 0])).toMatchObject({ type: 'product' });
    expect(blockAt(sampleBlocks, 'group', [0, 0])).toBeUndefined();
    expect(blockAt(sampleBlocks, 'missing')).toBeUndefined();
    const removed = removeBlock(sampleBlocks, 'product');
    expect(removed.map(({ key }) => key)).toEqual(['intro', 'look', 'group']);
    expect(removeBlock(sampleBlocks, 'missing')).toBe(sampleBlocks);
    const empty = sampleBlocks.reduce((items, { key }) => removeBlock(items, key), sampleBlocks);
    // 빈 루트 배열은 서버가 받는 빈 초안이다
    expect(toDocument(empty)).toEqual({ schemaVersion: 1, blocks: [] });
  });

  it('지운 뒤 같은 유형을 더해도 키와 이름이 겹치지 않는다', () => {
    const items = [...sampleBlocks, createTopLevelBlock(sampleBlocks, 'product', '1', false)];
    expect(items.at(-1)).toMatchObject({ key: 'product-2', label: '상품 참조 2' });
    const removed = removeBlock(items, 'product');
    const added = createTopLevelBlock(removed, 'product', '2', false);
    expect(added).toMatchObject({ key: 'product-3', label: '상품 참조 3' });
  });

  it('하위 블록을 지워도 남은 형제의 고정 키는 그대로이고, 그룹의 마지막 하위 블록은 지우지 않는다', () => {
    const appended = appendGroupBlock(sampleBlocks, 'group', [], 'image', ASSET_ID);
    const before = childKeysOf(appended[3]!).map(({ key }) => key);
    expect(before).toHaveLength(3);
    expect(before.slice(0, 2)).toEqual(['c0', 'c1']);
    expect(findChildPath(appended, 'group', [before[2]!])).toEqual([2]);

    const removed = removeBlock(appended, 'group', [0]);
    const group = removed[3]!.block as Extract<Block, { type: 'group' }>;
    expect(group.children.map(({ type }) => type)).toEqual(['group', 'image']);
    expect(childKeysOf(removed[3]!).map(({ key }) => key)).toEqual(before.slice(1));
    // 앞 형제가 사라져도 같은 키는 같은 이미지를 가리킨다
    expect(findChildPath(removed, 'group', [before[2]!])).toEqual([1]);
    expect(findChildPath(removed, 'group', [before[0]!])).toBeNull();
    expect(findChildPath(removed, 'group', ['c1', 'c1'])).toEqual([0, 1]);
    expect(findChildPath(removed, 'missing')).toBeNull();
    expect(findChildPath(removed, 'group')).toEqual([]);

    // 중첩 그룹의 하위 블록을 지우고, 하나 남으면 더 지우지 않는다
    const nested = removeBlock(removed, 'group', [0, 1]);
    const nestedGroup = (nested[3]!.block as Extract<Block, { type: 'group' }>).children[0];
    expect(nestedGroup).toMatchObject({ children: [{ type: 'product' }] });
    expect(childKeysOf(nested[3]!)[0]?.children.map(({ key }) => key)).toEqual(['c0']);
    expect(removeBlock(nested, 'group', [0, 0])).toBe(nested);
    expect(removeBlock(nested, 'group', [5])).toBe(nested);
    // 문서에는 키가 없다
    expect(JSON.stringify(toDocument(nested))).not.toContain('childKeys');
  });
});

describe('그룹 하위 블록 순서', () => {
  const product = (productId: string): Block => ({
    type: 'product',
    desktopSpan: 3,
    mobileSpan: 6,
    productId,
  });
  const nested: Block = {
    type: 'group',
    desktopSpan: 12,
    mobileSpan: 12,
    children: [product('4'), product('5')],
  };
  const items: EditorBlock[] = [
    {
      key: 'picks',
      label: '상품 픽',
      block: {
        type: 'group',
        desktopSpan: 12,
        mobileSpan: 12,
        children: [product('1'), product('2'), product('3'), nested],
      },
    },
    sampleBlocks[0]!,
  ];
  const childrenOf = (list: EditorBlock[], path: number[] = []) =>
    (blockAt(list, 'picks', path) as Extract<Block, { type: 'group' }>).children;

  it.each([
    [0, 3, [1, 2, 3, 0]],
    [3, 0, [3, 0, 1, 2]],
    [1, 2, [0, 2, 1, 3]],
  ])('%i에서 %i로 옮기고 고정 키가 블록을 따라간다', (from, to, order) => {
    const before = childrenOf(items);
    const moved = moveGroupBlock(items, 'picks', [], from, to);
    const after = childrenOf(moved);

    // 블록 객체(내용·칸 수)와 다른 최상위 블록은 그대로다
    order.forEach((source, position) => expect(after[position]).toBe(before[source]));
    expect(moved[1]).toBe(items[1]);
    expect(moved[0]!.block).toMatchObject({ desktopSpan: 12, mobileSpan: 12 });
    expect(childKeysOf(moved[0]!).map(({ key }) => key)).toEqual(order.map((i) => `c${i}`));
    expect(findChildPath(moved, 'picks', [`c${from}`])).toEqual([to]);
    expect(findChildPath(moved, 'picks', ['c3', 'c1'])).toEqual([order.indexOf(3), 1]);
  });

  it('중첩 그룹 안에서 옮기고 바깥 그룹은 그대로 둔다', () => {
    const moved = moveGroupBlock(items, 'picks', [3], 0, 1);

    expect(childrenOf(moved, [3])).toEqual([product('5'), product('4')]);
    expect(childrenOf(moved)[0]).toBe(childrenOf(items)[0]);
    expect(findChildPath(moved, 'picks', ['c3', 'c0'])).toEqual([3, 1]);
  });

  it('범위 밖·같은 자리·그룹이 아니면 원본을 그대로 돌려준다', () => {
    for (const [from, to] of [
      [-1, 0],
      [0, -1],
      [4, 0],
      [0, 4],
      [1, 1],
    ] as const) {
      expect(moveGroupBlock(items, 'picks', [], from, to)).toBe(items);
    }
    expect(moveGroupBlock(items, 'picks', [0], 0, 1)).toBe(items);
    expect(moveGroupBlock(items, 'missing', [], 0, 1)).toBe(items);
    const sole = removeBlock(items, 'picks', [3, 0]);
    expect(moveGroupBlock(sole, 'picks', [3], 0, 1)).toBe(sole);
  });
});
