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
const correctedSku = '019abcde-0000-7000-8000-000000000003';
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
const correctedAttachment = {
  products: attachment.products,
  options: {
    inspectedSkuRows: 1,
    normalizedProducts: 1,
    normalizedSkus: 1,
    issueCounts: {},
    issues: [],
  },
};
const resultBytes = new Map([
  [oldId, Buffer.from(JSON.stringify(attachment))],
  [newId, Buffer.from(JSON.stringify(correctedAttachment))],
]);
const expirationNotice = '사전 검증 결과의 보관 기간이 지났습니다.';
const claimsToken = (sub, role) =>
  'e30.' + Buffer.from(JSON.stringify({ sub, role })).toString('base64url') + '.fixture';
const owner = claimsToken('501', 'OWNER');
const manager = claimsToken('502', 'MANAGER');
const completedOnboarding = {
  tours: ['console', 'jobs'].map((guideKey) => ({
    guideKey,
    guideVersion: 1,
    status: { code: 'COMPLETED', name: '완료' },
  })),
  tasks: [],
};

function reply(response, status, body, code = null) {
  response.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
  response.end(
    JSON.stringify({ dataHeader: { success: status < 400, resultCode: code }, dataBody: body }),
  );
}

function job(jobId) {
  return {
    jobId,
    type: 'CAFE24_PRODUCT_PREFLIGHT',
    typeName: '상품 CSV 사전 검증',
    status: { code: 'SUCCEEDED', name: '성공', description: '' },
    progressPercent: 100,
    progressMessage: null,
    notice: null,
    cancellable: false,
    requestedAt: '2026-01-13T00:00:00Z',
    finishedAt: '2026-01-13T00:01:00Z',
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

async function startBrowser(t, origin, gatewayOrigin) {
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server'],
  });
  t.after(() => browser.close());
  return async function signedPage(token) {
    const context = await browser.newContext({ acceptDownloads: true, serviceWorkers: 'block' });
    await context.route('**/*', (route) => {
      const url = new URL(route.request().url());
      const allowed =
        url.origin === origin ||
        (url.origin === gatewayOrigin && url.pathname === '/synthetic-result');
      return allowed ? route.continue() : route.abort();
    });
    // 합성 운영자는 콘솔과 작업 안내를 이미 마쳤다.
    await context.addInitScript(() =>
      localStorage.setItem('cf_admin_tour_seen', JSON.stringify(['console-v1', 'jobs-v1'])),
    );
    await context.addCookies([{ name: 'cf_admin_at', value: token, url: origin, httpOnly: true }]);
    const page = await context.newPage();
    page.setDefaultTimeout(12_000);
    return page;
  };
}

