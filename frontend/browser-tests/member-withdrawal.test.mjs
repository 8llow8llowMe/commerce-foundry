// frontend/ 에서 스토어프론트를 먼저 빌드한 뒤 돌린다. 가짜 게이트웨이만 쓴다 — 실제 회원 탈퇴를 부르지 않는다.
// NODE_PATH=/path/to/node_modules CHROMIUM_PATH=/usr/bin/chromium node --test browser-tests/member-withdrawal.test.mjs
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
  LOGIN_API,
  LOGOUT_API,
  PASSWORD,
  startWithdrawalGateway,
  WITHDRAWAL_API,
} from './fixtures/member-withdrawal-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const PAGE = '/mypage/profile';
const COMPLETE = '/withdrawal/complete';
const LOGIN = '/login?next=%2Fmypage%2Fprofile';
const AUTH_NAMES = ['cf_at', 'cf_rt'];
const MOBILE = { width: 360, height: 740 };
const DESKTOP = { width: 1280, height: 900 };
const button = (scope, name) => scope.getByRole('button', { name, exact: true });
const text = (scope, value) => scope.getByText(value, { exact: true });
const heading = (page, name) => page.getByRole('heading', { name, exact: true });
const main = (page) => page.getByRole('main');
/** 확인 버튼이 창이 열린 직후의 포인터 누름을 무시하는 시간(`CONFIRM_GUARD_MS`)보다 길게 */
const CONFIRM_GUARD_MS = 1000;
const focusedText = (page) => page.evaluate(() => document.activeElement?.textContent);

const copy = {
  ko: {
    prefix: '',
    profile: '회원 정보',
    check: '탈퇴 가능 여부 확인',
    eligible: '현재 회원 탈퇴가 가능한 상태입니다.',
    start: '탈퇴 진행하기',
    title: '회원 탈퇴',
    providerWarning:
      '카카오의 "연결된 서비스" 목록에서는 지워지지 않습니다. 필요하면 카카오에서 직접 연결을 끊어 주세요.',
    recentLogin:
      '카카오 로그인으로 가입한 계정입니다. 본인 확인을 위해 방금 로그인한 상태여야 합니다. 로그인한 지 시간이 지났다면 로그아웃하고 카카오 로그인으로 다시 로그인한 뒤 진행해 주세요.',
    currentPassword: '현재 비밀번호',
    target: '탈퇴할 계정: ',
    reset: '비밀번호를 잊으셨나요?',
    sessionChanged:
      '로그인 상태가 바뀌었을 수 있어 이 화면의 탈퇴 진행을 멈췄습니다. 화면을 새로 고쳐 계정을 확인해 주세요.',
    home: '홈으로 가기',
    submit: '탈퇴하기',
    confirmTitle: '정말 탈퇴할까요?',
    confirmSubmit: '확인하고 탈퇴',
    cancel: '취소',
    submitting: '탈퇴 처리 중입니다. 화면을 닫지 말고 기다려 주세요.',
    wrongPassword: '현재 비밀번호를 확인할 수 없습니다. 다시 입력해 주세요.',
    blocked: '끝나지 않은 주문 · 취소 · 반품 · 환불이 있어 탈퇴하지 않았습니다.',
    blocker: '진행 중인 주문 (2건)',
    disabled: '지금은 회원 탈퇴를 이용할 수 없습니다. 회원 정보는 그대로입니다.',
    reloginTitle: '다시 로그인해 주세요',
    reloginSubmit: '로그아웃하고 다시 로그인',
    unknownTitle: '탈퇴 결과를 확인하지 못했습니다',
    checkAgain: '다시 로그인하고 확인하기',
    doneTitle: '탈퇴가 완료됐습니다',
    neutralTitle: '회원 탈퇴 안내',
    account: '마이페이지',
    email: '이메일',
    password: '비밀번호',
    login: '로그인',
  },
  en: {
    prefix: '/en',
    profile: 'Profile',
    check: 'Check eligibility',
    eligible: 'Your account is currently eligible for closure.',
    start: 'Continue to close account',
    title: 'Close your account',
    providerWarning:
      'Closing your account does not remove this store from the connected services list in your Kakao account. To remove it there, disconnect it in Kakao.',
    recentLogin:
      'You signed up with Kakao sign-in. To confirm it is you, you need to have signed in just now. If it has been a while, sign out, sign in again with Kakao sign-in, and then continue.',
    currentPassword: 'Current password',
    target: 'Account to close: ',
    reset: 'Forgot your password?',
    sessionChanged:
      'Your sign-in may have changed, so we stopped the account closure on this page. Refresh the page and check which account is signed in.',
    home: 'Go to the home page',
    submit: 'Close account',
    confirmTitle: 'Close your account for good?',
    confirmSubmit: 'Confirm and close',
    cancel: 'Cancel',
    submitting: 'Closing your account. Please keep this page open.',
    wrongPassword: 'We could not confirm your current password. Please try again.',
    blocked:
      'Your account was not closed because you have an unfinished order, cancellation, return or refund.',
    blocker: 'Orders in progress (2)',
    disabled: 'Account closure is unavailable right now. Your account has not changed.',
    reloginTitle: 'Please sign in again',
    reloginSubmit: 'Sign out and sign in again',
    unknownTitle: 'We could not confirm the result',
    checkAgain: 'Sign in again and check',
    doneTitle: 'Your account is closed',
    neutralTitle: 'About closing your account',
    account: 'My account',
    email: 'Email',
    password: 'Password',
    login: 'Sign in',
  },
};

