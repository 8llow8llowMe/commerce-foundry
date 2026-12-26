// frontend/ 에서 스토어프론트를 먼저 빌드한 뒤 돌린다. 가짜 게이트웨이만 쓴다.
// NODE_PATH=/path/to/node_modules CHROMIUM_PATH=/usr/bin/chromium node --test browser-tests/social-account-unlink.test.mjs
// SHOTS_DIR 을 주면 상태별 화면을 그 디렉터리에 남긴다.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import {
  GATEWAY_DETAIL,
  LINKS_API,
  LOGIN_API,
  LOGOUT_API,
  PASSWORD,
  startUnlinkGateway,
} from './fixtures/social-account-unlink-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const PAGE = '/mypage/social';
const LOGIN = '/login?next=%2Fmypage%2Fsocial';
const UNLINK_API = LINKS_API + '/kakao/disconnection';
const AUTH_NAMES = ['cf_at', 'cf_rt'];
const button = (scope, name) => scope.getByRole('button', { name, exact: true });
const text = (scope, value) => scope.getByText(value, { exact: true });
const heading = (page, name) => page.getByRole('heading', { name, exact: true });

const copy = {
  ko: {
    prefix: '',
    naver: '네이버',
    signUpUsed: '가입에 사용함',
    socialOnly:
      '간편 로그인으로 가입한 계정입니다. 가입할 때 쓴 간편 로그인으로만 로그인할 수 있어 여기서 연결하거나 해제할 수 없습니다.',
    unlink: '카카오 연결 해제',
    link: '카카오 연결하기',
    title: '카카오 연결 해제 — 비밀번호 확인',
    warnings: [
      '해제하면 이 기기를 포함한 모든 기기에서 로그아웃됩니다. 다른 기기는 조금 늦게 로그아웃될 수 있습니다.',
      '카카오의 "연결된 서비스" 목록에서는 지워지지 않습니다. 필요하면 카카오에서 직접 연결을 끊어 주세요.',
      '해제한 뒤 바로 카카오로 로그인하면 별도 계정이 만들어져 이 계정에 다시 연결하지 못할 수 있습니다. 다시 쓰려면 비밀번호로 먼저 로그인한 뒤 연결해 주세요.',
    ],
    currentPassword: '현재 비밀번호',
    submit: '확인하고 해제',
    loginNotice:
      '카카오 연결을 해제했고 모든 기기에서 로그아웃됩니다. 다른 기기는 조금 늦을 수 있습니다.',
    logoutFailedTitle: '로그아웃을 마치지 못했습니다',
    logoutFailed:
      '카카오 연결은 해제했지만 이 기기의 로그아웃을 마치지 못했습니다. 다시 시도해 주세요.',
    logoutRetry: '다시 로그아웃',
    support: '고객 상담',
    loginBeforeLink: '간편 로그인을 연결하려면 먼저 이메일과 비밀번호로 로그인해 주세요.',
    notLinked: '카카오 연결은 이미 해제되어 있습니다. 로그인은 그대로 유지됩니다.',
    wrongPassword: '현재 비밀번호를 확인할 수 없습니다. 다시 입력해 주세요.',
    disabled: '지금은 연결을 해제할 수 없습니다. 연결은 그대로입니다. 잠시 후 다시 시도해 주세요.',
    unknownTitle: '해제 결과를 확인하지 못했습니다',
    unknown:
      '연결이 해제됐는지 아직 알 수 없고, 로그인이 끊겼을 수 있습니다. 이메일과 비밀번호로 다시 로그인해 연결 상태를 확인해 주세요.',
    checkAgain: '다시 로그인하고 확인하기',
    email: '이메일',
    password: '비밀번호',
    login: '로그인',
  },
  en: {
    prefix: '/en',
    naver: 'Naver',
    signUpUsed: 'Used to sign up',
    socialOnly:
      'This account was created with quick sign-in. You can only sign in with the option you signed up with, so it cannot be linked or unlinked here.',
    unlink: 'Unlink Kakao',
    link: 'Link Kakao',
    title: 'Unlink Kakao — confirm your password',
    warnings: [
      'Unlinking signs you out on every device, including this one. Other devices may take a little longer.',
      'It does not remove this store from the connected services list in your Kakao account. To remove it there, disconnect it in Kakao.',
      'If you sign in with Kakao right after unlinking, a separate account may be created and you may not be able to link Kakao to this account again. To use it again, sign in with your password first, then link it.',
    ],
    currentPassword: 'Current password',
    submit: 'Confirm and unlink',
    loginNotice:
      'Your Kakao account is unlinked and you are being signed out on every device. Other devices may take a little longer.',
    logoutFailedTitle: 'We could not finish signing you out',
    logoutFailed:
      'Your Kakao account is unlinked, but we could not finish signing you out on this device. Please try again.',
    logoutRetry: 'Sign out again',
    support: 'Customer support',
    loginBeforeLink: 'To link quick sign-in, please sign in with your email and password first.',
    notLinked: 'Your Kakao account was already unlinked. You are still signed in.',
    wrongPassword: 'We could not confirm your current password. Please try again.',
    disabled:
      'Unlinking is unavailable right now. Your account is still linked. Please try again in a moment.',
    unknownTitle: 'We could not confirm the result',
    unknown:
      'We do not know yet whether the account was unlinked, and you may have been signed out. Please sign in again with your email and password to check.',
    checkAgain: 'Sign in again and check',
    email: 'Email',
    password: 'Password',
    login: 'Sign in',
  },
};

