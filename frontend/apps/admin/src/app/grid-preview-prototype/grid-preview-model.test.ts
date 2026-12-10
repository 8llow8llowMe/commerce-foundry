import { describe, expect, it } from 'vitest';
import {
  reorderBlocks,
  sampleBlocks,
  toDocument,
  updateBlockSpan,
  updateTextMark,
} from '@/app/grid-preview-prototype/grid-preview-model';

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
