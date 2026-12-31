// Build the admin app from frontend/ before running this synthetic browser test.
// NODE_PATH=<playwright-core node_modules> CHROMIUM_PATH=/usr/bin/chromium node --test browser-tests/cafe24-detail-image-review.test.mjs
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const host = '127.0.0.1';
// 쿠키는 포트를 가리지 않는다. 실제처럼 저장소의 호스트 이름을 어드민과 다르게 둔다.
const storageHost = 'localhost';
const jobs = '/api/v1/admin/jobs';
const transfers = jobs + '/cafe24-detail-image-transfers';
const applications = jobs + '/cafe24-detail-image-applications';
const transferId = '4611686018427387905';
const applyId = '4611686018427387906';
const transferDetail = transfers + '/' + transferId;
const applyDetail = applications + '/' + applyId;
const views = transferDetail + '/image-views';
const operatorHeader = 'x-cf-cafe24-detail-image-operator';
const unresolvedKey = 'cf.admin.cafe24-detail-image-apply.unresolved.501.' + transferId;
const secret = 'synthetic-signature';
const sha = (image) => image.padStart(64, '0');
const png = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==',
  'base64',
);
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
  const transfer = jobId === transferId;
  return {
    jobId,
    type: transfer ? 'CAFE24_DETAIL_IMAGE_TRANSFER' : 'CAFE24_DETAIL_IMAGE_APPLY',
    typeName: transfer ? '카페24 상세 이미지 가져오기' : '카페24 상세 이미지 반영',
    status: { code: 'SUCCEEDED', name: '성공', description: '' },
    progressPercent: 100,
    progressMessage: null,
    notice: null,
    cancellable: false,
    requestedAt: '2026-12-03T00:00:00Z',
    finishedAt: '2026-12-03T00:01:00Z',
  };
}

async function listen(server, address = host) {
  server.listen(0, address);
  await once(server, 'listening');
  return server.address().port;
}

async function startAdmin(t, gatewayOrigin) {
  const runtime = await mkdtemp(join(tmpdir(), 'cf-cafe24-detail-image-'));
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
  return { origin: 'http://' + host + ':' + port, logs: () => logs };
}

/** 서명 주소의 만료를 응답하기 직전에 확인하는 합성 저장소. CORS 헤더를 주지 않는다 */
async function startStorage(t) {
  const reads = [];
  const held = new Map();
  const server = createServer(async (req, res) => {
    const url = new URL(req.url, 'http://' + storageHost);
    const image = url.pathname.slice(1);
    const issue = url.searchParams.get('issue');
    reads.push({ image, issue, method: req.method, headers: req.headers });
    await held.get(image + ':' + issue)?.promise;
    if (Date.now() > Number(url.searchParams.get('expires'))) return res.writeHead(403).end();
    res.writeHead(200, {
      'Content-Type': 'image/png',
      'Content-Disposition': 'attachment',
      'Cache-Control': 'private, no-store',
    });
    res.end(png);
  });
  const port = await listen(server, storageHost);
  t.after(() => {
    for (const { resolve } of held.values()) resolve();
    server.closeAllConnections();
    return new Promise((resolve) => server.close(resolve));
  });
  return {
    origin: 'http://' + storageHost + ':' + port,
    reads,
    /** 이 이미지의 응답을 붙잡아 두고, 놓아 주는 함수를 돌려준다 */
    hold(image, issue) {
      const gate = Promise.withResolvers();
      held.set(image + ':' + issue, gate);
      return gate.resolve;
    },
  };
}

/**
 * @param options.ttls 발급 회차별 주소 수명(ms). 없으면 60초. `onApply` 는 반영 등록에 답한다.
 *   `outdated` 면 이미지 선택을 모르는 이전 서버처럼 취득 · 반영 작업 조회가 없다
 */
