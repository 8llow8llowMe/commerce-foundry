// frontend/에서 GATEWAY_URL=http://127.0.0.1:1 pnpm --filter @cf/admin build 후 실행한다.
// Node 24와 NODE_PATH로 제공하는 playwright-core, 로컬 Chromium이 필요하다.
// CHROMIUM_PATH=/usr/bin/chromium node --test browser-tests/admin-member-withdrawn-status-contract.test.mjs
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { createServer as createPortProbe } from 'node:net';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const host = '127.0.0.1';
const membersPath = '/api/v1/admin/members';
const createdAt = '2026-11-01T03:00:00Z';
const withdrawnAt = '2026-12-01T04:00:00Z';
const maskedEmail = 'sy***@e***.invalid';
const maskedPhone = '010-****-0000';

const customers = Array.from({ length: 21 }, (_, index) => ({
  memberId: String(521 - index),
  name: '고*객',
  email: maskedEmail,
  phone: null,
  role: 'CUSTOMER',
  createdAt,
  withdrawnAt: null,
}));
customers[0] = { ...customers[0], name: '탈*원', phone: maskedPhone, withdrawnAt };
customers[1] = { ...customers[1], name: '일*원' };
customers[2].name = '이*원';
delete customers[2].withdrawnAt;
customers[20] = { ...customers[20], name: '다*원', withdrawnAt };

const operator = {
  memberId: '522',
  name: '운*자',
  email: maskedEmail,
  phone: null,
  role: 'ADMIN',
  createdAt,
  withdrawnAt: null,
};
const token = (role) =>
  'e30.' + Buffer.from(JSON.stringify({ sub: '700', role })).toString('base64url') + '.synthetic';

function send(response, status, dataBody) {
  response.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  response.end(
    JSON.stringify({
      dataHeader: {
        success: status === 200,
        resultCode: status === 403 ? 'SECURITY_005' : null,
        resultMessage: status === 403 ? '합성 조회는 허용되지 않습니다.' : null,
        fieldErrors: null,
      },
      dataBody,
    }),
  );
}

async function startGateway(t) {
  const unexpected = [];
  const server = createServer((request, response) => {
    const url = new URL(request.url, 'http://' + host);
    const path = url.pathname;
    const role = ['STAFF', 'ADMIN'].find(
      (role) => request.headers.authorization === 'Bearer ' + token(role),
    );
    if (request.method === 'GET' && role && !request.headers.cookie) {
      if (path === membersPath) {
        const selected = url.searchParams.get('role');
        const page = Number(url.searchParams.get('page'));
        const size = Number(url.searchParams.get('size'));
        const keys = [...url.searchParams.keys()].sort().join(',');
        if (
          (keys === 'page,size' || keys === 'page,role,size') &&
          [null, 'ADMIN', 'CUSTOMER'].includes(selected) &&
          size === 20 &&
          [0, 1].includes(page)
        ) {
          const visible = role === 'ADMIN' ? [operator, ...customers] : customers;
          const rows = visible.filter((member) => selected === null || member.role === selected);
          return send(response, 200, {
            contents: rows.slice(page * size, (page + 1) * size),
            page,
            size,
            totalElements: rows.length,
            totalPages: Math.ceil(rows.length / size),
          });
        }
      }
      if (path === '/api/v1/admin/onboarding/me')
        return send(response, 200, { tours: [], tasks: [] });
      if (path === '/api/v1/admin/notifications/unread-count')
        return send(response, 200, { count: 0 });
      if (path === '/api/v1/admin/notifications' && url.search === '?page=0&size=20') {
        return send(response, 200, {
          contents: [],
          page: 0,
          size: 20,
          totalElements: 0,
          totalPages: 0,
        });
      }
      if (path === '/api/v1/admin/notifications/stream') {
        response.writeHead(200, { 'content-type': 'text/event-stream' });
        return response.write(': synthetic\n\n');
      }
    }
    unexpected.push(request.method + ' ' + url.pathname + url.search);
    return send(response, 403, null);
  });
  server.listen(0, host);
  await once(server, 'listening');
  t.after(async () => {
    const closed = once(server, 'close');
    server.close();
    server.closeAllConnections();
    await closed;
  });
  return { origin: 'http://' + host + ':' + server.address().port, unexpected };
}

async function startAdmin(t, gatewayOrigin) {
  const runtime = await mkdtemp(join(tmpdir(), 'cf-members-withdrawn-'));
  let child;
  let closed;
  t.after(async () => {
    try {
      if (child?.exitCode === null && child.signalCode === null) child.kill('SIGTERM');
      await Promise.race([closed, delay(5000, null, { ref: false })]);
      if (child?.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
      await closed;
    } finally {
      await rm(runtime, { recursive: true, force: true, maxRetries: 3 });
    }
  });
  const next = join(import.meta.dirname, '../apps/admin/.next');
  const cwd = join(runtime, 'apps/admin');
  await cp(join(next, 'standalone'), runtime, {
    recursive: true,
    verbatimSymlinks: true,
    filter: (source) => !/^\.env(?:\.|$)/.test(basename(source)),
  });
  await cp(join(next, 'static'), join(cwd, '.next/static'), { recursive: true });

  // Standalone은 PORT=0을 기본 포트로 처리한다.
  const probe = createPortProbe();
  probe.listen(0, host);
  await once(probe, 'listening');
  const { port } = probe.address();
  await new Promise((done) => probe.close(done));

  const ready = Promise.withResolvers();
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
  let logs = '';
  closed = new Promise((done) => {
    child.once('close', (code, signal) => {
      ready.reject(new Error('Next closed (' + (code ?? signal) + ')\n' + logs));
      done();
    });
  });
  child.once('error', ready.reject);
  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', (chunk) => {
      logs = (logs + chunk).slice(-8000);
      if (logs.includes('Ready in')) ready.resolve();
    });
  }
  await Promise.race([
    ready.promise,
    delay(30_000, null, { ref: false }).then(() => assert.fail(logs)),
  ]);
  return 'http://' + host + ':' + port;
}

