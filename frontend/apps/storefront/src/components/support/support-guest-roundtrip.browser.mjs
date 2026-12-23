// frontend/ 에서 pnpm build 뒤 실행한다. 포트 3425를 이미 사용 중이면 CF_SUPPORT_GUEST_BROWSER_PORT 로 다른 로컬 포트를 지정한다.
// tools_dir=$(mktemp -d)
// npm install --prefix "$tools_dir" --no-save playwright-core@1.65.2
// NODE_PATH="$tools_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium node --test apps/storefront/src/components/support/support-guest-roundtrip.browser.mjs
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { cp } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { resolve } from 'node:path';
import { createInterface } from 'node:readline';
import { after, before, test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const loopback = '127.0.0.1';
const port = Number(process.env.CF_SUPPORT_GUEST_BROWSER_PORT ?? 3425);
assert.ok(
  Number.isInteger(port) && port > 0 && port <= 65535,
  'CF_SUPPORT_GUEST_BROWSER_PORT 는 1–65535 사이의 정수여야 합니다.',
);
const origin = 'http://localhost:' + port;
const guestSessions = '/api/v1/support/guest-sessions';
const conversations = '/api/v1/support/conversations';
const member = {
  email: 'member@example.test',
  password: 'fixture-only-password',
  tokens: { accessToken: 'synthetic-access', refreshToken: 'synthetic-refresh' },
  reply: 'Synthetic member history.',
};
const cases = {
  ko: {
    path: '/customer-care',
    login: '/login?next=%2Fcustomer-care',
    entry: '상담으로 문의하기',
    dialog: '고객 상담',
    close: '닫기',
    input: '메시지',
    send: '보내기',
    message: '합성 비회원 문의입니다.',
    receipt: '메시지가 접수되었습니다.',
    history: '상담 대화',
    signIn: '로그인',
    privacy: '주문번호나 연락처 같은 개인정보는 적지 말아 주세요.',
    hidden: ['상담원 연결 요청', '배송', '주문'],
    clear: '이 기기에서 대화 지우기',
    clearConfirm: '지우기',
    email: '이메일',
    password: '비밀번호',
    openMenu: '전체 메뉴 열기',
    logout: '로그아웃',
  },
  en: {
    path: '/en/customer-care',
    login: '/en/login?next=%2Fcustomer-care',
    entry: 'Open customer support',
    dialog: 'Customer support',
    close: 'Close',
    input: 'Message',
    send: 'Send',
    message: 'Synthetic guest inquiry.',
    receipt: 'Your message was received.',
    history: 'Support conversation',
    signIn: 'Sign in',
    privacy: 'Please do not enter personal information such as order numbers or contact details.',
    hidden: ['Request an agent', 'Delivery', 'Orders'],
    clear: 'Remove conversation from this device',
    clearConfirm: 'Remove',
    email: 'Email',
    password: 'Password',
    openMenu: 'Open menu',
    logout: 'Sign out',
  },
};
const profile = {
  storeName: 'Synthetic store',
  companyName: 'Synthetic company',
  representativeName: 'Synthetic',
  countryCode: 'KR',
  businessRegistrationNumber: '000-00-00000',
  address: 'Synthetic address',
  customerServiceEmail: 'support@example.test',
};

function respond(res, dataBody, status = 200, resultCode = null) {
  res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  res.end(JSON.stringify({ dataHeader: { success: status < 400, resultCode }, dataBody }));
}

async function readBody(req) {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  return JSON.parse(Buffer.concat(chunks));
}

/** 비회원 자격 하나에 대화 하나. `live` 를 끄면 만료된 자격이다 */
let issued;
let overlaps;
let failures;

async function guestConversation(req, res, url) {
  const token = req.headers['x-support-guest-token'];
  const guest = issued.find((candidate) => candidate.token === token);
  if (!guest?.live) return respond(res, null, 401, 'GUEST_SESSION_001');
  // BE 는 같은 자격의 동시 요청을 409 로 거절한다. 한 탭의 요청은 겹치지 않아야 한다.
  if (guest.active) overlaps.push(req.method + ' ' + url.pathname);
  guest.active = true;
  await delay(20);
  guest.active = false;

  const detail = conversations + '/' + guest.id;
  const conversation = { id: guest.id, status: 'AI_ACTIVE' };
  switch (req.method + ' ' + url.pathname) {
    case 'POST ' + conversations:
    case 'GET ' + detail:
      return respond(res, conversation);
    case 'POST ' + detail + '/messages': {
      const { content } = await readBody(req);
      guest.history.push({ seq: guest.history.length + 1, authorType: 'CUSTOMER', content });
      return respond(res, guest.history.at(-1));
    }
    case 'GET ' + detail + '/messages':
      return respond(res, pageOf(guest.history, url));
    default:
      return respond(res, null, 404, 'SUPPORT_010');
  }
}

function pageOf(history, url) {
  const cursor = Number(url.searchParams.get('cursor'));
  const messages = history.filter(({ seq }) => seq > cursor);
  const lastSeq = history.at(-1)?.seq ?? 0;
  return { messages, hasNext: false, nextCursor: messages.at(-1)?.seq ?? cursor, lastSeq };
}

const gateway = createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://' + loopback);
    assert.equal(req.headers.cookie, undefined);
    const guestToken = req.headers['x-support-guest-token'];
    if (url.pathname === '/api/v1/store/profile') return respond(res, profile);
    if (url.pathname === '/api/v1/auth/login') {
      const { email, password } = await readBody(req);
      assert.deepEqual([email, password], [member.email, member.password]);
      assert.equal(guestToken, undefined);
      return respond(res, member.tokens);
    }
    if (url.pathname === '/api/v1/auth/logout') return respond(res, null);
    if (url.pathname === guestSessions) {
      assert.equal(req.method, 'POST');
      assert.equal(req.headers.authorization, undefined);
      assert.equal(guestToken, undefined);
      const token = randomBytes(32).toString('base64url');
      issued.push({ token, id: String(501 + issued.length), live: true, history: [] });
      const expiresAt = new Date(Date.now() + 60 * 60 * 1000).toISOString();
      return respond(res, { token, expiresAt }, 201);
    }
    if (!url.pathname.startsWith(conversations)) return respond(res, null, 404);
    if (!req.headers.authorization) return await guestConversation(req, res, url);

    assert.equal(req.headers.authorization, 'Bearer ' + member.tokens.accessToken);
    assert.equal(guestToken, undefined);
    if (url.pathname.endsWith('/messages')) {
      return respond(res, pageOf([{ seq: 1, authorType: 'AGENT', content: member.reply }], url));
    }
    return respond(res, { id: '901', status: 'AI_ACTIVE' });
  } catch (error) {
    failures.push(error);
    respond(res, null, 500);
  }
});