async function startGateway(t, storage, { ttls = [], onApply, outdated = false } = {}) {
  const posts = [];
  const gets = [];
  const server = createServer(async (req, res) => {
    const path = new URL(req.url, 'http://' + host).pathname;
    const token = req.headers.authorization?.replace('Bearer ', '');
    if (token !== owner && token !== manager) return reply(res, 403, null, 'SECURITY_005');
    if (path === '/api/v1/admin/onboarding/me') return reply(res, 200, completedOnboarding);
    if (req.method === 'GET') {
      gets.push(path);
      if (!outdated && path === transferDetail)
        return reply(res, 200, { jobId: transferId, productId: '7301' });
      if (!outdated && path === applyDetail)
        return reply(res, 200, {
          jobId: applyId,
          productId: '7301',
          transferJobId: transferId,
          approvedImages: 2,
          outcome: {
            code: 'NO_NEW_REPLACEMENT',
            name: '새로 바뀐 이미지 없음',
            description: '합성 안내: 상품 본문을 확인해 주세요.',
          },
          replacedImages: 0,
        });
      if (path === jobs) {
        const contents = [job(applyId)];
        return reply(res, 200, { contents, page: 0, size: 20, totalElements: 1, totalPages: 1 });
      }
      const id = [transferId, applyId].find((each) => path === jobs + '/' + each);
      return id ? reply(res, 200, job(id)) : reply(res, 404, null, 'JOB_001');
    }
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const text = Buffer.concat(chunks).toString();
    posts.push({
      path,
      body: text && JSON.parse(text),
      key: req.headers['idempotency-key'],
      operator: req.headers[operatorHeader],
    });
    if (path === transfers) return reply(res, 202, { jobId: transferId });
    if (path === applications)
      return onApply ? onApply(req, res) : reply(res, 202, { jobId: applyId });
    if (path === views) {
      const issue = posts.filter((post) => post.path === views).length;
      const expires = Date.now() + (ttls[issue - 1] ?? 60_000);
      return reply(res, 200, {
        transferJobId: transferId,
        expiresAt: new Date(expires).toISOString(),
        images: ['1', '2', '3'].map((image) => ({
          sourceSha256: sha(image),
          contentType: 'image/png',
          url: `${storage.origin}/${image}?issue=${issue}&expires=${expires}&signature=${secret}`,
        })),
      });
    }
    return reply(res, 404, null, 'JOB_001');
  });
  const origin = 'http://' + host + ':' + (await listen(server));
  t.after(() => new Promise((resolve) => server.close(resolve)));
  return {
    origin,
    postsTo: (path) => posts.filter((post) => post.path === path),
    getsTo: (path) => gets.filter((each) => each === path),
  };
}

async function startReview(t, options) {
  const storage = await startStorage(t);
  const gateway = await startGateway(t, storage, options);
  const admin = await startAdmin(t, gateway.origin);
  const { origin } = admin;
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server'],
  });
  t.after(() => browser.close());

  async function signedPage(token) {
    const context = await browser.newContext({ serviceWorkers: 'block' });
    await context.route('**/*', (route) => {
      const target = new URL(route.request().url()).origin;
      return target === origin || target === storage.origin ? route.continue() : route.abort();
    });
    // 합성 운영자는 콘솔과 작업 안내를 이미 마쳤다.
    await context.addInitScript(() =>
      localStorage.setItem('cf_admin_tour_seen', JSON.stringify(['console-v1', 'jobs-v1'])),
    );
    await context.addCookies([{ name: 'cf_admin_at', value: token, url: origin, httpOnly: true }]);
    const page = await context.newPage();
    page.setDefaultTimeout(12_000);
    const seen = { console: [], urls: [] };
    page.on('console', (message) => seen.console.push(message.text() + message.location().url));
    page.on('request', (request) => seen.urls.push(request.url()));
    return { page, main: page.getByRole('main'), seen };
  }
  return { storage, gateway, admin, origin, signedPage };
}

const shownImages = (main) =>
  main
    .getByRole('img', { name: /^가져온 이미지/ })
    .evaluateAll((images) => images.filter((img) => img.complete && img.naturalWidth > 0).length);