async function startStorefront(t, gatewayOrigin) {
  const runtime = await mkdtemp(join(tmpdir(), 'cf-member-withdrawal-'));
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

const tokensIn = (value, gateway) => gateway.issued.filter((token) => value.includes(token));

/** 이 브라우저의 인증 쿠키를 회원의 새 로그인으로 바꾼다. `access` 가 false 면 access 쿠키는 없다 */
async function setAuthCookies(context, origin, { accessToken, refreshToken }, access = true) {
  await context.addCookies(
    [accessToken, refreshToken].map((value, index) => ({
      name: AUTH_NAMES[index],
      value,
      url: origin,
      httpOnly: true,
      sameSite: 'Lax',
    })),
  );
  if (!access) await context.clearCookies({ name: AUTH_NAMES[0] });
}

/** 회원으로 로그인한 모바일 너비 브라우저 하나. 끝날 때 비밀번호 · 토큰이 있으면 안 되는 곳을 훑는다 */
async function openBrowser(t, { browser, storefront, gateway }, member) {
  const { origin } = storefront;
  const context = await browser.newContext({ serviceWorkers: 'block', viewport: MOBILE });
  await setAuthCookies(context, origin, gateway.signIn(member));
  const page = await context.newPage();
  page.setDefaultTimeout(10_000);
  const requests = [];
  const problems = [];
  const consoleLines = [];
  const bodies = [];
  // 탭을 더 열어도 함께 훑는다
  context.on('console', (message) => consoleLines.push(message.text()));
  context.on('weberror', (error) => problems.push(String(error.error())));
  context.on('request', (request) => requests.push(request));
  context.on('response', (response) => {
    if (!new URL(response.url()).pathname.startsWith('/api/')) return;
    const headers = { ...response.headers() };
    // 토큰은 httpOnly 쿠키로만 온다
    delete headers['set-cookie'];
    bodies.push(
      response.text().then(
        (body) => JSON.stringify(headers) + body,
        () => '',
      ),
    );
  });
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
        const headers = request.headers();
        assert.equal(headers.authorization, undefined);
        assert.ok(!(pathname + search + JSON.stringify(headers)).includes(PASSWORD), pathname);
        const body = request.postData() ?? '';
        assert.deepEqual(tokensIn(request.url() + body, gateway), [], pathname);
        if (request.method() !== 'POST' || ![WITHDRAWAL_API, LOGIN_API].includes(pathname)) {
          assert.ok(!body.includes(PASSWORD), pathname);
        }
      }
      const seen = consoleLines.join('\n') + (await Promise.all(bodies)).join('\n');
      assert.ok(!seen.includes(PASSWORD), 'Password in the console or a response');
      assert.deepEqual(tokensIn(seen, gateway), [], 'Token in the console or a response');
      assert.deepEqual(problems, []);
    } finally {
      await context.close();
    }
  });
  const posts = () =>
    requests
      .filter((request) => request.method() === 'POST')
      .map((request) => new URL(request.url()).pathname);
  return { page, context, origin, posts, gateway, member };
}

