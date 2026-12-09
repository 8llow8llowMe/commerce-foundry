import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

import { routing } from './approvals.ts';
import { validateMappings } from './validate-mappings.ts';

const validFile = new URL('./valid.json', import.meta.url);
const invalidFile = new URL('./invalid.json', import.meta.url);
const [ko, en] = JSON.parse(readFileSync(validFile, 'utf8')) as Record<string, string>[];

test('국문과 영문 경로를 승인하고 완전히 같은 행을 합친다', () => {
  assert.deepEqual(validateMappings([ko, en, ko]), {
    accepted: 2,
    duplicates: [{ row: 3, firstRow: 1 }],
    issues: [],
  });
});

test('같은 구 경로의 충돌, 미승인 대상, 영문 canonical 불일치를 함께 보고한다', () => {
  const input: unknown = JSON.parse(readFileSync(invalidFile, 'utf8'));
  assert.deepEqual(validateMappings(input), {
    accepted: 0,
    duplicates: [],
    issues: [
      { row: 1, code: 'CONFLICTING_LEGACY_PATH' },
      { row: 2, code: 'CONFLICTING_LEGACY_PATH' },
      { row: 2, code: 'UNAPPROVED_SOURCE' },
      { row: 3, code: 'UNAPPROVED_TARGET' },
      { row: 4, code: 'INVALID_LOCALE_PATH' },
    ],
  });
});

test('합성 원천 승인 근거에 주소, 사이트, 원천 구분과 대소문자를 정확히 대조한다', () => {
  const variations = [
    { sourceSite: 'other-synthetic-store' },
    { sourceSystem: 'OTHER' },
    { sourceKey: 'p00000001' },
    { sourceKey: 'P00000001 ' },
    { legacyPath: '/legacy/Catalog/101' },
    { legacyPath: '/legacy/catalog/103' },
  ];
  for (const variation of variations) {
    const report = validateMappings([{ ...ko, ...variation }]);
    assert.equal(report.accepted, 0);
    assert.deepEqual(report.issues[0], { row: 1, code: 'UNAPPROVED_SOURCE' });
  }
});

test('구 경로 변형을 정규화해 통과시키지 않는다', () => {
  const paths = [
    'https://store.example.test/legacy/catalog/101',
    '//legacy/catalog/101',
    '/legacy//catalog/101',
    '/legacy/./catalog/101',
    '/legacy/unused/../catalog/101',
    '/legacy/%2e/catalog/101',
    '/legacy%2fcatalog/101',
    '/legacy%252fcatalog/101',
    '/legacy\\catalog/101',
    '/legacy/catalog/101\n',
    '/legacy/catalog/101?product=101',
    '/legacy/catalog/101#product',
  ];
  for (const legacyPath of paths) {
    assert.deepEqual(validateMappings([{ ...ko, legacyPath }]).issues, [
      { row: 1, code: 'INVALID_LEGACY_PATH' },
    ]);
  }
});

test('승인된 키와 다른 상품 ID는 존재하는 공개 대상이어도 거절한다', () => {
  for (const target of ['/products/9004', '/products/09001', '/products/9223372036854775807']) {
    assert.deepEqual(validateMappings([{ ...ko, target }]).issues, [
      { row: 1, code: 'UNAPPROVED_TARGET' },
    ]);
  }
});

test('같은 원천 키가 서로 다른 상품 ID를 가리키면 모든 관련 행을 보류한다', () => {
  const report = validateMappings([ko, { ...en, target: '/en/products/9004' }]);
  assert.equal(report.accepted, 0);
  assert.deepEqual(report.issues, [
    { row: 1, code: 'CONFLICTING_SOURCE_KEY' },
    { row: 2, code: 'CONFLICTING_SOURCE_KEY' },
    { row: 2, code: 'UNAPPROVED_TARGET' },
  ]);
});

test('승인된 언어와 정식 주소만 허용한다', () => {
  const variations = [
    { locale: 'en', target: '/en/products/9001' },
    { locale: 'ja', target: '/ja/products/9001' },
    { target: '/ko/products/9001' },
    { target: '/en/products/9001' },
    { target: '/products/9001/' },
    { target: '/products/9001?q=1' },
    { target: '/products/9001#item' },
    { target: 'https://store.example.test/products/9001' },
    { target: 'https://other.example.test/products/9001' },
    { target: '/shop' },
  ];
  for (const variation of variations) {
    assert.deepEqual(validateMappings([{ ...ko, ...variation }]).issues, [
      { row: 1, code: 'INVALID_LOCALE_PATH' },
    ]);
  }
  assert.deepEqual(validateMappings([en], { ...routing, locales: ['ko'] }).issues, [
    { row: 1, code: 'INVALID_LOCALE_PATH' },
  ]);
});

test('언어 전용 호스트로 이동하는 경우 canonical 절대 URL을 대조한다', () => {
  const hosted = { ...routing, hosts: { en: 'en.store.example.test' } };
  assert.equal(
    validateMappings([{ ...en, target: 'https://en.store.example.test/products/9001' }], hosted)
      .accepted,
    1,
  );
  assert.deepEqual(validateMappings([en], hosted).issues, [
    { row: 1, code: 'INVALID_LOCALE_PATH' },
  ]);
});

test('행 또는 배열의 구조 오류와 CLI 종료 상태를 확인한다', () => {
  assert.deepEqual(validateMappings([]).issues, [{ row: 0, code: 'INVALID_INPUT' }]);
  assert.deepEqual(validateMappings({}).issues, [{ row: 0, code: 'INVALID_INPUT' }]);
  assert.deepEqual(validateMappings([null, { ...ko, target: 9001 }]).issues, [
    { row: 1, code: 'INVALID_ROW' },
    { row: 2, code: 'INVALID_ROW' },
  ]);

  const script = fileURLToPath(new URL('./validate.ts', import.meta.url));
  for (const [file, expectedStatus] of [
    [validFile, 0],
    [invalidFile, 1],
  ] as const) {
    const result = spawnSync(process.execPath, [script, fileURLToPath(file)], { encoding: 'utf8' });
    assert.equal(result.status, expectedStatus, result.stderr);
    assert.deepEqual(
      JSON.parse(result.stdout),
      validateMappings(JSON.parse(readFileSync(file, 'utf8'))),
    );
  }
});