let storefront;
let browser;
before(async () => {
  gateway.listen(0, loopback);
  await once(gateway, 'listening');
  const app = resolve(import.meta.dirname, '../../..');
  const standalone = resolve(app, '.next/standalone/apps/storefront');
  await cp(resolve(app, '.next/static'), resolve(standalone, '.next/static'), { recursive: true });
  storefront = spawn(process.execPath, ['server.js'], {
    cwd: standalone,
    env: {
      ...process.env,
      HOSTNAME: 'localhost',
      PORT: String(port),
      GATEWAY_URL: 'http://' + loopback + ':' + gateway.address().port,
      STOREFRONT_SUPPORT_WIDGET_ENABLED: 'true',
      STOREFRONT_SUPPORT_GUEST_ENABLED: 'true',
      STOREFRONT_SUPPORT_REALTIME_ENABLED: 'false',
      VISIT_ANALYTICS_ENABLED: 'false',
      LOCALE_HOSTS: '',
      NEXT_TELEMETRY_DISABLED: '1',
    },
    stdio: ['ignore', 'pipe', 'inherit'],
  });
  const output = createInterface({ input: storefront.stdout });
  await new Promise((accept, reject) => {
    const timeout = setTimeout(() => reject(new Error('Next 서버 시작 시간 초과')), 30_000);
    const ready = (error) => {
      clearTimeout(timeout);
      if (error) reject(error);
      else accept();
    };
    storefront.once('error', ready);
    storefront.once('exit', (code) => ready(new Error('Next 서버 종료: ' + code)));
    output.on('line', (line) => {
      if (/Ready in/.test(line)) ready();
    });
  });
  browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
  });
});

