import type { HomeMediaSlot } from '@cf/ui';
import type { ProductListItem } from '@/lib/catalog/types';

export const fixtureProductId = '9007199254740993';
export const fixtureLookId = '9223372036854775807';
export const fixtureLongWord = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789'.repeat(8);

// 미리보기 전용 합성 이미지. 외부 이미지 주소를 요청하지 않는다.
const productImage =
  'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAADAAAABABAMAAACuDul1AAAAD1BMVEXo4Nbazb2JYEdwTTyfdlhNvPxSAAAAu0lEQVR42t1T2xEDIQhciQVoB8xVkP6LcSwhBSQmP5GLCt5jMvmIHyfnsqyAAH+3CKD1z1djAUpmoGRxM/myE3UHslhhcI9ualgAzU5UBg9322KkWgoxKiNVz6FWudt3JFjkM2f41VwA3LMCJMA9rFDBAmhq9RpNpP0dZAsIh0MpAM8ZFxVwOJGHDVzVWlWt8AEINRqhnKbxVPoRe0//1hqfTzydYJhO7Q2H3m4zN3DNrcgag/LVRv0SeAHBbxwJeOv0jgAAAABJRU5ErkJggg==';
const lookImage =
  'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAADAAAABABAMAAACuDul1AAAAD1BMVEXm4tjazrlaaVdAVUZ/iXAhTg5mAAAA1ElEQVR42t1TQRKDIAxcIg8wP2B8Qf//GIcf1Ae02IsEwQRtp9NDOYTIssmyIPB3gwAqXz4nE5BiAFKUbSZfZqJmQUZQGKFFT3tYAPVWVEY4aDtjzNkKSTJjzjsPXsVmvnDAJKHP8CWdADyiAsyAe1qlRgugbtb2qCpdv8FgAePbpRQg9BmDCjh8cA4buKle5V7jDhAqG6UG7f9YAYCmsO/BrhHkt1619xHwXK8x1kWVe4djrBFwvFfJ5cnXcpfy5FWvUs9EV6miJJEONbb4hYv6JfACXZ4mLdI8zK4AAAAASUVORK5CYII=';

const product: ProductListItem = {
  productId: fixtureProductId,
  name: '코튼 셔츠 원피스',
  thumbnail: {
    imageId: '1',
    url: productImage,
    width: 48,
    height: 64,
    altText: '코튼 셔츠 원피스 예시 이미지',
  },
  hoverImage: null,
  salePrice: { amount: 79000, currency: 'KRW' },
  listPrice: null,
  discountRate: null,
  hasOptionSurcharge: false,
  saleStatus: { code: 'ON_SALE', name: '판매중', description: '' },
  customOrder: false,
  preorder: false,
};

const look: HomeMediaSlot = {
  image: {
    src: lookImage,
    alt: '셔츠 원피스와 가방을 연출한 예시 이미지',
    width: 48,
    height: 64,
  },
  placeholder: '룩 이미지 준비 중',
};

export const pageDocumentGridFixture = {
  documentJson: JSON.stringify({
    schemaVersion: 1,
    blocks: [
      {
        type: 'text',
        desktopSpan: 12,
        mobileSpan: 12,
        runs: [
          { text: '가벼운 코튼', marks: ['bold'] },
          { text: ' · 셔츠 원피스와 함께하는 봄', marks: [] },
        ],
      },
      { type: 'product', desktopSpan: 6, mobileSpan: 12, productId: fixtureProductId },
      { type: 'unknown-fixture-root', desktopSpan: 6, mobileSpan: 12 },
      { type: 'look', desktopSpan: 6, mobileSpan: 12, lookId: fixtureLookId },
      {
        type: 'group',
        desktopSpan: 12,
        mobileSpan: 12,
        children: [
          {
            type: 'text',
            desktopSpan: 4,
            mobileSpan: 12,
            runs: [
              { text: '좁은 칸에서도 줄바꿈되는 긴 문구', marks: ['italic'] },
              { text: ' · ' + fixtureLongWord, marks: [] },
            ],
          },
          { type: 'unknown-fixture-child', desktopSpan: 4, mobileSpan: 12 },
          {
            type: 'group',
            desktopSpan: 8,
            mobileSpan: 12,
            children: [
              { type: 'product', desktopSpan: 6, mobileSpan: 6, productId: fixtureProductId },
              { type: 'look', desktopSpan: 6, mobileSpan: 6, lookId: fixtureLookId },
            ],
          },
        ],
      },
    ],
  }),
  productsById: new Map([[fixtureProductId, product]]),
  looksById: new Map([[fixtureLookId, look]]),
};

const oneColumn = { desktopSpan: 1, mobileSpan: 1 };

function snugRow(text: string, tail: object) {
  return [
    {
      type: 'text',
      desktopSpan: 11,
      mobileSpan: 11,
      runs: [{ text, marks: [] }],
    },
    tail,
  ];
}

const tightText = {
  type: 'text',
  ...oneColumn,
  runs: [{ text: 'W', marks: ['bold', 'italic'] }],
};
const innerGroup = { type: 'group', ...oneColumn, children: snugRow('안', tightText) };
const middleGroup = { type: 'group', ...oneColumn, children: snugRow('중간', innerGroup) };
const outerGroup = { type: 'group', ...oneColumn, children: snugRow('바깥', middleGroup) };

export const pageDocumentGridTightFixture = {
  documentJson: JSON.stringify({
    schemaVersion: 1,
    blocks: snugRow('첫 줄', outerGroup),
  }),
};
