import assert from 'node:assert/strict';
import { once } from 'node:events';
import { readFileSync } from 'node:fs';
import { createServer, request, type IncomingMessage } from 'node:http';
import { text } from 'node:stream/consumers';
import { after, before, test } from 'node:test';

import { validateMappings } from './validate-mappings.ts';

const loopback = '127.0.0.1';
const cases = [
  { locale: 'ko', legacyPath: '/legacy/catalog/101', canonical: '/products/9001' },
  { locale: 'en', legacyPath: '/legacy/en/catalog/101', canonical: '/en/products/9001' },
] as const;

function readFixture(name: 'valid' | 'invalid'): unknown {
  return JSON.parse(readFileSync(new URL(`./${name}.json`, import.meta.url), 'utf8'));
}

function syntheticServer(input: unknown) {
  const report = validateMappings(input);
  assert.deepEqual(report.issues, [], '승인된 합성 매핑만 응답 서버에 올린다');
  const mappings = input as { legacyPath: string; target: string }[];
  const redirects = new Map(mappings.map(({ legacyPath, target }) => [legacyPath, target]));
  assert.equal(redirects.size, report.accepted);

  return createServer((req, res) => {
    const host = `${loopback}:${req.socket.localPort}`;
    if (req.headers.host !== host || (req.method !== 'GET' && req.method !== 'HEAD')) {
      res.writeHead(404).end();
      return;
    }

    // 원문 경로를 대조하고 구 쿼리를 Location에 전달하지 않는다.
    const rawTarget = req.url ?? '';
    const [legacyPath = ''] = rawTarget.split('?', 1);
    const target = redirects.get(legacyPath);
    if (target) {
      res.writeHead(301, { Location: target }).end();
      return;
    }

    // 최종 페이지 fixture는 리다이렉트 표와 별개로 고정한다.
    const page = cases.find(({ canonical }) => canonical === rawTarget);
    if (page) {
      res
        .writeHead(200, {
          'Content-Language': page.locale,
          Link: `<http://${host}${page.canonical}>; rel="canonical"`,
        })
        .end('synthetic product 9001');
      return;
    }

    res.writeHead(404).end();
  });
}

const server = syntheticServer(readFixture('valid'));
let port: number;

before(async () => {
  server.listen(0, loopback);
  await once(server, 'listening');
  const address = server.address();
  assert(address && typeof address !== 'string');
  port = address.port;
});

after(() => server[Symbol.asyncDispose]());

async function response(method: 'GET' | 'HEAD', path: string, host = `${loopback}:${port}`) {
  // HTTP 클라이언트가 구 경로를 정규화하거나 리다이렉트를 자동 추적하지 않게 한다.
  const res = await new Promise<IncomingMessage>((resolve, reject) => {
    const req = request(
      {
        hostname: loopback,
        port,
        method,
        path,
        headers: { Host: host },
        agent: false,
        signal: AbortSignal.timeout(5_000),
      },
      resolve,
    );
    req.once('error', reject);
    req.end();
  });
  return { status: res.statusCode, headers: res.headers, body: await text(res) };
}

for (const method of ['GET', 'HEAD'] as const) {
  for (const { locale, legacyPath, canonical } of cases) {
    test(`${method} ${locale} 승인 경로는 첫 301 이후 한 번에 canonical에 도달한다`, async () => {
      for (const query of ['', '?utm_source=synthetic&next=%2Fignored&tag=1&tag=2']) {
        const first = await response(method, legacyPath + query);
        assert.equal(first.status, 301);
        const location = first.headers.location;
        assert.equal(location, canonical);
        assert(location);

        const final = await response(method, location);
        assert.equal(final.status, 200);
        assert.equal(final.headers.location, undefined);
        assert.equal(final.headers['content-language'], locale);
        assert.equal(
          final.headers.link,
          `<http://${loopback}:${port}${canonical}>; rel="canonical"`,
        );
        assert.equal(final.body, method === 'GET' ? 'synthetic product 9001' : '');
      }
    });
  }

  test(`${method} 미승인 경로와 호스트에는 리다이렉트가 없다`, async () => {
    for (const path of [
      '/legacy/catalog/102',
      '/legacy/catalog/103',
      '/legacy/catalog/104',
      '/legacy/catalog/999',
      '/legacy/catalog/./101',
      '/legacy/catalog/%31%30%31',
      '/legacy//catalog/101',
      '/legacy/catalog/101/',
      '/account',
      '/checkout',
      '/api/v1/products/9001',
      '/asset.png',
    ]) {
      const rejected = await response(method, path + '?utm_source=synthetic');
      assert.equal(rejected.status, 404, path);
      assert.equal(rejected.headers.location, undefined, path);
    }

    const rejectedHost = await response(method, cases[0].legacyPath, 'unapproved.example.test');
    assert.equal(rejectedHost.status, 404);
    assert.equal(rejectedHost.headers.location, undefined);
  });
}

test('충돌과 미승인 대상이 들어 있는 매핑은 응답 서버에 올리지 않는다', () => {
  assert.throws(() => syntheticServer(readFixture('invalid')), /승인된 합성 매핑만/);
});
