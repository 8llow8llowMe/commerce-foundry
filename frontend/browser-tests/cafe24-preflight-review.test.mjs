// Build the admin app from frontend/ before running this synthetic browser test.
// NODE_PATH=<playwright-core node_modules> CHROMIUM_PATH=/usr/bin/chromium node --test browser-tests/cafe24-preflight-review.test.mjs
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, readFile, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const host = '127.0.0.1';
const jobs = '/api/v1/admin/jobs';
const register = jobs + '/cafe24-product-preflights';
const oldId = '48001';
const newId = '48002';
const managerId = '48003';
const readyProduct = '019abcde-0000-7000-8000-000000000001';
const readySku = '019abcde-0000-7000-8000-000000000002';
const resultName = 'cafe24-product-preflight.json';
const attachment = {
  products: {
    inspectedRows: 1,
    acceptedRows: 1,
    rejectedRows: 0,
    issueCounts: { WEIGHT_INVALID: 1 },
    issues: [{ rowNumber: 1, field: 'weightGrams', code: 'WEIGHT_INVALID' }],
  },
  options: {
    inspectedSkuRows: 1,
    normalizedProducts: 0,
    normalizedSkus: 0,
    issueCounts: { OPTION_SKU_MISSING: 1, OPTION_PRODUCT_NOT_FOUND: 1 },
    issues: [
      { sourceFile: 'PRODUCT', rowNumber: 1, field: 'skus', code: 'OPTION_SKU_MISSING' },
      { sourceFile: 'SKU', rowNumber: 1, field: 'sourceKey', code: 'OPTION_PRODUCT_NOT_FOUND' },
    ],
  },
};
const bytes = Buffer.from(JSON.stringify(attachment));
const claimsToken = (sub, role) =>
  'e30.' + Buffer.from(JSON.stringify({ sub, role })).toString('base64url') + '.fixture';
const owner = claimsToken('501', 'OWNER');
const manager = claimsToken('502', 'MANAGER');

function reply(response, status, body, code = null) {
  response.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
  response.end(
    JSON.stringify({ dataHeader: { success: status < 400, resultCode: code }, dataBody: body }),
  );
}

function job(jobId, code = 'SUCCEEDED') {
  return {
    jobId,
    type: 'CAFE24_PRODUCT_PREFLIGHT',
    typeName: '상품 CSV 사전 검증',
    status: { code, name: code === 'SUCCEEDED' ? '성공' : '대기', description: '' },
    progressPercent: code === 'SUCCEEDED' ? 100 : null,
    progressMessage: null,
    notice: null,
    cancellable: false,
    requestedAt: '2026-01-13T00:00:00Z',
    finishedAt: code === 'SUCCEEDED' ? '2026-01-13T00:01:00Z' : null,
  };
}

async function listen(server) {
  server.listen(0, host);
  await once(server, 'listening');
  return server.address().port;
}