async function waitForImages(main, count) {
  for (let tries = 0; tries < 100; tries += 1) {
    if ((await shownImages(main)) === count) return;
    await delay(50);
  }
  assert.fail('images shown: ' + (await shownImages(main)) + ', expected ' + count);
}

const hasFocus = (locator) => locator.evaluate((element) => element === document.activeElement);
const readsOf = (storage) => storage.reads.map(({ image, issue }) => image + ':' + issue).sort();

test(
  '취득을 요청하고 비공개 이미지에서 고른 것만 반영을 요청한다',
  { timeout: 100_000 },
  async (t) => {
    const { storage, gateway, admin, origin, signedPage } = await startReview(t);
    const { page, main, seen } = await signedPage(owner);

    await page.goto(origin + '/jobs');
    await main.getByRole('link', { name: '카페24 상세 이미지 가져오기' }).click();
    await page.waitForURL(origin + '/jobs/cafe24-detail-images');
    await main.getByLabel('상품 아이디').fill('7301');
    await main.getByRole('button', { name: '이미지 가져오기' }).click();
    await main.getByRole('link', { name: '작업 상세 보기' }).click();
    await page.waitForURL(origin + '/jobs/' + transferId);
    assert.deepEqual(gateway.postsTo(transfers)[0].body, { productId: '7301' });

    const open = main.getByRole('button', { name: '저장된 이미지 보기' });
    await open.waitFor();
    assert.equal(gateway.postsTo(views).length, 0);
    const [issued] = await Promise.all([
      page.waitForResponse((response) => new URL(response.url()).pathname === views),
      open.click(),
    ]);
    assert.equal(issued.headers()['cache-control'], 'private, no-store');
    await waitForImages(main, 3);

    // 브라우저가 저장소에서 한 장씩 바로 읽고, 어드민 주소와 쿠키를 알려 주지 않는다.
    assert.deepEqual(readsOf(storage), ['1:1', '2:1', '3:1']);
    for (const { method, headers } of storage.reads) {
      assert.equal(method, 'GET');
      assert.equal(headers.referer, undefined);
      assert.equal(headers.cookie, undefined);
      assert.equal(headers.origin, undefined);
    }

    const apply = main.getByRole('button', { name: '반영 요청' });
    const boxes = main.getByRole('checkbox');
    assert.equal(await boxes.count(), 3);
    assert.equal(await apply.isDisabled(), true);
    await boxes.nth(2).check();
    await boxes.nth(0).check();
    await main.getByText('고른 이미지 2장 / 전체 3장').waitFor();
    await apply.click();
    const question = main.getByText(/상품 7301 본문에 고른 이미지 2장\(전체 3장\)을 공개/);
    await question.waitFor();
    assert.equal(await hasFocus(question), true);
    await main.getByRole('button', { name: '그만두기' }).click();
    assert.equal(await hasFocus(apply), true);
    await apply.click();
    await question.waitFor();
    assert.equal(gateway.postsTo(applications).length, 0);

    // 서명 값은 img 의 src 와 저장소로 간 요청에만 있다.
    const leaks = await page.evaluate((value) => {
      const attributes = [...document.querySelectorAll('*')].flatMap((element) =>
        [...element.attributes]
          .filter((attribute) => attribute.value.includes(value))
          .map((attribute) => element.tagName + '.' + attribute.name),
      );
      return {
        attributes: [...new Set(attributes)],
        text: document.body.innerText.includes(value),
        stored: JSON.stringify([{ ...sessionStorage }, { ...localStorage }]).includes(value),
        url: location.href.includes(value) || JSON.stringify(history.state).includes(value),
      };
    }, secret);
    assert.deepEqual(leaks, { attributes: ['IMG.src'], text: false, stored: false, url: false });
    assert.equal((await page.content()).includes(sha('1')), false);
    assert.equal(seen.console.join('\n').includes(secret), false);
    assert.equal(admin.logs().includes(secret), false);
    for (const url of seen.urls.filter((each) => each.includes(secret))) {
      assert.equal(new URL(url).origin, storage.origin);
    }

    const [receipt] = await Promise.all([
      page.waitForResponse((response) => new URL(response.url()).pathname === applications),
      main.getByRole('button', { name: '반영하기' }).click(),
    ]);
    assert.equal(receipt.status(), 202);
    // 물을 때마다 한 번, 보내기 직전에 한 번 읽는다.
    assert.equal(gateway.getsTo(transferDetail).length, 3);
    const [sent, ...rest] = gateway.postsTo(applications);
    assert.equal(rest.length, 0);
    assert.deepEqual(sent.body, {
      transferJobId: transferId,
      sourceSha256s: [sha('1'), sha('3')],
      privacyReviewed: true,
    });
    assert.match(sent.key, /^[A-Za-z0-9][A-Za-z0-9_-]{15,79}$/);
    assert.equal(sent.operator, undefined);
    const received = main.getByRole('link', { name: '작업 상세 보기' });
    await received.waitFor();
    assert.equal(await hasFocus(main.getByText('상품 본문 반영을 요청했습니다.')), true);
    await received.click();
    await page.waitForURL(origin + '/jobs/' + applyId);
    const result = main.getByRole('region', { name: '반영 결과' });
    await result.getByText('새로 바뀐 이미지 없음').waitFor();
    await result.getByText('합성 안내: 상품 본문을 확인해 주세요.').waitFor();
    assert.deepEqual(await result.getByRole('definition').allTextContents(), [
      '7301',
      transferId,
      '2장',
      '0장',
    ]);
    await result.getByRole('link', { name: transferId }).waitFor();
    assert.equal(gateway.getsTo(applyDetail).length, 1);
    assert.equal(await main.getByRole('img', { name: /^가져온 이미지/ }).count(), 0);

    // 매니저는 이미지를 보기만 하고 가져오기를 요청할 수 없다.
    const reader = await signedPage(manager);
    await reader.page.goto(origin + '/jobs/' + transferId);
    await reader.main.getByRole('button', { name: '저장된 이미지 보기' }).click();
    await waitForImages(reader.main, 3);
    assert.equal(await reader.main.getByRole('checkbox').count(), 0);
    assert.equal(await reader.main.getByRole('button', { name: /반영/ }).count(), 0);
    await reader.page.goto(origin + '/jobs/cafe24-detail-images');
    await reader.main.getByText('이 기능을 사용할 권한이 없습니다.').waitFor();
    assert.equal(await reader.main.getByRole('textbox').count(), 0);
  },
);

