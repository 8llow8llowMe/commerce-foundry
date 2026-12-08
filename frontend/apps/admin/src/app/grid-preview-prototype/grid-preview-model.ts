import { arrayMove } from '@dnd-kit/sortable';

export const SPANS = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12] as const;
export type SpanField = 'desktopSpan' | 'mobileSpan';

type TextRun = { text: string; marks: ('bold' | 'italic')[] };

export type Block = Record<SpanField, number> &
  (
    | { type: 'group'; children: Block[] }
    | { type: 'text'; runs: TextRun[] }
    | { type: 'product'; productId: string }
    | { type: 'look'; lookId: string }
  );

export type DocumentV1 = { schemaVersion: 1; blocks: Block[] };

export type EditorBlock = {
  key: string;
  label: string;
  block: Block;
};

const productId = '9007199254740993';
const lookId = '9223372036854775807';

export const sampleBlocks: EditorBlock[] = [
  {
    key: 'intro',
    label: '소개 문구',
    block: {
      type: 'text',
      desktopSpan: 12,
      mobileSpan: 12,
      runs: [
        { text: '봄 기획전', marks: ['bold'] },
        { text: ' · 상품과 룩을 한 페이지에서 소개합니다.', marks: [] },
      ],
    },
  },
  {
    key: 'product',
    label: '상품 참조',
    block: { type: 'product', desktopSpan: 6, mobileSpan: 12, productId },
  },
  {
    key: 'look',
    label: '샘플 룩',
    block: { type: 'look', desktopSpan: 6, mobileSpan: 12, lookId },
  },
  {
    key: 'group',
    label: '샘플 그룹',
    block: {
      type: 'group',
      desktopSpan: 12,
      mobileSpan: 12,
      children: [
        {
          type: 'text',
          desktopSpan: 4,
          mobileSpan: 12,
          runs: [
            { text: '좁은 칸의 줄바꿈 예시', marks: ['italic'] },
            { text: ' · ' + 'ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789'.repeat(3), marks: [] },
          ],
        },
        {
          type: 'group',
          desktopSpan: 8,
          mobileSpan: 12,
          children: [
            { type: 'product', desktopSpan: 6, mobileSpan: 12, productId },
            { type: 'look', desktopSpan: 6, mobileSpan: 12, lookId },
          ],
        },
      ],
    },
  },
];

const BLOCK_NAMES = {
  text: { key: 'intro', label: '소개 문구' },
  product: { key: 'product', label: '상품 참조' },
  look: { key: 'look', label: '샘플 룩' },
  group: { key: 'group', label: '샘플 그룹' },
};

const NEW_TEXT: Block = {
  type: 'text',
  desktopSpan: 12,
  mobileSpan: 12,
  runs: [{ text: '새 소개 문구', marks: [] }],
};

const NEW_BLOCKS = {
  text: NEW_TEXT,
  product: { type: 'product', desktopSpan: 6, mobileSpan: 12, productId },
  look: { type: 'look', desktopSpan: 6, mobileSpan: 12, lookId },
  group: { type: 'group', desktopSpan: 12, mobileSpan: 12, children: [NEW_TEXT] },
} satisfies Record<Block['type'], Block>;

function toEditorBlock(block: Block, count: number): EditorBlock {
  const { key, label } = BLOCK_NAMES[block.type];
  return count === 1
    ? { key, label, block }
    : { key: `${key}-${count}`, label: `${label} ${count}`, block };
}

export function toEditorBlocks({ blocks }: DocumentV1): EditorBlock[] {
  const counts = { text: 0, product: 0, look: 0, group: 0 };
  return blocks.map((block) => toEditorBlock(block, ++counts[block.type]));
}

export function createTopLevelBlock(
  items: EditorBlock[],
  type: Block['type'],
  referenceId?: string,
): EditorBlock {
  const count = items.filter(({ block }) => block.type === type).length;
  const block =
    type === 'product' && referenceId !== undefined
      ? { ...NEW_BLOCKS.product, productId: referenceId }
      : NEW_BLOCKS[type];
  return toEditorBlock(block, count + 1);
}

export function reorderBlocks(items: EditorBlock[], from: number, to: number): EditorBlock[] {
  if (from === to || from < 0 || to < 0 || from >= items.length || to >= items.length) return items;
  return arrayMove(items, from, to);
}

export function updateBlockSpan(
  items: EditorBlock[],
  key: string,
  field: SpanField,
  span: number,
): EditorBlock[] {
  if (!Number.isInteger(span) || span < 1 || span > 12) return items;
  return items.map((item) =>
    item.key === key ? { ...item, block: { ...item.block, [field]: span } } : item,
  );
}

export function updateTextRun(
  items: EditorBlock[],
  key: string,
  index: number,
  text: string,
): EditorBlock[] {
  const position = items.findIndex((item) => item.key === key);
  const item = items[position];
  if (!item || item.block.type !== 'text') return items;
  const run = item.block.runs[index];
  if (!run || run.text === text) return items;
  const runs = [...item.block.runs];
  runs[index] = { ...run, text };
  const next = [...items];
  next[position] = { ...item, block: { ...item.block, runs } };
  return next;
}

export function updateProductReference(
  items: EditorBlock[],
  key: string,
  productId: string,
): EditorBlock[] {
  return items.map((item) =>
    item.key === key && item.block.type === 'product' && item.block.productId !== productId
      ? { ...item, block: { ...item.block, productId } }
      : item,
  );
}

export function toDocument(items: EditorBlock[]): DocumentV1 {
  return { schemaVersion: 1, blocks: items.map(({ block }) => block) };
}