const authCookies = async ({ context, origin }) =>
  (await context.cookies(origin)).filter(
    ({ name, value }) => AUTH_NAMES.includes(name) && value !== '',
  );

async function expectNoTrace({ page, gateway }) {
  const seen = await page.evaluate(() =>
    JSON.stringify([
      location.href,
      document.referrer,
      history.state,
      Object.entries(localStorage),
      Object.entries(sessionStorage),
      document.cookie,
      window.navigation?.entries().map((entry) => [entry.url, entry.getState()]) ?? [],
      [...document.querySelectorAll('input')].map((input) => input.value),
      document.documentElement.outerHTML,
    ]),
  );
  assert.ok(!seen.includes(PASSWORD), 'Password stayed in the page');
  assert.ok(!seen.includes(GATEWAY_DETAIL), 'Upstream detail in the page');
  assert.deepEqual(tokensIn(seen, gateway), [], 'Token in the page');
}

/** 모바일 · 데스크톱 너비에서 가로로 넘치지 않는지 보고, SHOTS_DIR 이 있으면 화면을 남긴다 */
async function inspect(page, name) {
  for (const [label, size] of [
    ['pc', DESKTOP],
    ['mobile', MOBILE],
  ]) {
    await page.setViewportSize(size);
    const overflow = await page.evaluate(() => {
      const { scrollWidth, clientWidth } = document.documentElement;
      const dialog = document.querySelector('dialog[role="alertdialog"][open]');
      return [scrollWidth - clientWidth, dialog ? dialog.scrollWidth - dialog.clientWidth : 0];
    });
    assert.deepEqual(overflow, [0, 0], name + ' ' + label + ' overflows');
    if (process.env.SHOTS_DIR) {
      await page.screenshot({
        path: join(process.env.SHOTS_DIR, name + '-' + label + '.png'),
        fullPage: !name.endsWith('confirm'),
      });
    }
  }
}

/** Tab 만으로 이름이 같은 요소까지 간다 */
async function tabTo(page, locator) {
  for (let step = 0; step < 60; step += 1) {
    if (await locator.evaluate((node) => node === document.activeElement)) return;
    await page.keyboard.press('Tab');
  }
  assert.fail('Keyboard focus did not reach ' + locator);
}

async function openFlow({ page }, labels) {
  await button(main(page), labels.check).click();
  await button(main(page), labels.start).click();
  await button(main(page), labels.submit).waitFor();
}

/** 본인 확인을 적고 마지막 확인까지 간다 */
async function ask({ page, member }, labels, password = PASSWORD) {
  if (member.passwordEnabled) {
    await main(page).getByLabel(labels.currentPassword, { exact: true }).fill(password);
  }
  await button(main(page), labels.submit).click();
  await heading(page, labels.confirmTitle).waitFor();
  const dialog = page.getByRole('alertdialog');
  assert.ok(await text(dialog, labels.target + member.email).isVisible());
  await delay(CONFIRM_GUARD_MS);
}

async function confirm({ page }, labels) {
  const [response] = await Promise.all([
    page.waitForResponse(
      (item) =>
        new URL(item.url()).pathname === WITHDRAWAL_API && item.request().method() === 'POST',
    ),
    button(page.getByRole('alertdialog'), labels.confirmSubmit).click(),
  ]);
  return response.status();
}

/** 완료 화면: 쿠키 없음, 머리말은 로그아웃 상태, 초점은 제목 */
async function expectComplete(session, labels) {
  const { page, origin } = session;
  await page.waitForURL(origin + labels.prefix + COMPLETE);
  await heading(page, labels.doneTitle).waitFor();
  assert.equal(await focusedText(page), labels.doneTitle);
  const banner = page.getByRole('banner');
  await banner.getByRole('link', { name: labels.login, exact: true }).first().waitFor();
  assert.equal(await banner.getByRole('link', { name: labels.account, exact: true }).count(), 0);
  assert.deepEqual(await authCookies(session), []);
  assert.equal(await page.locator('meta[name="robots"]').getAttribute('content'), 'noindex');
  await expectNoTrace(session);
}

/** 뒤로 가도 회원 화면이 되살아나지 않는다 */
async function expectNoMemberPageOnBack(session, labels) {
  const { page, origin, member } = session;
  await page.goBack();
  await page.waitForURL((url) => url.pathname === labels.prefix + '/login');
  assert.ok(!(await page.content()).includes(member.email));
  assert.deepEqual(await authCookies(session), []);
  await page.goto(origin + labels.prefix + COMPLETE);
  // 새로 연 문서에는 방금 탈퇴했다는 표시가 없다
  await heading(page, labels.neutralTitle).waitFor();
  assert.equal(await heading(page, labels.doneTitle).count(), 0);
}