test(
  '주소가 만료되면 못 불러온 이미지만 다시 발급받고 불러온 이미지는 다시 읽지 않는다',
  { timeout: 100_000 },
  async (t) => {
    const { storage, gateway, origin, signedPage } = await startReview(t, { ttls: [2_000] });
    const release = storage.hold('2', '1');
    const { page, main } = await signedPage(owner);
    await page.goto(origin + '/jobs/' + transferId);
    await main.getByRole('button', { name: '저장된 이미지 보기' }).click();
    await waitForImages(main, 2);
    const boxes = main.getByRole('checkbox');
    await boxes.nth(0).check();
    await boxes.nth(2).check();
    assert.equal(await boxes.nth(1).isDisabled(), true);
    const failure = main.getByText(/이유는 화면에서 알 수 없습니다/);
    const reissue = main.getByRole('button', { name: '못 불러온 이미지 1장 다시 발급' });
    assert.equal(await reissue.count(), 0);

    // 2초 뒤에도 불러온 두 장은 남고, 늦는 한 장만 다시 발급할 수 있다.
    await reissue.waitFor();
    assert.equal(await failure.count(), 0);
    assert.equal(await shownImages(main), 2);
    release();
    await failure.waitFor();
    assert.equal(await shownImages(main), 2);
    assert.equal(gateway.postsTo(views).length, 1);

    await reissue.click();
    await waitForImages(main, 3);
    assert.equal(gateway.postsTo(views).length, 2);
    assert.deepEqual(readsOf(storage), ['1:1', '2:1', '2:2', '3:1']);
    assert.equal(await failure.count(), 0);
    assert.equal(await reissue.count(), 0);
    assert.deepEqual(
      await boxes.evaluateAll((all) => all.map((box) => [box.checked, box.disabled])),
      [
        [true, false],
        [false, false],
        [true, false],
      ],
    );
  },
);