after(async () => {
  await browser?.close();
  if (storefront && storefront.exitCode === null && storefront.signalCode === null) {
    const stopped = once(storefront, 'exit');
    storefront.kill();
    await stopped;
  }
  if (gateway.listening) await new Promise((done) => gateway.close(done));
});

async function withContext(run) {
  issued = [];
  overlaps = [];
  failures = [];
  const context = await browser.newContext({
    viewport: { width: 390, height: 844 },
    serviceWorkers: 'block',
  });
  context.setDefaultTimeout(15_000);
  const bodies = [];
  const calls = [];
  context.on('request', (request) => {
    const url = new URL(request.url());
    if (url.pathname.startsWith('/api/v1/support/') && !url.pathname.endsWith('/faqs')) {
      calls.push(request.method() + ' ' + url.pathname);
    }
  });
  // 취소된 응답은 끝나지 않으므로 다 받은 응답만 본다. 이동으로 버려진 본문은 읽을 수 없다.
  context.on('requestfinished', (request) => {
    const url = new URL(request.url());
    if (url.origin !== origin || url.pathname.startsWith('/_next/')) return;
    bodies.push(
      request
        .response()
        .then(async (response) => url.pathname + ' ' + (await response.text()))
        .catch(() => ''),
    );
  });
  await context.route('**/*', (route) =>
    new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
  );
  try {
    await run(context, calls);
    const received = (await Promise.all(bodies)).join('\n');
    assert.ok(received.includes(guestSessions + ' {"dataHeader":{"success":true'));
    for (const { token } of issued) {
      assert.ok(!received.includes(token), '브라우저 응답 본문에 비회원 자격이 있습니다.');
    }
    assert.deepEqual(failures, []);
  } finally {
    await context.close();
  }
}

const isFocused = (locator) => locator.evaluate((element) => element === document.activeElement);

async function tabTo(page, target) {
  for (let steps = 0; steps < 40; steps += 1) {
    if (await isFocused(target)) return;
    await page.keyboard.press('Tab');
  }
  assert.ok(await isFocused(target), `Tab 키로 ${target}에 도달하지 못했습니다.`);
}

function widget(page, labels) {
  const dialog = page.getByRole('dialog', { name: labels.dialog, exact: true });
  const action = (name) => dialog.getByRole('button', { name, exact: true });
  return {
    dialog,
    action,
    entry: page.getByRole('button', { name: labels.entry, exact: true }),
    input: dialog.getByRole('textbox', { name: labels.input, exact: true }),
    rows: dialog.getByRole('list', { name: labels.history, exact: true }).getByRole('listitem'),
    signIn: dialog.getByRole('link', { name: labels.signIn, exact: true }),
  };
}