async function startAdmin(t, gatewayOrigin) {
  const runtime = await mkdtemp(join(tmpdir(), 'cf-cafe24-review-'));
  let child;
  let closed;
  t.after(async () => {
    if (child?.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
    await closed;
    await rm(runtime, { recursive: true, force: true, maxRetries: 3 });
  });
  const next = join(import.meta.dirname, '../apps/admin/.next');
  const cwd = join(runtime, 'apps/admin');
  await cp(join(next, 'standalone'), runtime, {
    recursive: true,
    verbatimSymlinks: true,
    filter: (source) => !basename(source).startsWith('.env'),
  });
  await cp(join(next, 'static'), join(cwd, '.next/static'), { recursive: true });
  const probe = createServer();
  const port = await listen(probe);
  await new Promise((resolve) => probe.close(resolve));
  child = spawn(process.execPath, ['server.js'], {
    cwd,
    env: {
      HOSTNAME: host,
      PORT: String(port),
      GATEWAY_URL: gatewayOrigin,
      NEXT_TELEMETRY_DISABLED: '1',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  const ready = Promise.withResolvers();
  let logs = '';
  const read = (chunk) => {
    logs = (logs + chunk).slice(-8000);
    if (logs.includes('Ready in')) ready.resolve();
  };
  child.stdout.on('data', read);
  child.stderr.on('data', read);
  child.once('error', ready.reject);
  closed = new Promise((resolve) =>
    child.once('close', () => {
      resolve();
      ready.reject(new Error('Admin stopped\n' + logs));
    }),
  );
  await Promise.race([
    ready.promise,
    delay(25_000, null, { ref: false }).then(() => assert.fail('Admin not ready\n' + logs)),
  ]);
  return 'http://' + host + ':' + port;
}

test(
  '카페24 합성 상품·SKU 결과 확인, 보관 만료와 새 입력 등록',
  { timeout: 100_000 },
  async (t) => {
    const requests = [];
    let resultCalls = 0;
    let attachmentReads = 0;
    let gatewayOrigin;
    const gateway = createServer(async (req, res) => {
      const { pathname: path, search } = new URL(req.url, 'http://' + host);
      if (path === '/synthetic-result' && search === '?fixture=signing' && req.method === 'GET') {
        attachmentReads += 1;
        res.writeHead(200, {
          'Content-Type': 'application/octet-stream',
          'Content-Disposition': 'attachment; filename="' + resultName + '"',
          'Cache-Control': 'private, no-store',
        });
        return res.end(bytes);
      }
      const bearer = req.headers.authorization;
      if (
        (bearer === 'Bearer ' + owner || bearer === 'Bearer ' + manager) &&
        path === '/api/v1/admin/onboarding/me'
      ) {
        return reply(res, 200, {
          tours: [
            { guideKey: 'console', guideVersion: 1, status: { code: 'COMPLETED', name: '완료' } },
          ],
          tasks: [],
        });
      }
      if (bearer === 'Bearer ' + owner) {
        if (path === jobs + '/' + oldId && req.method === 'GET') return reply(res, 200, job(oldId));
        if (path === jobs + '/' + newId && req.method === 'GET')
          return reply(res, 200, job(newId, 'QUEUED'));
        if (path === jobs + '/' + oldId + '/result-download' && req.method === 'POST') {
          resultCalls += 1;
          if (resultCalls > 1) return reply(res, 410, null, 'JOB_023');
          return reply(res, 200, {
            url: gatewayOrigin + '/synthetic-result?fixture=signing',
            expiresAt: new Date(Date.now() + 60_000).toISOString(),
            fileName: resultName,
            contentType: 'application/json',
            sizeBytes: bytes.length,
          });
        }
        if (path === register && req.method === 'POST') {
          const chunks = [];
          for await (const chunk of req) chunks.push(chunk);
          requests.push({
            body: JSON.parse(Buffer.concat(chunks).toString()),
            key: req.headers['idempotency-key'],
          });
          res.setHeader('Location', jobs + '/' + newId);
          return reply(res, 202, { jobId: newId });
        }
      }
      if (
        bearer === 'Bearer ' + manager &&
        path === jobs + '/' + managerId &&
        req.method === 'GET'
      ) {
        return reply(res, 200, job(managerId));
      }
      return reply(res, 404, null, 'JOB_001');
    });
    gatewayOrigin = 'http://' + host + ':' + (await listen(gateway));
    t.after(() => new Promise((resolve) => gateway.close(resolve)));

    const origin = await startAdmin(t, gatewayOrigin);
    const browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
      args: ['--no-proxy-server'],
    });
    t.after(() => browser.close());
    async function signedPage(token) {
      const context = await browser.newContext({ acceptDownloads: true, serviceWorkers: 'block' });
      await context.route('**/*', (route) => {
        const url = new URL(route.request().url());
        const allowed =
          url.origin === origin ||
          (url.origin === gatewayOrigin && url.pathname === '/synthetic-result');
        return allowed ? route.continue() : route.abort();
      });
      // 이 합성 운영자는 콘솔 시작 안내를 이미 마쳤다.
      await context.addInitScript(() =>
        localStorage.setItem('cf_admin_tour_seen', JSON.stringify(['console'])),
      );
      await context.addCookies([
        { name: 'cf_admin_at', value: token, url: origin, httpOnly: true },
      ]);
      const page = await context.newPage();
      page.setDefaultTimeout(12_000);
      return page;
    }

    const page = await signedPage(owner);
    await page.goto(origin + '/jobs/' + oldId);
    const downloadButton = page.getByRole('button', { name: '검증 결과 다운로드' });
    await downloadButton.waitFor({ state: 'visible' });
    assert.equal(resultCalls, 0);
    assert.equal(attachmentReads, 0);
    assert.match(await page.getByRole('main').innerText(), /OPTION_SKU_MISSING/);
    assert.match(await page.getByRole('main').innerText(), /OPTION_PRODUCT_NOT_FOUND/);
    const [download] = await Promise.all([page.waitForEvent('download'), downloadButton.click()]);
    assert.equal(download.suggestedFilename(), resultName);
    assert.deepEqual(JSON.parse(await readFile(await download.path(), 'utf8')), attachment);
    assert.equal(resultCalls, 1);
    assert.equal(attachmentReads, 1);
    assert.ok(!(await page.getByRole('main').innerText()).includes('fixture=signing'));

    await downloadButton.click();
    await page.getByText('사전 검증 결과의 보관 기간이 지났습니다.', { exact: true }).waitFor();
    assert.equal(await downloadButton.isDisabled(), true);
    assert.equal(resultCalls, 2);
    assert.equal(attachmentReads, 1);

    const start = page.getByRole('link', { name: /새 사전 검증/ });
    assert.equal(await start.getAttribute('href'), '/jobs/cafe24-preflight');
    await start.click();
    await page.waitForURL(origin + '/jobs/cafe24-preflight');
    await page.locator('#preflight-mode').selectOption('pair');
    const productInput = page.locator('#preflight-source-id');
    const skuInput = page.locator('#preflight-sku-source-id');
    assert.equal(await productInput.inputValue(), '');
    assert.equal(await skuInput.inputValue(), '');
    await productInput.fill(readyProduct);
    await skuInput.fill(readyProduct);
    const submit = page.getByRole('button', { name: '사전 검증 등록' });
    await submit.click();
    await page
      .getByRole('alert')
      .filter({ hasText: /달라|다른|서로/ })
      .waitFor();
    assert.equal(requests.length, 0);
    await skuInput.fill(readySku);
    await page.locator('#preflight-encoding').selectOption('MS949');
    await submit.click();
    await page.getByRole('link', { name: '작업 상세 보기' }).waitFor();
    assert.equal(requests.length, 1);
    assert.deepEqual(requests[0].body, {
      files: { productSourceId: readyProduct, skuSourceId: readySku },
      encoding: 'MS949',
    });
    assert.match(requests[0].key, /^[A-Za-z0-9][A-Za-z0-9_-]{15,79}$/);
    await page.getByRole('link', { name: '작업 상세 보기' }).click();
    await page.waitForURL(origin + '/jobs/' + newId);

    const reader = await signedPage(manager);
    await reader.goto(origin + '/jobs/' + managerId);
    await reader.getByRole('button', { name: '검증 결과 다운로드' }).waitFor({ state: 'visible' });
    assert.equal(await reader.getByRole('link', { name: /새 사전 검증/ }).count(), 0);
  },
);
