import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const adminSrc = new URL('../../../../../../frontend/apps/admin/src/', import.meta.url);
const config = new URL('../../main/resources/application.yml', import.meta.url);

const hooks = registerHooks({
  resolve(specifier, context, nextResolve) {
    if (specifier.startsWith('@/')) {
      return nextResolve(new URL(specifier.slice(2) + '.ts', adminSrc).href, context);
    }
    if (specifier === '@cf/api-client') {
      return {
        // guideOf를 로드할 때만 필요한 연결이다. 출시 검증에서 API 호출은 발생하면 안 된다.
        url: 'data:text/javascript,export function apiFetch() { throw new Error("Unexpected API call"); }',
        shortCircuit: true,
      };
    }
    return nextResolve(specifier, context);
  },
});
const { ALL_TOURS } = await import(new URL('lib/tour/tours.ts', adminSrc).href);
const { guideOf, isTourStatus } = await import(new URL('lib/tour/onboarding-api.ts', adminSrc).href);
hooks.deregister();

function versionsByKey(guides, label) {
  assert.ok(Array.isArray(guides) && guides.length > 0, label + ' 목록이 비어 있습니다.');
  const versions = new Map();
  for (const { key, version } of guides) {
    assert.ok(typeof key === 'string' && /^[a-z][a-z0-9-]{0,63}$/.test(key), label + ' 키 형식 오류');
    assert.ok(
      Number.isInteger(version) && version > 0 && version <= 2_147_483_647,
      label + ' 버전 범위 오류: ' + key,
    );
    assert.ok(!versions.has(key), label + ' 중복 키: ' + key);
    versions.set(key, version);
  }
  return versions;
}

function assertReleasedGuides(released, server) {
  const expected = versionsByKey(released, 'FE');
  const actual = versionsByKey(server, 'BE');
  for (const [key, version] of expected) {
    assert.ok(actual.has(key), 'BE 미등록: ' + key);
    assert.equal(actual.get(key), version, 'BE 버전 불일치: ' + key);
  }
}

function configuredGuides() {
  const yamlToJson = [
    'import json, sys, yaml',
    'with open(sys.argv[1], encoding="utf-8") as config:',
    '    guides = yaml.safe_load(config)["operations"]["onboarding"]["guides"]',
    'print(json.dumps(guides))',
  ].join('\n');
  return JSON.parse(
    execFileSync('python3', ['-c', yamlToJson, fileURLToPath(config)], { encoding: 'utf8' }),
  );
}

const released = ALL_TOURS.map(({ id }) => guideOf(id)).filter((guide) => guide !== null);

test('실제 도움말 저장 대상 ' + released.length + '개의 키·버전이 Operations 기본 설정에 있다', () => {
  assertReleasedGuides(released, configuredGuides());
});

const consoleGuide = { key: 'console', version: 1 };
const menuGuide = { key: 'store-navigation', version: 1 };
const expected = [consoleGuide, menuGuide];
const differences = [
  ['출시 키 누락', [consoleGuide], /BE 미등록: store-navigation/],
  ['출시 키 버전 불일치', [consoleGuide, { ...menuGuide, version: 2 }], /BE 버전 불일치: store-navigation/],
  ['서버 키 중복', [...expected, menuGuide], /BE 중복 키: store-navigation/],
  [
    '서버 버전 범위 초과',
    [consoleGuide, { ...menuGuide, version: 2_147_483_648 }],
    /BE 버전 범위 오류: store-navigation/,
  ],
];
for (const [name, server, error] of differences) {
  test(name + '에서 실패한다', () => {
    assert.throws(() => assertReleasedGuides(expected, server), error);
  });
}

test('FE 키가 여러 버전으로 들어오면 실패한다', () => {
  const duplicateKey = [consoleGuide, menuGuide, { ...menuGuide, version: 2 }];
  assert.throws(() => assertReleasedGuides(duplicateKey, expected), /FE 중복 키: store-navigation/);
});

test('목록 순서 차이와 서버 선등록 키를 허용한다', () => {
  const preRegisteredGuide = { key: 'future-guide', version: 1 };
  assertReleasedGuides(expected, [preRegisteredGuide, menuGuide, consoleGuide]);
});

function responseGuides(response) {
  assert.equal(response?.dataHeader?.success, true, 'GET 응답의 성공 봉투가 필요합니다.');
  const tours = response?.dataBody?.tours;
  assert.ok(Array.isArray(tours), 'GET 응답에 dataBody.tours가 없습니다.');
  return tours.map(({ guideKey, guideVersion, status }) => {
    assert.ok(isTourStatus(status?.code), 'GET 응답 상태 코드 오류: ' + guideKey);
    return { key: guideKey, version: guideVersion };
  });
}

test('출시 목록이 있어도 실패 응답은 거부한다', () => {
  const failedResponse = {
    dataHeader: { success: false },
    dataBody: {
      tours: [{ guideKey: 'store-navigation', guideVersion: 1, status: { code: 'NOT_STARTED' } }],
    },
  };
  assert.throws(() => responseGuides(failedResponse), /GET 응답의 성공 봉투/);
});

const responsePath = process.env.ONBOARDING_ME_RESPONSE;
if (responsePath !== undefined) {
  test('인가된 GET 응답의 상태 및 키·버전이 실제 출시 대상과 맞는다', () => {
    const response = JSON.parse(readFileSync(responsePath, 'utf8'));
    assertReleasedGuides(released, responseGuides(response));
  });
}