for (const [locale, labels] of Object.entries(cases)) {
  test(locale + ' 비회원 상담 왕복과 만료 복구 · 지우기 · 로그인 전환', { timeout: 90_000 }, () =>
    withContext(async (context, calls) => {
      const page = await context.newPage();
      const { dialog, action, entry, input, rows, signIn } = widget(page, labels);
      const guestCookie = async () =>
        (await context.cookies(origin + guestSessions)).find(({ name }) => name === 'cf_gs');
      const assertHiddenToken = async () =>
        assert.doesNotMatch(await page.evaluate(() => document.cookie), /cf_gs/);
      const take = () => calls.splice(0);
      const messagesOf = ({ id }) => conversations + '/' + id + '/messages';

      assert.equal((await page.goto(origin + labels.path)).status(), 200);
      await entry.waitFor();
      await page.waitForLoadState('networkidle');
      assert.deepEqual(take(), []);
      assert.equal(await guestCookie(), undefined);

      // 키보드로 열고 보낸 뒤 닫으면 열었던 버튼으로 초점이 돌아온다
      await tabTo(page, entry);
      await page.keyboard.press('Enter');
      await input.waitFor();
      assert.ok(await dialog.evaluate((node) => node.contains(document.activeElement)));
      assert.equal(issued.length, 1);
      const [first] = issued;
      assert.deepEqual(take(), [
        'POST ' + guestSessions,
        'POST ' + conversations,
        'GET ' + messagesOf(first),
      ]);
      const cookie = await guestCookie();
      assert.deepEqual(
        [cookie.value, cookie.httpOnly, cookie.sameSite, cookie.path],
        [first.token, true, 'Strict', '/api/v1/support'],
      );
      await assertHiddenToken();
      for (const name of labels.hidden) assert.equal(await action(name).count(), 0);
      assert.equal(await dialog.locator('a[href*="/mypage"]').count(), 0);
      assert.equal(await signIn.getAttribute('href'), labels.login);
      await dialog.getByText(labels.privacy, { exact: true }).waitFor();

      await tabTo(page, input);
      await page.keyboard.type(labels.message);
      await tabTo(page, action(labels.send));
      await page.keyboard.press('Enter');
      await dialog.getByText(labels.receipt, { exact: true }).waitFor();
      await rows.getByText(labels.message, { exact: true }).waitFor();
      await action(labels.clear).and(dialog.locator('button:enabled')).waitFor();
      assert.deepEqual(take(), [
        'POST ' + messagesOf(first),
        'GET ' + conversations + '/' + first.id,
        'GET ' + messagesOf(first),
      ]);
      await page.keyboard.press('Escape');
      await dialog.waitFor({ state: 'hidden' });
      assert.ok(await isFocused(entry));

      // 새로고침해도 같은 자격으로 이어진다
      assert.equal((await page.reload()).status(), 200);
      await entry.click();
      await rows.getByText(labels.message, { exact: true }).waitFor();
      assert.equal(issued.length, 1);
      await action(labels.close).click();
      take();

      // 만료된 자격은 한 번만 다시 발급하고 새 대화를 연다
      first.live = false;
      await entry.click();
      await input.waitFor();
      assert.equal(issued.length, 2);
      const [, second] = issued;
      assert.deepEqual(take(), [
        'POST ' + guestSessions,
        'POST ' + conversations,
        'POST ' + guestSessions,
        'POST ' + conversations,
        'GET ' + messagesOf(second),
      ]);
      assert.equal((await guestCookie()).value, second.token);
      assert.equal(await rows.count(), 0);
      await input.fill(labels.message);
      await action(labels.send).click();
      await rows.getByText(labels.message, { exact: true }).waitFor();
      await action(labels.clear).and(dialog.locator('button:enabled')).waitFor();

      // 지우면 자격과 화면이 비고 초점은 열었던 버튼으로 돌아온다
      await tabTo(page, action(labels.clear));
      await page.keyboard.press('Enter');
      await tabTo(page, action(labels.clearConfirm));
      await page.keyboard.press('Enter');
      await dialog.waitFor({ state: 'hidden' });
      assert.ok(await isFocused(entry));
      assert.equal(await guestCookie(), undefined);
      assert.equal(await page.getByText(labels.message, { exact: true }).count(), 0);
      await entry.click();
      await input.waitFor();
      assert.equal(issued.length, 3);
      assert.equal(await rows.count(), 0);
      await input.fill(labels.message);
      await action(labels.send).click();
      await rows.getByText(labels.message, { exact: true }).waitFor();

      // 로그인하면 비회원 대화는 이어지지 않고 자격도 남지 않는다
      await signIn.click();
      await page.waitForURL(origin + labels.login);
      assert.equal(await dialog.count(), 0);
      await page.getByRole('textbox', { name: labels.email, exact: true }).fill(member.email);
      await page.getByLabel(labels.password, { exact: true }).fill(member.password);
      await page.getByRole('button', { name: labels.signIn, exact: true }).click();
      await page.waitForURL(origin + labels.path);
      await entry.waitFor();
      assert.equal(await page.getByText(labels.message, { exact: true }).count(), 0);
      assert.equal(await guestCookie(), undefined);
      take();
      await entry.click();
      await rows.getByText(member.reply, { exact: true }).waitFor();
      assert.equal(await rows.count(), 1);
      assert.equal(await action(labels.clear).count(), 0);
      await action(labels.hidden[0]).waitFor();
      assert.deepEqual(take(), ['POST ' + conversations, 'GET ' + conversations + '/901/messages']);
      await action(labels.close).click();

      // 로그아웃하면 회원 대화도 앞선 비회원 대화도 보이지 않는다
      await page.getByRole('button', { name: labels.openMenu, exact: true }).click();
      await page.getByRole('button', { name: labels.logout, exact: true }).click();
      await page.waitForURL(origin + (locale === 'en' ? '/en' : '/'));
      assert.equal((await page.goto(origin + labels.path)).status(), 200);
      await entry.click();
      await input.waitFor();
      assert.equal(issued.length, 4);
      assert.equal(await rows.count(), 0);
      assert.equal(await page.getByText(labels.message, { exact: true }).count(), 0);
      assert.equal(await page.getByText(member.reply, { exact: true }).count(), 0);
      await assertHiddenToken();
      assert.deepEqual(overlaps, []);
    }),
  );
}