test(
  '카페24 SKU 원본을 교체하면 늦은 이전 상세·첨부와 보관 만료가 새 작업에 섞이지 않는다',
  { timeout: 100_000 },
  async (t) => {
    const requests = [];
    const resultCalls = [];
    const attachmentReads = [];
    const oldIssueStarted = Promise.withResolvers();
    const releaseOldIssue = Promise.withResolvers();
    const oldIssueSent = Promise.withResolvers();
    const oldDetailStarted = Promise.withResolvers();
    const releaseOldDetail = Promise.withResolvers();
    let holdOldDetail = false;
    let oldExpired = false;
    let gatewayOrigin;
    const gateway = createServer(async (req, res) => {
      const url = new URL(req.url, 'http://' + host);
      const path = url.pathname;
      const signedId = url.searchParams.get('fixture');
      const bytes = resultBytes.get(signedId);
      if (path === '/synthetic-result' && bytes && req.method === 'GET') {
        attachmentReads.push(signedId);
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
        return reply(res, 200, completedOnboarding);
      }
      if (bearer === 'Bearer ' + owner) {
        if (path === jobs + '/' + oldId && req.method === 'GET') {
          if (holdOldDetail) {
            holdOldDetail = false;
            oldDetailStarted.resolve();
            await releaseOldDetail.promise;
          }
          return reply(res, 200, job(oldId));
        }
        if (path === jobs + '/' + newId && req.method === 'GET') {
          return reply(res, 200, job(newId));
        }
        const resultId = [...resultBytes.keys()].find(
          (id) => path === jobs + '/' + id + '/result-download',
        );
        if (resultId && req.method === 'POST') {
          resultCalls.push(resultId);
          if (resultId === oldId && oldExpired) return reply(res, 410, null, 'JOB_023');
          const delayed = resultId === oldId && resultCalls.length === 2;
          if (delayed) {
            oldIssueStarted.resolve();
            await releaseOldIssue.promise;
          }
          reply(res, 200, {
            url: gatewayOrigin + '/synthetic-result?fixture=' + resultId,
            expiresAt: new Date(Date.now() + 60_000).toISOString(),
            fileName: resultName,
            contentType: 'application/json',
            sizeBytes: resultBytes.get(resultId).length,
          });
          if (delayed) oldIssueSent.resolve();
          return;
        }
        if (path === register && req.method === 'POST') {
          const chunks = [];
          for await (const chunk of req) chunks.push(chunk);
          const body = JSON.parse(Buffer.concat(chunks).toString());
          requests.push({ body, key: req.headers['idempotency-key'] });
          const jobId = body.files?.skuSourceId === correctedSku ? newId : oldId;
          res.setHeader('Location', jobs + '/' + jobId);
          return reply(res, 202, { jobId });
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
    t.after(() => {
      releaseOldIssue.resolve();
      releaseOldDetail.resolve();
      return new Promise((resolve) => gateway.close(resolve));
    });

    const origin = await startAdmin(t, gatewayOrigin);
    const signedPage = await startBrowser(t, origin, gatewayOrigin);

    const page = await signedPage(owner);
    const oldDetail = '/jobs/' + oldId;
    const newDetail = '/jobs/' + newId;
    const form = '/jobs/cafe24-preflight';
    const main = page.getByRole('main');
    const downloadButton = main.getByRole('button', { name: '검증 결과 다운로드' });
    const productInput = main.locator('#preflight-source-id');
    const skuInput = main.locator('#preflight-sku-source-id');
    const submit = main.getByRole('button', { name: '사전 검증 등록' });
    const openResult = main.getByRole('link', { name: '작업 상세 보기' });
    const downloads = [];
    page.on('download', (download) => downloads.push(download));
    const oldIssueAborted = Promise.withResolvers();
    page.on('requestfailed', (req) => {
      if (new URL(req.url()).pathname === jobs + '/' + oldId + '/result-download') {
        oldIssueAborted.resolve(req.failure()?.errorText);
      }
    });

    await page.goto(origin + form);
    const timeOrigin = await page.evaluate(() => performance.timeOrigin);
    await main.locator('#preflight-mode').selectOption('pair');
    await productInput.fill(readyProduct);
    await skuInput.fill(readyProduct);
    await submit.click();
    await main
      .getByRole('alert')
      .filter({ hasText: /서로 달라/ })
      .waitFor();
    assert.equal(requests.length, 0);
    await skuInput.fill(readySku);
    await main.locator('#preflight-encoding').selectOption('MS949');
    await openResultFor(oldDetail);

    await main.getByText(oldId, { exact: true }).waitFor();
    assert.deepEqual(resultCalls, []);
    assert.deepEqual(attachmentReads, []);
    assert.match(await main.innerText(), /OPTION_SKU_MISSING/);
    assert.match(await main.innerText(), /OPTION_PRODUCT_NOT_FOUND/);
    await downloadAndCheck(attachment);
    assert.deepEqual(resultCalls, [oldId]);
    assert.deepEqual(attachmentReads, [oldId]);

    // 이전 첨부 발급은 서버에 도착한 채로 두고 같은 탭에서 SKU 원본만 바꿔 등록한다.
    await downloadButton.click();
    await oldIssueStarted.promise;
    const start = main.getByRole('link', { name: /새 사전 검증/ });
    assert.equal(await start.getAttribute('href'), form);
    await start.click();
    await page.waitForURL(origin + form);
    await main.locator('#preflight-mode').selectOption('pair');
    assert.equal(await productInput.inputValue(), '');
    assert.equal(await skuInput.inputValue(), '');
    await productInput.fill(readyProduct);
    await skuInput.fill(correctedSku);
    await main.locator('#preflight-encoding').selectOption('MS949');
    await openResultFor(newDetail);
    await assertNewDetail();
    assert.deepEqual(
      requests.map(({ body }) => body),
      [readySku, correctedSku].map((skuSourceId) => ({
        files: { productSourceId: readyProduct, skuSourceId },
        encoding: 'MS949',
      })),
    );
    for (const { key } of requests) assert.match(key, /^[A-Za-z0-9][A-Za-z0-9_-]{15,79}$/);
    assert.notEqual(requests[0].key, requests[1].key);
    releaseOldIssue.resolve();
    await oldIssueSent.promise;
    assert.equal(await oldIssueAborted.promise, 'net::ERR_ABORTED');
    assert.deepEqual(attachmentReads, [oldId]);
    assert.equal(downloads.length, 1);

    // 이전 상세의 새 GET을 보류한 상태에서 앞으로 탐색해 새 작업의 화면을 다시 연다.
    await page.goBack();
    await page.waitForURL(origin + form);
    holdOldDetail = true;
    const [detailRequest] = await Promise.all([
      page.waitForRequest(
        (request) =>
          new URL(request.url()).pathname === jobs + '/' + oldId && request.method() === 'GET',
      ),
      page.goBack(),
    ]);
    await page.waitForURL(origin + oldDetail);
    await oldDetailStarted.promise;
    await main.getByText('불러오는 중…', { exact: true }).waitFor();
    await page.goForward();
    await page.waitForURL(origin + form);
    await page.goForward();
    await page.waitForURL(origin + newDetail);
    await assertNewDetail();
    releaseOldDetail.resolve();
    const response = await detailRequest.response();
    assert.ok(response);
    assert.equal(response.status(), 200);
    assert.equal((await response.json()).dataBody.jobId, oldId);
    await assertNewDetail();
    assert.equal(await page.evaluate(() => performance.timeOrigin), timeOrigin);

    assert.deepEqual(resultCalls, [oldId, oldId]);
    assert.deepEqual(attachmentReads, [oldId]);

    oldExpired = true;
    await page.goBack();
    await page.waitForURL(origin + form);
    await page.goBack();
    await page.waitForURL(origin + oldDetail);
    await main.getByText(oldId, { exact: true }).waitFor();
    const [expiryResponse] = await Promise.all([
      page.waitForResponse(
        (response) => new URL(response.url()).pathname === jobs + '/' + oldId + '/result-download',
      ),
      downloadButton.click(),
    ]);
    assert.equal(expiryResponse.status(), 410);
    assert.equal(expiryResponse.headers()['cache-control'], 'private, no-store');
    assert.equal((await expiryResponse.json()).dataHeader.resultCode, 'JOB_023');
    await main.getByRole('alert').filter({ hasText: expirationNotice }).waitFor();
    assert.equal(await downloadButton.isDisabled(), true);
    await downloadButton.press('Enter');
    assert.equal(await start.isVisible(), true);
    assert.equal(await start.getAttribute('href'), form);

    await page.goForward();
    await page.waitForURL(origin + form);
    await page.goForward();
    await page.waitForURL(origin + newDetail);
    await assertNewDetail();
    assert.equal(await main.getByText(expirationNotice, { exact: true }).count(), 0);
    assert.deepEqual(resultCalls, [oldId, oldId, oldId]);
    assert.deepEqual(attachmentReads, [oldId]);
    await downloadAndCheck(correctedAttachment);
    assert.deepEqual(resultCalls, [oldId, oldId, oldId, newId]);
    assert.deepEqual(attachmentReads, [oldId, newId]);
    assert.equal(downloads.length, 2);

    async function openResultFor(detail) {
      const [receipt] = await Promise.all([
        page.waitForResponse(
          (response) =>
            new URL(response.url()).pathname === register && response.request().method() === 'POST',
        ),
        submit.click(),
      ]);
      assert.equal(receipt.status(), 202);
      assert.equal(receipt.headers().location, '/api/v1/admin' + detail);
      assert.equal((await receipt.json()).dataBody.jobId, detail.split('/').at(-1));
      await openResult.waitFor();
      assert.equal(await openResult.getAttribute('href'), detail);
      await openResult.click();
      await page.waitForURL(origin + detail);
    }

    async function assertNewDetail() {
      await main.getByText(newId, { exact: true }).waitFor();
      assert.equal(await main.getByText(oldId, { exact: true }).count(), 0);
      assert.equal(await main.getByText('성공', { exact: true }).isVisible(), true);
      assert.equal(await downloadButton.isEnabled(), true);
    }

    async function downloadAndCheck(expected) {
      const [download] = await Promise.all([page.waitForEvent('download'), downloadButton.click()]);
      assert.equal(download.suggestedFilename(), resultName);
      assert.deepEqual(JSON.parse(await readFile(await download.path(), 'utf8')), expected);
      assert.ok(!(await main.innerText()).includes('fixture='));
    }

    const reader = await signedPage(manager);
    await reader.goto(origin + '/jobs/' + managerId);
    await reader.getByRole('button', { name: '검증 결과 다운로드' }).waitFor({ state: 'visible' });
    assert.equal(await reader.getByRole('link', { name: /새 사전 검증/ }).count(), 0);
  },
);

test(
  '조회 권한자는 작업 이력의 같은 결과를 발급 실패와 서명 만료 뒤 다시 다운로드할 수 있다',
  { timeout: 100_000 },
  async (t) => {
    const historyType = 'CAFE24_PRODUCT_PREFLIGHT';
    const otherManagerJobId = '48004';
    const detailPath = '/jobs/' + managerId;
    const resultPath = jobs + '/' + managerId + '/result-download';
    const bytes = Buffer.from(JSON.stringify(correctedAttachment));
    const issueErrors = [
      [503, 'JOB_501', '결과를 다운로드하지 못했습니다. 잠시 후 다시 시도해 주세요.'],
      [404, 'JOB_004', '다운로드할 사전 검증 결과를 찾을 수 없습니다.'],
      [200, null, '결과를 다운로드하지 못했습니다. 잠시 후 다시 시도해 주세요.'],
    ];
    const attachmentReads = [];
    const issuedFor = [];
    let gatewayOrigin;
    const gateway = createServer((req, res) => {
      const url = new URL(req.url, 'http://' + host);
      if (url.pathname === '/synthetic-result' && req.method === 'GET') {
        attachmentReads.push(req.url);
        res.writeHead(200, {
          'Content-Type': 'application/octet-stream',
          'Content-Disposition': 'attachment; filename="' + resultName + '"',
          'Cache-Control': 'private, no-store',
        });
        return res.end(bytes);
      }
      if (req.headers.authorization !== 'Bearer ' + manager) {
        return reply(res, 403, null, 'SECURITY_005');
      }
      if (url.pathname === '/api/v1/admin/onboarding/me') {
        return reply(res, 200, completedOnboarding);
      }
      if (req.method === 'GET' && url.pathname === jobs) {
        const type = url.searchParams.get('type');
        const contents =
          type === null || type === historyType ? [job(otherManagerJobId), job(managerId)] : [];
        return reply(res, 200, {
          contents,
          page: 0,
          size: 20,
          totalElements: contents.length,
          totalPages: contents.length ? 1 : 0,
        });
      }
      if (req.method === 'GET' && url.pathname === jobs + '/' + managerId) {
        return reply(res, 200, job(managerId));
      }
      if (req.method === 'POST' && url.pathname === resultPath) {
        const [status, code] = issueErrors[issuedFor.length] ?? [200, null];
        issuedFor.push(url.pathname);
        if (status !== 200) return reply(res, status, null, code);
        const expired = issuedFor.length === issueErrors.length;
        return reply(res, 200, {
          url: gatewayOrigin + '/synthetic-result?fixture=' + (expired ? 'expired' : 'fresh'),
          expiresAt: new Date(Date.now() + (expired ? -60_000 : 60_000)).toISOString(),
          fileName: resultName,
          contentType: 'application/json',
          sizeBytes: bytes.length,
        });
      }
      return reply(res, 404, null, 'JOB_001');
    });
    gatewayOrigin = 'http://' + host + ':' + (await listen(gateway));
    t.after(() => new Promise((resolve) => gateway.close(resolve)));

    const origin = await startAdmin(t, gatewayOrigin);
    const signedPage = await startBrowser(t, origin, gatewayOrigin);
    const page = await signedPage(manager);
    const main = page.getByRole('main');
    const button = main.getByRole('button', { name: '검증 결과 다운로드' });
    const alert = main.getByRole('alert');
    const posts = [];
    const downloads = [];
    page.on('request', (request) => {
      const url = new URL(request.url());
      if (url.origin === origin && url.pathname.startsWith(jobs) && request.method() === 'POST') {
        posts.push(url.pathname);
      }
    });
    page.on('download', (download) => downloads.push(download));

    await page.goto(origin + '/jobs');
    const [historyResponse] = await Promise.all([
      page.waitForResponse((response) => {
        const url = new URL(response.url());
        return url.pathname === jobs && url.searchParams.get('type') === historyType;
      }),
      main.getByRole('link', { name: '내 사전 검증 작업' }).click(),
    ]);
    assert.equal(historyResponse.status(), 200);
    await page.waitForURL(origin + '/jobs?type=' + historyType);
    assert.equal(await main.getByRole('link', { name: '상품 CSV 사전 검증 등록' }).count(), 0);
    const row = main
      .getByRole('row')
      .filter({ has: page.getByRole('cell', { name: managerId, exact: true }) });
    await row.getByRole('link', { name: '상품 CSV 사전 검증' }).click();
    await page.waitForURL(origin + detailPath);
    await main.getByText(managerId, { exact: true }).waitFor();
    await main.getByText('성공', { exact: true }).waitFor();
    await button.waitFor();
    assert.equal(await main.getByRole('link', { name: /새 사전 검증/ }).count(), 0);
    assert.deepEqual(posts, []);
    assert.deepEqual(issuedFor, []);
    assert.deepEqual(attachmentReads, []);

    for (const [index, [status, code, message]] of issueErrors.entries()) {
      const response = await issueDownload();
      assert.equal(response.status(), status);
      const payload = await response.json();
      assert.equal(payload.dataHeader.resultCode, code);
      if (status === 200) {
        assert.match(payload.dataBody.url, /fixture=expired$/);
        assert.ok(Date.parse(payload.dataBody.expiresAt) <= Date.now());
      }
      await alert.filter({ hasText: message }).waitFor();
      assert.equal(await button.isEnabled(), true);
      assert.equal(page.url(), origin + detailPath);
      assert.deepEqual(posts, Array(index + 1).fill(resultPath));
      assert.deepEqual(issuedFor, posts);
      assert.deepEqual(attachmentReads, []);
      assert.equal(downloads.length, 0);
    }

    const [download, response] = await Promise.all([
      page.waitForEvent('download'),
      issueDownload(),
    ]);
    assert.equal(response.status(), 200);
    assert.equal(download.suggestedFilename(), resultName);
    assert.deepEqual(
      JSON.parse(await readFile(await download.path(), 'utf8')),
      correctedAttachment,
    );
    assert.deepEqual(posts, Array(issueErrors.length + 1).fill(resultPath));
    assert.deepEqual(issuedFor, posts);
    assert.deepEqual(attachmentReads, ['/synthetic-result?fixture=fresh']);
    assert.equal(downloads.length, 1);
    assert.equal(page.url(), origin + detailPath);
    await alert.waitFor({ state: 'hidden' });

    async function issueDownload() {
      const [response] = await Promise.all([
        page.waitForResponse(
          (response) =>
            response.url() === origin + resultPath && response.request().method() === 'POST',
        ),
        button.click(),
      ]);
      assert.equal(response.headers()['cache-control'], 'private, no-store');
      return response;
    }
  },
);