async function expectUnknown(session, labels, shot) {
  const { page, origin, posts } = session;
  await heading(page, labels.unknownTitle).waitFor();
  assert.equal(await focusedText(page), labels.unknownTitle);
  assert.equal(await heading(page, labels.doneTitle).count(), 0);
  assert.deepEqual(posts(), [WITHDRAWAL_API]);
  await expectNoTrace(session);
  if (shot) await inspect(page, shot);
  await button(main(page), labels.checkAgain).click();
  await page.waitForURL(origin + labels.prefix + LOGIN);
  assert.deepEqual(posts(), [WITHDRAWAL_API, LOGOUT_API]);
  assert.deepEqual(await authCookies(session), []);
}

async function signIn({ page, member }, labels) {
  await main(page).getByLabel(labels.email, { exact: true }).fill(member.email);
  await main(page).getByLabel(labels.password, { exact: true }).fill(PASSWORD);
  await button(main(page), labels.login).click();
}

/** 마지막 확인까지 연 뒤 쿠키만 다른 회원의 것으로 바뀐다. 다른 탭의 알림은 오지 않는다 */
async function expectOtherMemberKept(session, labels, access) {
  const { page, context, origin, gateway, member } = session;
  const other = gateway.addMember({ passwordEnabled: false, providers: ['kakao'] });
  await openFlow(session, labels);
  await ask(session, labels);
  await setAuthCookies(context, origin, gateway.signIn(other), access);
  assert.equal(await confirm(session, labels), 409);
  await text(page.getByRole('alert'), labels.sessionChanged).waitFor();
  assert.equal(gateway.withdrawals(member) + gateway.withdrawals(other), 0);
  assert.ok(!member.withdrawn && !other.withdrawn);
  // 새로 로그인한 계정의 로그인은 그대로다
  assert.equal((await authCookies(session)).length, 2);
  await expectNoTrace(session);
  await openFlow(session, labels);
  assert.ok(await text(main(page), labels.target + other.email).isVisible());
}

/** 앱 안에서 회원 정보로 옮겨 탈퇴를 보낸 뒤, 답이 오기 전에 뒤로 간다. 돌려준 함수를 부르면 답한다 */
async function leaveWhileSending(session, labels) {
  const { page, member } = session;
  const release = Promise.withResolvers();
  member.hold = release.promise;
  await main(page).getByRole('link', { name: labels.profile }).click();
  await page.waitForURL('**' + PAGE);
  await openFlow(session, labels);
  await ask(session, labels);
  const dialog = page.getByRole('alertdialog');
  await button(dialog, labels.confirmSubmit).click();
  await text(dialog, labels.submitting).waitFor();
  await page.goBack();
  await page.waitForURL((url) => url.pathname === labels.prefix + '/mypage');
  await dialog.waitFor({ state: 'hidden' });
  return release.resolve;
}