test(
  '두 탭이 함께 열어도 자격을 한 번만 발급하고, 지우면 다른 탭도 비운다',
  { timeout: 60_000 },
  () =>
    withContext(async (context) => {
      const labels = cases.ko;
      const tabs = [await context.newPage(), await context.newPage()].map((page) => ({
        page,
        ...widget(page, labels),
      }));
      for (const { page, entry } of tabs) {
        assert.equal((await page.goto(origin + labels.path)).status(), 200);
        await entry.waitFor();
        await page.waitForLoadState('networkidle');
      }
      await Promise.all(tabs.map(({ entry }) => entry.click()));
      await Promise.all(tabs.map(({ input }) => input.waitFor()));
      assert.equal(issued.length, 1);

      const [first, second] = tabs;
      await first.input.fill(labels.message);
      await first.action(labels.send).click();
      await first.rows.getByText(labels.message, { exact: true }).waitFor();
      await second.action('대화 새로고침').click();
      await second.rows.getByText(labels.message, { exact: true }).waitFor();
      await first.action(labels.clear).click();
      await first.action(labels.clearConfirm).click();
      await first.dialog.waitFor({ state: 'hidden' });
      await second.dialog.waitFor({ state: 'hidden' });
      assert.equal(await second.page.getByText(labels.message, { exact: true }).count(), 0);
    }),
);

test('지우는 중에 창을 닫아도 끝까지 지우고 완료를 알린다', { timeout: 60_000 }, () =>
  withContext(async (context) => {
    const labels = cases.ko;
    const page = await context.newPage();
    const { dialog, action, entry, input, rows } = widget(page, labels);
    const hasCookie = async () =>
      (await context.cookies(origin + guestSessions)).some(({ name }) => name === 'cf_gs');
    let release;
    const released = new Promise((done) => (release = done));
    let deleting;
    const requested = new Promise((done) => (deleting = done));
    await page.route('**' + guestSessions, async (route) => {
      if (route.request().method() === 'DELETE') {
        deleting();
        await released;
      }
      await route.continue();
    });

    assert.equal((await page.goto(origin + labels.path)).status(), 200);
    await entry.click();
    await input.waitFor();
    await input.fill(labels.message);
    await action(labels.send).click();
    await rows.getByText(labels.message, { exact: true }).waitFor();
    await dialog.locator('textarea:enabled').fill(labels.message);
    await action(labels.clear).click();
    await action(labels.clearConfirm).click();
    await requested;
    await page.keyboard.press('Escape');
    await dialog.waitFor({ state: 'hidden' });
    assert.ok(await hasCookie());

    release();
    await page
      .getByRole('status')
      .filter({ hasText: '이 기기에서 대화를 지웠습니다.' })
      .waitFor({ state: 'attached' });
    assert.ok(!(await hasCookie()));
    await entry.click();
    await input.waitFor();
    assert.equal(issued.length, 2);
    assert.equal(await rows.count(), 0);
    assert.equal(await input.inputValue(), '');
    assert.deepEqual(overlaps, []);
  }),
);