async function startStorefront(t, gatewayOrigin) {
  const runtime = await mkdtemp(join(tmpdir(), 'cf-social-unlink-'));
  let child;
  let closed;
  t.after(async () => {
    try {
      if (child?.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
      await closed;
    } finally {
      await rm(runtime, { recursive: true, force: true, maxRetries: 3 });
    }
  });

  const next = join(import.meta.dirname, '../apps/storefront/.next');
  const cwd = join(runtime, 'apps/storefront');
  await cp(join(next, 'standalone'), runtime, {
    recursive: true,
    verbatimSymlinks: true,
    filter: (source) => !/^\.env(?:\.|$)/.test(basename(source)),
  });
  await cp(join(next, 'static'), join(cwd, '.next/static'), { recursive: true });

  // standalone 서버는 PORT=0 을 기본 포트로 본다
  const probe = createServer();
  probe.listen(0, 'localhost');
  await once(probe, 'listening');
  const { port } = probe.address();
  await new Promise((resolve) => probe.close(resolve));
  const origin = 'http://localhost:' + port;

  child = spawn(process.execPath, ['server.js'], {
    cwd,
    env: {
      PATH: process.env.PATH,
      NODE_ENV: 'production',
      NODE_OPTIONS: '--dns-result-order=ipv4first',
      GATEWAY_URL: gatewayOrigin,
      HOSTNAME: 'localhost',
      PORT: String(port),
      NEXT_PUBLIC_SITE_URL: origin,
      LOCALE_HOSTS: '',
      NEXT_TELEMETRY_DISABLED: '1',
      VISIT_ANALYTICS_ENABLED: 'false',
      // 세션 변경 알림을 받아 다시 그리는 화면이 함께 있어도 이동이 밀리지 않는지 본다
      STOREFRONT_SUPPORT_WIDGET_ENABLED: 'true',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  closed = once(child, 'close');
  void closed.catch(() => {});
  const ready = Promise.withResolvers();
  const log = { text: '' };
  const onData = (chunk) => {
    log.text += chunk;
    if (log.text.includes('Ready in')) ready.resolve();
  };
  child.stdout.on('data', onData);
  child.stderr.on('data', onData);
  child.once('error', ready.reject);
  child.once('exit', (code, signal) =>
    ready.reject(new Error('Storefront exited: ' + (signal ?? code))),
  );
  await Promise.race([
    ready.promise,
    delay(30_000, null, { ref: false }).then(() =>
      assert.fail('Standalone storefront did not start'),
    ),
  ]);
  return { origin, log };
}

/** 회원으로 로그인한 브라우저 하나. 끝날 때 비밀번호가 해제 · 로그인 본문 밖에 없는지 본다 */
async function openBrowser(t, { browser, storefront, gateway }, member) {
  const { origin } = storefront;
  const context = await browser.newContext({ serviceWorkers: 'block' });
  const { accessToken, refreshToken } = gateway.signIn(member);
  await context.addCookies(
    [accessToken, refreshToken].map((value, index) => ({
      name: AUTH_NAMES[index],
      value,
      url: origin,
      httpOnly: true,
      sameSite: 'Lax',
    })),
  );
  const page = await context.newPage();
  page.setDefaultTimeout(10_000);
  const requests = [];
  const problems = [];
  const consoleLines = [];
  page.on('console', (message) => consoleLines.push(message.text()));
  page.on('pageerror', (error) => problems.push(String(error)));
  page.on('request', (request) => requests.push(request));
  await context.route('**/*', (route) => {
    const url = new URL(route.request().url());
    if (url.origin === origin) return route.continue();
    problems.push(route.request().method() + ' ' + url.origin);
    return route.abort();
  });
  t.after(async () => {
    try {
      for (const request of requests) {
        const { pathname, search } = new URL(request.url());
        const headers = await request.allHeaders().catch(() => request.headers());
        assert.equal(headers.authorization, undefined);
        assert.ok(!(pathname + search + JSON.stringify(headers)).includes(PASSWORD), pathname);
        if (request.method() !== 'POST' || ![UNLINK_API, LOGIN_API].includes(pathname)) {
          assert.ok(!(request.postData() ?? '').includes(PASSWORD), pathname);
        }
      }
      assert.ok(!consoleLines.join('\n').includes(PASSWORD), 'Password in the browser console');
      assert.deepEqual(problems, []);
    } finally {
      await context.close();
    }
  });
  const posts = () =>
    requests
      .filter((request) => request.method() === 'POST')
      .map((request) => new URL(request.url()).pathname);
  return { page, context, origin, posts, accessToken };
}

const authCookies = async ({ context, origin }) =>
  (await context.cookies(origin))
    .filter(({ name, value }) => AUTH_NAMES.includes(name) && value !== '')
    .map(({ name, value }) => name + '=' + value)
    .sort();

async function expectNoTrace(page) {
  const seen = await page.evaluate(() =>
    JSON.stringify([
      location.href,
      document.referrer,
      history.state,
      Object.entries(localStorage),
      Object.entries(sessionStorage),
      document.cookie,
      window.navigation?.entries().map((entry) => [entry.url, entry.getState()]) ?? [],
      document.documentElement.outerHTML,
    ]),
  );
  assert.ok(!seen.includes(PASSWORD), 'Password stayed in the page');
  assert.ok(!seen.includes(GATEWAY_DETAIL), 'Upstream detail in the page');
}

async function shoot(page, name) {
  if (!process.env.SHOTS_DIR) return;
  for (const [label, width, height] of [
    ['mobile', 390, 844],
    ['pc', 1280, 900],
  ]) {
    await page.setViewportSize({ width, height });
    await page.screenshot({
      path: join(process.env.SHOTS_DIR, name + '-' + label + '.png'),
      fullPage: true,
    });
  }
}

const main = (page) => page.getByRole('main');
const focusedText = (page) => page.evaluate(() => document.activeElement?.textContent);

/** 해제 폼을 열고 제출 버튼의 설명으로 안내 세 가지가 보이는지 확인한다 */
async function openForm(page, labels) {
  await button(main(page), labels.unlink).click();
  await heading(page, labels.title).waitFor();
  assert.equal(await focusedText(page), labels.title);
  const notes = await button(main(page), labels.submit).getAttribute('aria-describedby');
  const items = page.locator('[id="' + notes + '"] li');
  assert.deepEqual(await items.allInnerTexts(), labels.warnings);
  for (const item of await items.all()) assert.ok(await item.isVisible());
}

async function submitUnlink(page, labels, password = PASSWORD) {
  await main(page).getByLabel(labels.currentPassword, { exact: true }).fill(password);
  const [response] = await Promise.all([
    page.waitForResponse((item) => new URL(item.url()).pathname === UNLINK_API),
    button(main(page), labels.submit).click(),
  ]);
  return response;
}

/** 로그인 화면에서 비밀번호로 로그인하면 연결 화면의 목록을 다시 읽는다 */
async function signInAndCheck(page, labels, member, expected) {
  await main(page).getByLabel(labels.email, { exact: true }).fill(member.email);
  await main(page).getByLabel(labels.password, { exact: true }).fill(PASSWORD);
  await button(main(page), labels.login).click();
  await page.waitForURL((url) => url.pathname === labels.prefix + PAGE && url.search === '');
  await button(main(page), expected).waitFor();
}

async function expectUnknown(session, labels, member, expected, shot) {
  const { page, posts } = session;
  await heading(page, labels.unknownTitle).waitFor();
  await text(page.getByRole('alert'), labels.unknown).waitFor();
  assert.equal(await focusedText(page), labels.unknownTitle);
  assert.equal(await main(page).getByRole('listitem').count(), 0);
  assert.deepEqual(posts(), [UNLINK_API]);
  await expectNoTrace(page);
  if (shot) await shoot(page, shot);
  await button(main(page), labels.checkAgain).click();
  await page.waitForURL(session.origin + labels.prefix + LOGIN);
  await text(page, labels.loginBeforeLink).waitFor();
  assert.equal(await text(page, labels.loginNotice).count(), 0);
  assert.deepEqual(posts(), [UNLINK_API, LOGOUT_API]);
  assert.deepEqual(await authCookies(session), []);
  await signInAndCheck(page, labels, member, expected);
}

const scenarios = {
  '간편 로그인 전용 계정은 가입에 쓴 소셜만 보이고 버튼이 없다': {
    member: { providers: ['naver'], passwordEnabled: false },
    async run({ page }, labels, _, __, locale) {
      await text(page, labels.socialOnly).waitFor();
      const items = main(page).getByRole('listitem');
      assert.deepEqual(await items.allInnerTexts(), [labels.naver + '\n' + labels.signUpUsed]);
      assert.equal(await main(page).getByRole('button').count(), 0);
      assert.equal(await main(page).locator('form').count(), 0);
      await shoot(page, locale + '-social-only');
    },
  },

  '해제 → 로그아웃 → 로그인 화면 → 다시 로그인해 목록 확인': {
    member: { providers: ['kakao'] },
    async run(session, labels, member, gateway, locale) {
      const { page, origin, posts, accessToken } = session;
      await button(main(page), labels.unlink).waitFor();
      await button(page, labels.support).waitFor();
      await shoot(page, locale + '-list');
      await openForm(page, labels);
      await shoot(page, locale + '-form');
      const response = await submitUnlink(page, labels);
      assert.equal(response.status(), 200);
      await page.waitForURL(origin + labels.prefix + LOGIN + '&unlinked=kakao');
      await text(page.getByRole('status'), labels.loginNotice).waitFor();
      await text(page, labels.loginBeforeLink).waitFor();
      // 상담 위젯이 세션 변경을 받아 다시 그린 뒤에도 안내가 남는다
      await page.waitForLoadState('networkidle');
      assert.equal(page.url(), origin + labels.prefix + LOGIN + '&unlinked=kakao');
      assert.ok(await text(page.getByRole('status'), labels.loginNotice).isVisible());
      assert.deepEqual(posts(), [UNLINK_API, LOGOUT_API]);
      assert.deepEqual(await authCookies(session), []);
      assert.ok(!gateway.accepts(accessToken));
      await expectNoTrace(page);
      await shoot(page, locale + '-login-notice');
      await signInAndCheck(page, labels, member, labels.link);
    },
  },

  '로그아웃이 실패하면 옮기지 않고, 다시 로그아웃하면 로그인 화면으로 간다': {
    member: { providers: ['kakao'] },
    async run(session, labels, member, gateway, locale) {
      const { page, context, origin, accessToken } = session;
      const block = (route) => route.abort();
      await context.route('**' + LOGOUT_API, block);
      await page.goto(origin + labels.prefix + '/mypage');
      await page.goto(origin + labels.prefix + PAGE);
      const before = await authCookies(session);
      await openForm(page, labels);
      await submitUnlink(page, labels);
      await heading(page, labels.logoutFailedTitle).waitFor();
      await text(page.getByRole('alert'), labels.logoutFailed).waitFor();
      assert.equal(await focusedText(page), labels.logoutFailedTitle);
      await page.waitForLoadState('networkidle');
      // 이 기기는 아직 로그인된 채다 — 로그아웃됐다고 하지 않는다
      assert.equal(page.url(), origin + labels.prefix + PAGE);
      assert.deepEqual(await authCookies(session), before);
      assert.ok(gateway.accepts(accessToken));
      await expectNoTrace(page);
      await shoot(page, locale + '-logout-failed');

      await context.unroute('**' + LOGOUT_API, block);
      await button(main(page), labels.logoutRetry).click();
      await page.waitForURL(origin + labels.prefix + LOGIN + '&unlinked=kakao');
      await text(page.getByRole('status'), labels.loginNotice).waitFor();
      assert.deepEqual(await authCookies(session), []);
      assert.ok(!gateway.accepts(accessToken));
      await page.goBack();
      assert.notEqual(new URL(page.url()).pathname, labels.prefix + PAGE);
      await page.goForward();
      await text(page.getByRole('status'), labels.loginNotice).waitFor();
      await signInAndCheck(page, labels, member, labels.link);
    },
  },

  'access 만 끊겼으면 다시 받은 토큰으로 한 번 해제한다': {
    member: { providers: ['kakao'] },
    async run({ page, origin, posts }, labels, member, gateway) {
      await openForm(page, labels);
      gateway.expireAccess(member);
      assert.equal((await submitUnlink(page, labels)).status(), 200);
      await page.waitForURL(origin + labels.prefix + LOGIN + '&unlinked=kakao');
      assert.deepEqual(member.providers, []);
      assert.deepEqual(posts(), [UNLINK_API, LOGOUT_API]);
    },
  },

  '이미 해제돼 있었으면 로그인을 유지하고 목록만 바꾼다': {
    member: { providers: ['kakao'] },
    async run(session, labels, member, _, locale) {
      const { page, posts } = session;
      await openForm(page, labels);
      const before = await authCookies(session);
      member.providers = [];
      await submitUnlink(page, labels);
      await text(page.getByRole('status'), labels.notLinked).waitFor();
      assert.equal(await focusedText(page), labels.notLinked);
      await button(main(page), labels.link).waitFor();
      assert.deepEqual(posts(), [UNLINK_API]);
      assert.deepEqual(await authCookies(session), before);
      await expectNoTrace(page);
      await shoot(page, locale + '-not-linked');
    },
  },

  '비밀번호가 다르면 폼에 남고 비밀번호를 비운다': {
    member: { providers: ['kakao'] },
    async run(session, labels, member, _, locale) {
      const { page } = session;
      await openForm(page, labels);
      // 틀린 비밀번호도 남지 않는지 보려고 시험 비밀번호를 앞에 둔다
      const response = await submitUnlink(page, labels, PASSWORD + 'x');
      assert.equal(response.status(), 400);
      await text(page.getByRole('alert'), labels.wrongPassword).waitFor();
      const field = main(page).getByLabel(labels.currentPassword, { exact: true });
      assert.equal(await field.inputValue(), '');
      assert.deepEqual(member.providers, ['kakao']);
      await expectNoTrace(page);
      await shoot(page, locale + '-wrong-password');
    },
  },

  'AUTH_060 은 연결이 그대로라고 폼에 알린다': {
    member: { providers: ['kakao'], failure: [503, 'AUTH_060'] },
    async run(session, labels, _, __, locale) {
      const { page, posts } = session;
      await openForm(page, labels);
      const before = await authCookies(session);
      assert.equal((await submitUnlink(page, labels)).status(), 503);
      await text(page.getByRole('alert'), labels.disabled).waitFor();
      assert.deepEqual(posts(), [UNLINK_API]);
      assert.deepEqual(await authCookies(session), before);
      await expectNoTrace(page);
      await shoot(page, locale + '-auth-060');
    },
  },

  'AUTH_013 뒤에는 다시 로그인해 확인하게 한다': {
    member: { providers: ['kakao'], failure: [503, 'AUTH_013'] },
    async run(session, labels, member, _, locale) {
      await openForm(session.page, labels);
      assert.equal((await submitUnlink(session.page, labels)).status(), 503);
      await expectUnknown(session, labels, member, labels.unlink, locale + '-unknown');
    },
  },

  '다른 기기에서 끊긴 로그인(401)은 해제 성공으로 보이지 않는다': {
    member: { providers: ['kakao'] },
    async run(session, labels, member, gateway) {
      await openForm(session.page, labels);
      gateway.unlinkElsewhere(member, 'kakao');
      assert.equal((await submitUnlink(session.page, labels)).status(), 401);
      await expectUnknown(session, labels, member, labels.link);
    },
  },

  '처리됐지만 응답을 못 받으면 결과를 모른다고 알린다': {
    member: { providers: ['kakao'], failure: 'drop' },
    async run(session, labels, member) {
      await openForm(session.page, labels);
      assert.equal((await submitUnlink(session.page, labels)).status(), 503);
      await expectUnknown(session, labels, member, labels.link);
    },
  },
};

test('social account unlink in a real browser', { timeout: 120_000 }, async (t) => {
  const gateway = await startUnlinkGateway();
  t.after(() => gateway.close());
  const storefront = await startStorefront(t, gateway.origin);
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: [
      '--no-proxy-server',
      '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE localhost, EXCLUDE 127.0.0.1',
    ],
  });
  t.after(() => browser.close());

  // 시나리오마다 회원과 context 가 따로라 동시에 돌린다
  await t.test('scenarios', { concurrency: 4 }, async (group) => {
    const running = [];
    for (const [locale, labels] of Object.entries(copy)) {
      for (const [name, { member: values, run }] of Object.entries(scenarios)) {
        running.push(
          group.test(locale + ' ' + name, async (subtest) => {
            const member = gateway.addMember({ ...values });
            const session = await openBrowser(subtest, { browser, storefront, gateway }, member);
            await session.page.goto(storefront.origin + labels.prefix + PAGE);
            await run(session, labels, member, gateway, locale);
          }),
        );
      }
    }
    await Promise.all(running);
  });

  assert.deepEqual(gateway.problems, []);
  for (const call of gateway.received) {
    assert.ok(!(call.url + call.headers).includes(PASSWORD), 'Password reached a URL or header');
    if (![UNLINK_API, LOGIN_API].includes(call.url)) assert.ok(!call.body.includes(PASSWORD));
  }
  assert.ok(gateway.received.some((call) => call.url === UNLINK_API));
  assert.ok(!storefront.log.text.includes(PASSWORD), 'Password in the server log');
});