const scenarios = {
  '키보드만으로 비밀번호 계정 탈퇴를 끝낸다': {
    member: { providers: ['kakao'] },
    start: '/mypage',
    async run(session, labels, locale) {
      const { page, posts, member } = session;
      // 앱 안에서 옮겨 와 라우터 캐시에 회원 화면이 있는 채로 탈퇴한다
      await main(page).getByRole('link', { name: labels.profile }).click();
      await page.waitForURL('**' + PAGE);
      await tabTo(page, button(main(page), labels.check));
      await page.keyboard.press('Enter');
      await text(page, labels.eligible).waitFor();
      await tabTo(page, button(main(page), labels.start));
      await inspect(page, locale + '-1-eligible');
      await page.keyboard.press('Enter');
      const field = main(page).getByLabel(labels.currentPassword, { exact: true });
      await field.waitFor();
      assert.equal(await focusedText(page), labels.title);
      assert.ok(await text(page, labels.providerWarning).isVisible());
      assert.ok(await text(main(page), labels.target + member.email).isVisible());
      const reset = main(page).getByRole('link', { name: labels.reset, exact: true });
      assert.equal(await reset.getAttribute('href'), labels.prefix + '/password-reset/request');
      await inspect(page, locale + '-2-form');
      await tabTo(page, field);
      await page.keyboard.type(PASSWORD);
      await page.keyboard.press('Enter');
      const dialog = page.getByRole('alertdialog', { name: labels.confirmTitle, exact: true });
      await dialog.waitFor();
      assert.equal(await focusedText(page), labels.cancel);
      await inspect(page, locale + '-3-confirm');

      // ESC 로 취소하면 비밀번호를 비우고 칸으로 돌아간다
      await page.keyboard.press('Escape');
      await dialog.waitFor({ state: 'hidden' });
      assert.equal(await field.evaluate((node) => node === document.activeElement), true);
      assert.equal(await field.inputValue(), '');
      assert.deepEqual(posts(), []);

      await page.keyboard.type(PASSWORD);
      await page.keyboard.press('Enter');
      await dialog.waitFor();
      await tabTo(page, button(dialog, labels.confirmSubmit));
      await page.keyboard.press('Enter');
      await expectComplete(session, labels);
      // 상담 위젯이 세션 변경을 받아 다시 그린 뒤에도 남는다
      await page.waitForLoadState('networkidle');
      assert.ok(await heading(page, labels.doneTitle).isVisible());
      await inspect(page, locale + '-4-complete');
      assert.ok(member.withdrawn);
      assert.deepEqual(posts(), [WITHDRAWAL_API]);
      await expectNoMemberPageOnBack(session, labels);
      await inspect(page, locale + '-5-neutral');
    },
  },

  '간편 로그인 전용 계정은 비밀번호 없이 탈퇴하고, 문서째 옮겨 온 화면도 되살아나지 않는다': {
    member: { passwordEnabled: false, providers: ['kakao'] },
    start: '/mypage',
    async run(session, labels, locale) {
      const { page, origin, member } = session;
      await page.goto(origin + labels.prefix + PAGE);
      await openFlow(session, labels);
      assert.equal(await main(page).locator('input[type="password"]').count(), 0);
      assert.ok(await text(page, labels.recentLogin).isVisible());
      await inspect(page, locale + '-social-form');
      await ask(session, labels);
      assert.equal(await confirm(session, labels), 200);
      await expectComplete(session, labels);
      assert.ok(member.withdrawn);
      await expectNoMemberPageOnBack(session, labels);
    },
  },

  'access 가 끊겼으면 새 refresh 로 한 번 탈퇴한다': {
    member: { passwordEnabled: false, providers: ['naver'] },
    async run(session, labels) {
      const { gateway, member } = session;
      await openFlow(session, labels);
      gateway.expireAccess(member);
      await ask(session, labels);
      assert.equal(await confirm(session, labels), 200);
      await expectComplete(session, labels);
    },
  },

  '탈퇴 실행이 꺼져 있으면(칸 없음) 지금 화면 그대로다': {
    member: { enabled: undefined },
    async run({ page }, labels, locale) {
      await button(main(page), labels.check).click();
      await text(page, labels.eligible).waitFor();
      assert.equal(await button(page, labels.start).count(), 0);
      await inspect(page, locale + '-not-enabled');
    },
  },

  '두 번 눌러도 요청은 한 번이고, 보내는 동안 닫히지 않는다': {
    member: {},
    async run(session, labels, locale) {
      const { page, posts, member } = session;
      const release = Promise.withResolvers();
      member.hold = release.promise;
      await openFlow(session, labels);
      await ask(session, labels);
      const dialog = page.getByRole('alertdialog');
      await button(dialog, labels.confirmSubmit).dblclick();
      await text(dialog, labels.submitting).waitFor();
      for (let press = 0; press < 3; press += 1) await page.keyboard.press('Escape');
      // aria-disabled 라 playwright 가 누를 수 있을 때까지 기다린다 — 그대로 누른다
      await button(dialog, labels.cancel).click({ force: true });
      assert.ok(await dialog.isVisible());
      await expectNoTrace(session);
      await inspect(page, locale + '-pending-confirm');
      assert.deepEqual(posts(), [WITHDRAWAL_API]);
      release.resolve();
      await expectComplete(session, labels);
      assert.deepEqual(posts(), [WITHDRAWAL_API]);
    },
  },

  '비밀번호가 다르면 칸에 알리고 로그인은 그대로다': {
    member: {},
    async run(session, labels, locale) {
      const { page, member } = session;
      await openFlow(session, labels);
      const before = await authCookies(session);
      // 틀린 비밀번호도 남지 않는지 보려고 시험 비밀번호를 앞에 둔다
      await ask(session, labels, PASSWORD + 'x');
      assert.equal(await confirm(session, labels), 400);
      await text(page.getByRole('alert'), labels.wrongPassword).waitFor();
      const field = main(page).getByLabel(labels.currentPassword, { exact: true });
      assert.equal(await field.evaluate((node) => node === document.activeElement), true);
      assert.deepEqual(await authCookies(session), before);
      assert.ok(!member.withdrawn);
      await expectNoTrace(session);
      await inspect(page, locale + '-wrong-password');
    },
  },

  '최근 로그인이 아니면 로그아웃하고 로그인 화면으로 보낸다': {
    member: { passwordEnabled: false, providers: ['kakao'], recent: false },
    async run(session, labels, locale) {
      const { page, origin, member } = session;
      await openFlow(session, labels);
      await ask(session, labels);
      assert.equal(await confirm(session, labels), 400);
      await heading(page, labels.reloginTitle).waitFor();
      assert.equal(await focusedText(page), labels.reloginTitle);
      await inspect(page, locale + '-relogin');
      await button(main(page), labels.reloginSubmit).click();
      await page.waitForURL(origin + labels.prefix + LOGIN);
      assert.deepEqual(await authCookies(session), []);
      assert.ok(!member.withdrawn);
    },
  },

  '그 사이 막는 사유가 생기면 사유를 보인다': {
    member: { failure: [409, 'AUTH_072'] },
    async run(session, labels, locale) {
      const { page, member } = session;
      await openFlow(session, labels);
      member.blockers = [
        {
          reason: { code: 'ORDER_IN_PROGRESS', name: GATEWAY_DETAIL, description: GATEWAY_DETAIL },
          count: 2,
        },
      ];
      await ask(session, labels);
      assert.equal(await confirm(session, labels), 409);
      await text(page, labels.blocker).waitFor();
      assert.equal(await focusedText(page), labels.blocked);
      assert.equal(await button(page, labels.start).count(), 0);
      await expectNoTrace(session);
      await inspect(page, locale + '-blocked');
    },
  },

  '그 사이 기능이 꺼지면 알리고 단계를 닫는다': {
    member: { failure: [503, 'AUTH_071'] },
    async run(session, labels, locale) {
      const { page } = session;
      await openFlow(session, labels);
      await ask(session, labels);
      assert.equal(await confirm(session, labels), 503);
      await text(page.getByRole('alert'), labels.disabled).waitFor();
      assert.equal(await main(page).locator('input[type="password"]').count(), 0);
      await inspect(page, locale + '-disabled');
    },
  },

  '탈퇴됐지만 응답을 못 받으면 결과를 모른다고 하고, 다시 로그인되지 않는다': {
    member: { failure: 'drop' },
    async run(session, labels, locale) {
      const { page, origin, member } = session;
      await openFlow(session, labels);
      await ask(session, labels);
      assert.equal(await confirm(session, labels), 503);
      await expectUnknown(session, labels, locale + '-unknown');
      assert.ok(member.withdrawn);
      await signIn(session, labels);
      await main(page).getByRole('alert').first().waitFor();
      assert.equal(page.url(), origin + labels.prefix + LOGIN);
    },
  },

  '커밋 결과를 모르는 500 뒤에 다시 로그인하면 회원 정보로 돌아온다': {
    member: { failure: [500, 'AUTH_075'] },
    async run(session, labels) {
      const { page } = session;
      await openFlow(session, labels);
      await ask(session, labels);
      assert.equal(await confirm(session, labels), 500);
      await expectUnknown(session, labels);
      await signIn(session, labels);
      await page.waitForURL((url) => url.pathname === labels.prefix + PAGE && url.search === '');
      await button(main(page), labels.check).waitFor();
    },
  },

  '다른 탭에서 다른 계정으로 로그인하면 탈퇴 단계를 닫는다': {
    member: {},
    async run(session, labels, locale) {
      const { page, context, origin, gateway, member } = session;
      const other = gateway.addMember();
      await openFlow(session, labels);
      await ask(session, labels);

      const otherTab = await context.newPage();
      await otherTab.goto(origin + labels.prefix + '/login');
      await signIn({ page: otherTab, member: other }, labels);
      await otherTab.waitForURL((url) => !url.pathname.endsWith('/login'));

      await text(page.getByRole('alert'), labels.sessionChanged).waitFor();
      assert.equal(await focusedText(page), labels.sessionChanged);
      assert.equal(await page.getByRole('alertdialog').count(), 0);
      assert.equal(await button(page, labels.start).count(), 0);
      await expectNoTrace(session);
      await inspect(page, locale + '-session-changed');

      // 다시 열면 지금 로그인한 계정을 보인다
      await openFlow(session, labels);
      assert.ok(await text(main(page), labels.target + other.email).isVisible());
      assert.equal(gateway.withdrawals(member) + gateway.withdrawals(other), 0);
    },
  },

  '알림 없이 간편 로그인 전용 계정으로 바뀌었으면 게이트웨이에 탈퇴를 보내지 않는다': {
    member: {},
    run: (session, labels) => expectOtherMemberKept(session, labels, true),
  },

  '알림 없이 바뀐 계정의 refresh 만 남았어도 재발급 뒤 탈퇴를 보내지 않는다': {
    member: { passwordEnabled: false, providers: ['kakao'] },
    run: (session, labels) => expectOtherMemberKept(session, labels, false),
  },

  '보내는 중 뒤로 가도 결과를 모르면 알린다': {
    member: { failure: 'drop' },
    start: '/mypage',
    async run(session, labels, locale) {
      const { page, origin, member } = session;
      const settle = await leaveWhileSending(session, labels);
      settle();
      await page.waitForURL(origin + labels.prefix + COMPLETE);
      await heading(page, labels.neutralTitle).waitFor();
      await expectUnknown(session, labels, locale + '-unknown-after-leaving');
      assert.ok(member.withdrawn);
    },
  },

  '보내는 중 뒤로 가도 탈퇴되면 완료를 알리고, 떠났다 돌아오면 중립 안내다': {
    member: {},
    start: '/mypage',
    async run(session, labels) {
      const { page, origin } = session;
      const settle = await leaveWhileSending(session, labels);
      settle();
      await expectComplete(session, labels);
      await main(page).getByRole('link', { name: labels.home, exact: true }).click();
      await page.waitForURL((url) => url.pathname === (labels.prefix || '/'));
      await page.goBack();
      await page.waitForURL(origin + labels.prefix + COMPLETE);
      await heading(page, labels.neutralTitle).waitFor();
      assert.equal(await heading(page, labels.doneTitle).count(), 0);
    },
  },

  '다른 기기에서 끊긴 로그인(401)은 탈퇴 성공으로 보이지 않는다': {
    member: {},
    async run(session, labels) {
      await openFlow(session, labels);
      await ask(session, labels);
      session.gateway.revoke(session.member);
      assert.equal(await confirm(session, labels), 401);
      await expectUnknown(session, labels);
    },
  },
};