function memberRead(page, origin, params) {
  const expected = new URLSearchParams(params);
  expected.sort();
  return page.waitForResponse((response) => {
    const url = new URL(response.url());
    url.searchParams.sort();
    return (
      url.origin === origin &&
      url.pathname === membersPath &&
      url.searchParams.toString() === expected.toString() &&
      response.request().method() === 'GET'
    );
  });
}

test('회원 조회에서 역할·페이지와 탈퇴 표시를 구분한다', { timeout: 120_000 }, async (t) => {
  const gateway = await startGateway(t);
  const origin = await startAdmin(t, gateway.origin);
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
  });
  t.after(() => browser.close());

  async function withMemberList(role, run) {
    const context = await browser.newContext({ serviceWorkers: 'block' });
    try {
      await context.route('**/*', (route) =>
        new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
      );
      await context.addCookies([
        { name: 'cf_admin_at', value: token(role), url: origin, httpOnly: true },
      ]);
      await context.addInitScript(() =>
        localStorage.setItem('cf_admin_tour_seen', '["console-v1"]'),
      );
      const page = await context.newPage();
      page.setDefaultTimeout(20_000);
      await run(page);
    } finally {
      await context.close();
    }
  }

  await t.test('역할을 바꾸면 첫 페이지로 가고 다음 페이지에도 고객 역할이 유지된다', () =>
    withMemberList('STAFF', async (page) => {
      await page.goto(origin + '/members?page=1');
      const table = page.getByRole('table', { name: '회원 목록' });
      const filters = page.getByRole('navigation', { name: '역할' });
      const customer = filters.getByRole('link', { name: '고객', exact: true });
      await table.getByRole('rowheader', { name: '다*원 탈퇴', exact: true }).waitFor();

      const [first] = await Promise.all([
        memberRead(page, origin, { role: 'CUSTOMER', page: '0', size: '20' }),
        customer.click(),
      ]);
      assert.equal(first.status(), 200);
      await page.waitForURL(origin + '/members?role=CUSTOMER');
      assert.equal(await customer.getAttribute('aria-current'), 'true');

      const withdrawn = table.getByRole('row').filter({
        has: page.getByRole('rowheader', { name: '탈*원 탈퇴', exact: true }),
      });
      await withdrawn.getByRole('cell', { name: maskedPhone, exact: true }).waitFor();
      await withdrawn.getByRole('cell', { name: maskedEmail, exact: true }).waitFor();
      await withdrawn.getByRole('cell', { name: '고객', exact: true }).waitFor();
      assert.equal(await withdrawn.getByRole('link').count(), 0);
      await table.getByRole('rowheader', { name: '일*원', exact: true }).waitFor();
      await table.getByRole('rowheader', { name: '이*원', exact: true }).waitFor();
      assert.deepEqual(await table.getByText('탈퇴', { exact: true }).allTextContents(), ['탈퇴']);
      assert.equal(await table.getByText('활성', { exact: true }).count(), 0);

      await page.getByText('화면 도움말', { exact: true }).click();
      await page.getByText('역할로 회원 찾기', { exact: true }).waitFor();
      await page.getByText(/탈퇴한 고객 이름 옆에는 탈퇴가 표시됩니다/).waitFor();

      const [next] = await Promise.all([
        memberRead(page, origin, { role: 'CUSTOMER', page: '1', size: '20' }),
        page
          .getByRole('navigation', { name: '페이지' })
          .getByRole('link', { name: '다음' })
          .click(),
      ]);
      assert.equal(next.status(), 200);
      await page.waitForURL(origin + '/members?role=CUSTOMER&page=1');
      await table.getByRole('rowheader', { name: '다*원 탈퇴', exact: true }).waitFor();

      const [restricted] = await Promise.all([
        memberRead(page, origin, { role: 'ADMIN', page: '0', size: '20' }),
        filters.getByRole('link', { name: '관리자', exact: true }).click(),
      ]);
      assert.equal(restricted.status(), 200);
      await page.getByText('이 역할의 회원이 없습니다.', { exact: true }).waitFor();
      assert.equal(await table.count(), 0);
    }),
  );

  await t.test('관리자 행은 탈퇴 표식이 없고 탈퇴 고객의 상세 경로는 404다', () =>
    withMemberList('ADMIN', async (page) => {
      await page.goto(origin + '/members?role=ADMIN');
      const table = page.getByRole('table', { name: '회원 목록' });
      await table.getByRole('rowheader', { name: '운*자', exact: true }).waitFor();
      await table.getByRole('cell', { name: '관리자', exact: true }).waitFor();
      assert.equal(await table.getByText('탈퇴', { exact: true }).count(), 0);
      assert.equal(await table.getByRole('link').count(), 0);

      const detail = await page.goto(origin + '/members/' + customers[0].memberId);
      assert.equal(detail.status(), 404);
      assert.equal(await table.count(), 0);
    }),
  );

  assert.deepEqual(gateway.unexpected, [], '예상 밖 게이트웨이 요청');
});