test(
  '반영 요청의 연결이 끊기면 다시 보내지 않고, 새로 고친 뒤에도 접수 여부를 확인하게 한다',
  { timeout: 100_000 },
  async (t) => {
    const { gateway, origin, signedPage } = await startReview(t, {
      onApply: (req) => req.socket.destroy(),
    });
    const { page, main, seen } = await signedPage(owner);
    await page.goto(origin + '/jobs/' + transferId);
    await main.getByRole('button', { name: '저장된 이미지 보기' }).click();
    await waitForImages(main, 3);
    for (const box of await main.getByRole('checkbox').all()) await box.check();
    await main.getByRole('button', { name: '반영 요청' }).click();
    await main.getByRole('button', { name: '반영하기' }).dblclick();

    const unknown = main.getByText(/접수 여부를 확인할 수 없습니다/);
    const resend = main.getByRole('button', { name: '목록에 없습니다 · 같은 요청 다시 보내기' });
    await unknown.waitFor();
    assert.equal(await hasFocus(unknown), true);
    assert.equal(await resend.isDisabled(), true);
    await delay(2_000);
    assert.equal(gateway.postsTo(applications).length, 1);

    await page.reload();
    await unknown.waitFor();
    assert.equal(await hasFocus(unknown), false);
    assert.equal(await resend.count(), 0);
    assert.equal(
      await page.evaluate(() => JSON.stringify({ ...sessionStorage })),
      JSON.stringify({ [unresolvedKey]: '1' }),
    );
    const confirm = main.getByRole('button', { name: '목록을 확인했습니다 · 안내 닫기' });
    assert.equal(await confirm.isDisabled(), true);
    const [list] = await Promise.all([
      page.waitForEvent('popup'),
      main.getByRole('link', { name: '상세 이미지 반영 작업 확인 (새 탭)' }).click(),
    ]);
    await list.waitForURL(origin + '/jobs?type=CAFE24_DETAIL_IMAGE_APPLY');
    await list.close();
    await confirm.click();
    await unknown.waitFor({ state: 'detached' });
    assert.equal(await main.getByRole('img', { name: /^가져온 이미지/ }).count(), 0);
    assert.equal(gateway.postsTo(applications).length, 1);
    assert.equal(seen.urls.filter((url) => new URL(url).pathname === applications).length, 1);
  },
);

test(
  '이미지 선택을 모르는 이전 서버에는 반영 요청을 보내지 않는다',
  { timeout: 100_000 },
  async (t) => {
    const { gateway, origin, signedPage } = await startReview(t, { outdated: true });
    const { page, main } = await signedPage(owner);
    await page.goto(origin + '/jobs/' + transferId);
    await main.getByRole('button', { name: '저장된 이미지 보기' }).click();
    await waitForImages(main, 3);
    await main.getByRole('checkbox').first().check();
    const apply = main.getByRole('button', { name: '반영 요청' });
    const refused = main.getByText(/상품을 확인하지 못해 반영 요청을 보내지 않았습니다/);
    for (const reads of [1, 2]) {
      await apply.click();
      await main.getByRole('button', { name: '상품 확인 중…' }).waitFor({ state: 'detached' });
      await refused.waitFor();
      assert.equal(await hasFocus(refused), true);
      assert.equal(gateway.getsTo(transferDetail).length, reads);
    }
    assert.equal(await main.getByRole('button', { name: '반영하기' }).count(), 0);
    assert.equal(gateway.postsTo(applications).length, 0);
    assert.equal(await page.evaluate(() => sessionStorage.length), 0);
  },
);