test('member withdrawal in a real browser', { timeout: 180_000 }, async (t) => {
  const gateway = await startWithdrawalGateway();
  t.after(() => gateway.close());
  const storefront = await startStorefront(t, gateway.origin);
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    // 뒤로 가기가 실제 브라우저처럼 bfcache 를 쓰게 한다
    ignoreDefaultArgs: ['--disable-back-forward-cache'],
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
      for (const [name, { member: values, start = PAGE, run }] of Object.entries(scenarios)) {
        running.push(
          group.test(locale + ' ' + name, async (subtest) => {
            const member = gateway.addMember(values);
            const session = await openBrowser(subtest, { browser, storefront, gateway }, member);
            await session.page.goto(storefront.origin + labels.prefix + start);
            await run(session, labels, locale);
          }),
        );
      }
    }
    await Promise.all(running);
  });

  assert.deepEqual(gateway.problems, []);
  for (const call of gateway.received) {
    assert.ok(!(call.url + call.headers).includes(PASSWORD), 'Password reached a URL or header');
    if (![WITHDRAWAL_API, LOGIN_API].includes(call.url)) assert.ok(!call.body.includes(PASSWORD));
  }
  assert.ok(!storefront.log.text.includes(PASSWORD), 'Password in the server log');
  assert.deepEqual(tokensIn(storefront.log.text, gateway), [], 'Token in the server log');
});
