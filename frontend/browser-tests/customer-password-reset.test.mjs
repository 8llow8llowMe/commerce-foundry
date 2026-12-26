// frontend/ 에서 스토어프론트를 먼저 빌드한 뒤 돌린다. 메일은 보내지 않고 가짜 게이트웨이만 쓴다.
// NODE_PATH=/path/to/node_modules CHROMIUM_PATH=/usr/bin/chromium node --test browser-tests/customer-password-reset.test.mjs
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
  ANALYTICS_API,
  EMAIL,
  GATEWAY_DETAIL,
  LOGIN_API,
  NEW_PASSWORD,
  RESET_API,
  startPasswordResetGateway,
} from './fixtures/customer-password-reset-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const RESET_PAGE = '/password-reset';
const REQUEST_PAGE = '/password-reset/request';
const RELINK_LOGIN = '/login?next=%2Fmypage%2Fsocial';
const button = (scope, name) => scope.getByRole('button', { name, exact: true });
const link = (scope, name) => scope.getByRole('link', { name, exact: true });
const text = (scope, value) => scope.getByText(value, { exact: true });
const heading = (page, name) => page.getByRole('heading', { name, exact: true });

const copy = {
  ko: {
    prefix: '',
    email: '이메일',
    loginPassword: '비밀번호',
    login: '로그인',
    forgot: '비밀번호를 잊으셨나요?',
    migrated: '비밀번호 다시 정하기',
    requestSubmit: '재설정 메일 받기',
    sentTitle: '메일을 확인해 주세요',
    sent: '가입된 이메일이면 재설정 메일을 보냈습니다. 메일에 있는 링크를 열어 새 비밀번호를 정해 주세요.',
    requestAgain: '다시 요청하기',
    social: '카카오 · 네이버로 가입했다면 간편 로그인을 이용해 주세요.',
    title: '새 비밀번호 정하기',
    password: '새 비밀번호',
    confirm: '새 비밀번호 확인',
    unlinkNotice:
      '비밀번호를 바꾸면 연결된 카카오 · 네이버 로그인이 모두 해제됩니다. 로그인한 뒤 다시 연결할 수 있습니다.',
    submit: '비밀번호 바꾸기',
    limited: '비밀번호 재설정 요청이 너무 많습니다. 2초 뒤에 다시 시도해 주세요.',
    storeUnavailable:
      '일시적인 문제로 비밀번호를 바꾸지 못했습니다. 잠시 후 다시 시도해 주세요. 계속 안 되면 새 링크를 요청해 주세요.',
    missing: '링크를 확인할 수 없습니다',
    spent: '이 링크는 쓸 수 없습니다',
    unknown: '결과를 확인하지 못했습니다',
    unknownSocial: '간편 로그인 연결도 해제됐을 수 있으니 비밀번호로 먼저 로그인해 주세요.',
    disabled: '지금은 비밀번호를 재설정할 수 없습니다',
    care: '고객센터로 가기',
    requestNew: '재설정 메일 다시 요청하기',
    done: '비밀번호를 바꿨습니다',
    doneLogin: '새 비밀번호로 로그인',
    relink:
      '간편 로그인 연결이 해제됐습니다. 새 비밀번호로 먼저 로그인한 뒤 카카오 · 네이버를 다시 연결해 주세요.',
    relinkSteps: [
      '새 비밀번호로 먼저 로그인합니다.',
      '마이페이지의 간편 로그인 연결에서 카카오 · 네이버를 다시 연결합니다.',
    ],
    relinkWarning:
      '카카오 · 네이버 로그인을 먼저 누르면 별도 계정이 만들어져 이 계정에 다시 연결하지 못할 수 있습니다.',
    loginBeforeLink: '간편 로그인을 연결하려면 먼저 이메일과 비밀번호로 로그인해 주세요.',
    socialButtons: ['카카오로 계속하기', '네이버로 계속하기'],
    consentNotice:
      '기존 회원이면 비밀번호로 먼저 로그인해 주세요. 여기서 동의하면 새 계정이 만들어집니다.',
    signUpNotice:
      '기존 회원이면 비밀번호로 먼저 로그인해 주세요. 연결되지 않은 간편 로그인으로 가입하면 새 계정이 만들어집니다.',
    consentLogin: '비밀번호로 로그인하기',
    consentCancel: '가입하지 않고 돌아가기',
    consentSubmit: '동의하고 계속하기',
    linkLogin: '비밀번호로 로그인하고 연결하기',
    restart: '로그인 화면으로',
  },
  en: {
    prefix: '/en',
    email: 'Email',
    loginPassword: 'Password',
    login: 'Sign in',
    forgot: 'Forgot your password?',
    migrated: 'Set a new password',
    requestSubmit: 'Send reset email',
    sentTitle: 'Check your email',
    sent: 'If this email is registered, we have sent a reset email. Open the link in it to set a new password.',
    requestAgain: 'Request again',
    social: 'If you signed up with Kakao or Naver, please use quick sign-in.',
    title: 'Set a new password',
    password: 'New password',
    confirm: 'Confirm new password',
    unlinkNotice:
      'Changing your password unlinks all linked Kakao and Naver sign-ins. You can link them again after you sign in.',
    submit: 'Change password',
    limited: 'Too many password reset requests. Please try again in 2 sec.',
    storeUnavailable:
      'We could not change your password because of a temporary problem. Please try again in a moment. If it keeps failing, request a new link.',
    missing: 'We could not read your link',
    spent: 'This link cannot be used',
    unknown: 'We could not confirm the result',
    unknownSocial:
      'Your quick sign-ins may also have been unlinked, so please sign in with your password first.',
    disabled: 'Password reset is unavailable right now',
    care: 'Go to customer care',
    requestNew: 'Request a new reset email',
    done: 'Your password has been changed',
    doneLogin: 'Sign in with new password',
    relink:
      'Your quick sign-ins have been unlinked. Please sign in with your new password first, then link Kakao or Naver again.',
    relinkSteps: [
      'First, sign in with your new password.',
      'Then link Kakao or Naver again under Quick sign-in in My account.',
    ],
    relinkWarning:
      'If you use Kakao or Naver sign-in first, a separate account may be created and you may not be able to link it to this account again.',
    loginBeforeLink: 'To link quick sign-in, please sign in with your email and password first.',
    socialButtons: ['Continue with Kakao', 'Continue with Naver'],
    consentNotice:
      'If you already have an account, please sign in with your password first. Agreeing here creates a new account.',
    signUpNotice:
      'If you already have an account, please sign in with your password first. Signing up with a quick sign-in that is not linked creates a new account.',
    consentLogin: 'Sign in with password',
    consentCancel: 'Go back without signing up',
    consentSubmit: 'Agree and continue',
    linkLogin: 'Sign in with password and link',
    restart: 'Back to sign in',
  },
};
const viewIn = { ko: '한국어로 보기', en: 'View this page in English' };

async function startStorefront(t, gatewayOrigin) {
  const runtime = await mkdtemp(join(tmpdir(), 'cf-password-reset-'));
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
      VISIT_ANALYTICS_ENABLED: 'true',
      MIGRATED_MEMBER_NOTICE_ENABLED: 'true',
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

/** 분석에 동의한 브라우저 하나. 보낸 요청 · 콘솔을 모두 모으고 끝날 때 비밀 값이 정해진 본문 밖에 없는지 본다 */
async function openBrowser(t, browser, storefront, gateway, secrets, options = {}) {
  const { origin, log } = storefront;
  const context = await browser.newContext({ serviceWorkers: 'block', ...options });
  await context.addCookies([{ name: 'cf_analytics_consent', value: 'granted-v3', url: origin }]);
  const page = await context.newPage();
  page.setDefaultTimeout(10_000);
  const requests = [];
  const consoleLines = [];
  const pageErrors = [];
  const unexpected = [];
  page.on('console', (message) => consoleLines.push(message.text()));
  page.on('pageerror', (error) => pageErrors.push(String(error)));
  page.on('request', (request) => requests.push(request));
  await context.route('**/*', (route) => {
    if (new URL(route.request().url()).origin === origin) return route.continue();
    unexpected.push(route.request().method() + ' ' + new URL(route.request().url()).origin);
    return route.abort();
  });
  t.after(async () => {
    try {
      const secretIn = (value) => secrets.some((secret) => String(value).includes(secret));
      for (const request of requests) {
        const url = new URL(request.url());
        // 문서 이동의 fragment 는 브라우저가 기록하지만 서버로 보내지 않는다
        assert.ok(!secretIn(url.pathname + url.search), 'Secret in a request URL ' + url.pathname);
        const headers = await request.allHeaders().catch(() => request.headers());
        assert.ok(!secretIn(JSON.stringify(headers)), 'Secret in request headers ' + url.pathname);
        assert.equal(headers.authorization, undefined);
        const allowed =
          request.method() === 'POST' && [RESET_API, LOGIN_API].includes(url.pathname);
        if (!allowed) assert.ok(!secretIn(request.postData() ?? ''), 'Secret in ' + url.pathname);
      }
      for (const call of gateway.received) {
        assert.ok(!secretIn(call.url + call.headers), 'Secret reached the gateway URL or headers');
        if (![RESET_API, LOGIN_API].includes(call.url)) assert.ok(!secretIn(call.body));
      }
      assert.ok(!secretIn(consoleLines.join('\n')), 'Secret in the browser console');
      assert.ok(!secretIn(log.text) && !log.text.includes(EMAIL), 'Secret in the server log');
      assert.deepEqual(pageErrors, []);
      assert.deepEqual(unexpected, []);
    } finally {
      await context.close();
    }
  });
  return { page, requests };
}

/** 주소 · 기록 · 저장소 · 쿠키 · 문서 어디에도 비밀 값이 없다 */
async function expectNoTrace(page, ...secrets) {
  const seen = await page.evaluate(() =>
    JSON.stringify([
      location.href,
      document.URL,
      document.referrer,
      history.state,
      Object.entries(localStorage),
      Object.entries(sessionStorage),
      document.cookie,
      window.navigation?.entries().map((entry) => [entry.url, entry.getState()]) ?? [],
      document.documentElement.outerHTML,
    ]),
  );
  for (const secret of secrets) assert.ok(!seen.includes(secret), 'Secret stayed in the page');
  assert.equal(new URL(page.url()).hash, '');
}

async function shoot(page, name) {
  if (!process.env.SHOTS_DIR) return;
  for (const [label, width, height] of [
    ['mobile', 390, 844],
    ['pc', 1280, 900],
  ]) {
    await page.setViewportSize({ width, height });
    await page.evaluate(() => window.scrollTo(0, 0));
    await page.screenshot({
      path: join(process.env.SHOTS_DIR, name + '-' + label + '.png'),
      fullPage: true,
    });
  }
}

const mailLink = (origin, token) => origin + RESET_PAGE + '#token=' + token;

/** 라우터 상태가 바뀌는 새로 그리기를 일으키고 끝날 때까지 기다린다 */
async function refreshRouter(page) {
  await Promise.all([
    page.waitForResponse((response) => response.request().headers().rsc === '1'),
    page.evaluate(() => window.next.router.refresh()),
  ]);
  await page.waitForLoadState('networkidle');
}

async function openForm(page, labels) {
  await heading(page, labels.title).waitFor();
  await page.getByLabel(labels.password, { exact: true }).waitFor();
}

async function submitPassword(page, labels, password = NEW_PASSWORD) {
  const main = page.getByRole('main');
  await main.getByLabel(labels.password, { exact: true }).fill(password);
  await main.getByLabel(labels.confirm, { exact: true }).fill(password);
  const [response] = await Promise.all([
    page.waitForResponse((item) => new URL(item.url()).pathname === RESET_API),
    button(main, labels.submit).click(),
  ]);
  return response;
}

const resetCalls = (gateway) => gateway.received.filter(({ url }) => url === RESET_API);

test('customer password reset in a real browser', { timeout: 300_000 }, async (t) => {
  const gateway = await startPasswordResetGateway();
  t.after(() => gateway.close());
  const storefront = await startStorefront(t, gateway.origin);
  const { origin } = storefront;
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: [
      '--no-proxy-server',
      '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE localhost, EXCLUDE 127.0.0.1',
    ],
  });
  t.after(() => browser.close());

  for (const locale of ['ko', 'en']) {
    for (const unlinked of [true, false]) {
      await t.test(
        `${locale} 요청 → 메일 링크 → 완료 → 로그인, 소셜 해제 ${unlinked}`,
        async (subtest) => {
          gateway.reset();
          const labels = copy[locale];
          const token = gateway.issueLink({ socialAccountsUnlinked: unlinked });
          const { page } = await openBrowser(subtest, browser, storefront, gateway, [
            token,
            NEW_PASSWORD,
          ]);

          await page.goto(origin + labels.prefix + '/login');
          await link(page.getByRole('main'), labels.migrated).waitFor();
          if (unlinked) await shoot(page, locale + '-login');
          await link(page.getByRole('main'), labels.forgot).click();
          await page.waitForURL(origin + labels.prefix + REQUEST_PAGE);
          await text(page, labels.social).waitFor();
          if (unlinked) await shoot(page, locale + '-request');
          await page.getByLabel(labels.email, { exact: true }).fill(EMAIL);
          await button(page.getByRole('main'), labels.requestSubmit).click();
          await text(page, labels.sent).waitFor();
          await text(page, labels.social).waitFor();
          assert.equal(await heading(page, labels.sentTitle).evaluate(isFocused), true);
          assert.ok(!(await page.locator('body').innerText()).includes(EMAIL));
          await expectNoTrace(page, EMAIL);
          if (unlinked) await shoot(page, locale + '-request-sent');
          await button(page.getByRole('main'), labels.requestAgain).click();
          assert.equal(await page.getByLabel(labels.email, { exact: true }).inputValue(), '');
          assert.equal(
            await page.getByLabel(labels.email, { exact: true }).evaluate(isFocused),
            true,
          );

          // 메일 링크 주소는 기본 언어 하나다 — 영문은 화면 안 버튼으로 넘어간다
          await page.goto(mailLink(origin, token));
          await openForm(page, copy.ko);
          await expectNoTrace(page, token);
          if (locale === 'en') {
            const entries = await page.evaluate(() => history.length);
            await button(page, viewIn.en).click();
            await page.waitForURL(origin + '/en' + RESET_PAGE);
            await openForm(page, labels);
            await expectNoTrace(page, token);
            assert.equal(await page.evaluate(() => history.length), entries);
            assert.equal(await page.locator('html').getAttribute('lang'), 'en');
          }
          // 바꾸기 전에 소셜 해제 안내가 보이고 버튼에 이어져 있다
          await text(page, labels.unlinkNotice).waitFor();
          assert.equal(resetCalls(gateway).length, 0);
          const submit = button(page.getByRole('main'), labels.submit);
          const describedBy = await submit.getAttribute('aria-describedby');
          assert.equal(
            await page.locator(`[id="${describedBy}"]`).innerText(),
            labels.unlinkNotice,
          );
          if (unlinked) await shoot(page, locale + '-form');

          const response = await submitPassword(page, labels);
          assert.equal(response.status(), 200);
          assert.equal(await response.headerValue('cache-control'), 'no-store');
          await heading(page, labels.done).waitFor();
          assert.equal(await heading(page, labels.done).evaluate(isFocused), true);
          const main = page.getByRole('main');
          const next = link(main, labels.doneLogin);
          assert.equal(
            await next.getAttribute('href'),
            labels.prefix + (unlinked ? RELINK_LOGIN : '/login'),
          );
          assert.equal(await main.getByRole('link').count(), 1);
          assert.equal(await main.getByRole('button').count(), 0);
          assert.equal(await text(main, labels.relink).count(), unlinked ? 1 : 0);
          assert.equal(await text(main, labels.relinkWarning).count(), unlinked ? 1 : 0);
          assert.deepEqual(
            await main.getByRole('listitem').allInnerTexts(),
            unlinked ? labels.relinkSteps : [],
          );
          for (const name of labels.socialButtons) {
            assert.equal(await button(main, name).count(), 0);
          }
          await page.waitForLoadState('networkidle');
          await expectNoTrace(page, token, NEW_PASSWORD);
          await shoot(page, locale + (unlinked ? '-done-relink' : '-done'));

          await next.click();
          await page.waitForURL(origin + labels.prefix + (unlinked ? RELINK_LOGIN : '/login'));
          assert.equal(await text(page, labels.loginBeforeLink).count(), unlinked ? 1 : 0);
          // 막 재설정하고 온 고객에게 비밀번호를 다시 정하라고 하지 않는다
          assert.equal(
            await link(page.getByRole('main'), labels.migrated).count(),
            unlinked ? 0 : 1,
          );
          if (unlinked) await shoot(page, locale + '-login-relink');
          // 재설정 화면의 문서에서 이어진 화면도 평소처럼 Referer 를 보낸다(토큰은 없다 — 끝에서 모두 본다)
          const [probe] = await Promise.all([
            page.waitForRequest((request) => request.url().endsWith('/api/health?referer')),
            page.evaluate(() => fetch('/api/health?referer').then(() => null)),
          ]);
          assert.equal((await probe.allHeaders()).referer, page.url());
          await page.getByLabel(labels.email, { exact: true }).fill(EMAIL);
          await page.getByLabel(labels.loginPassword, { exact: true }).fill(NEW_PASSWORD);
          const [login] = await Promise.all([
            page.waitForResponse((item) => new URL(item.url()).pathname === LOGIN_API),
            button(page.getByRole('main'), labels.login).click(),
          ]);
          assert.equal(login.status(), 200);
          await page.waitForURL(
            (url) =>
              url.pathname.replace(/\/$/, '') ===
              labels.prefix + (unlinked ? '/mypage/social' : ''),
          );
          await expectNoTrace(page, token, NEW_PASSWORD);
        },
      );
    }

    await t.test(`${locale} 실패별 화면 — 재사용 · 요청 제한 · 장애 · 꺼짐`, async (subtest) => {
      gateway.reset();
      const labels = copy[locale];
      const token = gateway.issueLink();
      const { page } = await openBrowser(subtest, browser, storefront, gateway, [
        token,
        NEW_PASSWORD,
      ]);
      const open = async () => {
        // 같은 문서에서 hash 만 바꾸지 않고 새로 연다
        await page.goto('about:blank');
        await page.goto(origin + labels.prefix + RESET_PAGE + '#token=' + token);
        await openForm(page, labels);
      };
      const main = page.getByRole('main');
      const expectState = async (title, action) => {
        await heading(page, title).waitFor();
        await link(main, action).waitFor();
        assert.equal(await main.locator('input').count(), 0);
        assert.ok(!(await main.innerText()).includes(GATEWAY_DETAIL));
        await expectNoTrace(page, token, NEW_PASSWORD);
      };

      await page.setViewportSize({ width: 390, height: 480 });
      // 429 는 토큰을 쓰기 전 거절이라 같은 폼에서 다시 보낸다
      await open();
      gateway.failReset([429, null, 'AUTH_067', { 'retry-after': '2' }]);
      const limited = await submitPassword(page, labels);
      assert.equal(limited.status(), 429);
      assert.equal(await limited.headerValue('retry-after'), '2');
      await text(main.getByRole('alert'), labels.limited).waitFor();
      assert.equal(await button(main, labels.submit).isDisabled(), true);
      await shoot(page, locale + '-form-limited');
      await button(main, labels.submit).click({ trial: true });

      gateway.failReset([503, null, 'AUTH_013']);
      await submitPassword(page, labels);
      await text(main.getByRole('alert'), labels.storeUnavailable).waitFor();

      gateway.failReset([503, null, 'AUTH_068']);
      await submitPassword(page, labels);
      await expectState(labels.disabled, labels.care);
      // 결과 제목으로 초점을 옮길 때 붙박이 헤더에 가리지 않는다
      const [title, header] = await Promise.all([
        heading(page, labels.disabled).boundingBox(),
        page.locator('header').first().boundingBox(),
      ]);
      assert.ok(title.y >= header.y + header.height, 'Header covers the focused heading');
      await page.setViewportSize({ width: 1280, height: 720 });
      await shoot(page, locale + '-disabled');

      await open();
      gateway.failReset('drop');
      const dropped = await submitPassword(page, labels);
      assert.equal(dropped.status(), 503);
      await expectState(labels.unknown, labels.requestNew);
      await text(main, labels.unknownSocial).waitFor();
      await shoot(page, locale + '-unknown');

      await open();
      gateway.failReset(null);
      assert.equal((await submitPassword(page, labels)).status(), 200);
      await heading(page, labels.done).waitFor();
      await open();
      assert.equal((await submitPassword(page, labels)).status(), 400);
      await expectState(labels.spent, labels.requestNew);
      await shoot(page, locale + '-spent');

      await page.goto(origin + labels.prefix + RESET_PAGE);
      await expectState(labels.missing, labels.requestNew);
      await shoot(page, locale + '-missing');

      gateway.failRequest([429, null, 'AUTH_067', { 'retry-after': '2' }]);
      await page.goto(origin + labels.prefix + REQUEST_PAGE);
      await page.getByLabel(labels.email, { exact: true }).fill(EMAIL);
      await button(main, labels.requestSubmit).click();
      await text(main.getByRole('alert'), labels.limited).waitFor();
      gateway.failRequest([503, null, 'AUTH_068']);
      await button(main, labels.requestSubmit).click();
      await heading(page, labels.disabled).waitFor();
      await text(page, labels.social).waitFor();
      await link(main, labels.care).waitFor();
    });
  }

  for (const locale of ['ko', 'en']) {
    await t.test(
      `${locale} 해제된 소셜로 먼저 들어온 회원을 비밀번호 로그인으로 안내한다`,
      async (subtest) => {
        gateway.reset();
        const labels = copy[locale];
        const { page } = await openBrowser(subtest, browser, storefront, gateway, []);
        const main = page.getByRole('main');
        const state = 's'.repeat(43);
        const callback = async (code) => {
          gateway.rejectSocial(code);
          await page.goto(origin + labels.prefix + '/login');
          await page.evaluate(
            (flow) => sessionStorage.setItem('cf-social-login', flow),
            JSON.stringify({
              provider: 'kakao',
              state,
              verifier: 'v'.repeat(43),
              returnPath: '/cart',
              localePrefix: labels.prefix,
              agreements: null,
            }),
          );
          await page.goto(
            origin + labels.prefix + '/login/oauth/kakao?code=fixture&state=' + state,
          );
        };

        // 가입 화면의 간편 가입은 동의 화면을 거치지 않는다 — 버튼 위에 같은 안내가 있다
        const top = async (target) => (await target.boundingBox()).y;
        await page.goto(origin + labels.prefix + '/signup');
        const signUpNotice = main.locator('p').filter({ hasText: labels.signUpNotice });
        assert.ok((await top(signUpNotice)) < (await top(button(main, labels.socialButtons[0]))));
        assert.equal(
          await link(signUpNotice, labels.consentLogin).getAttribute('href'),
          labels.prefix + RELINK_LOGIN,
        );
        await shoot(page, locale + '-signup');

        // 신규 가입 동의 화면 — 동의 칸 · 제출 버튼보다 앞에 보인다
        await callback('AUTH_056');
        await button(main, labels.consentSubmit).waitFor();
        const notice = page.locator('form p').filter({ hasText: labels.consentNotice });
        assert.ok((await top(notice)) < (await top(main.getByRole('checkbox').first())));
        assert.equal(
          await link(main, labels.consentLogin).getAttribute('href'),
          labels.prefix + RELINK_LOGIN,
        );
        assert.equal(
          await link(main, labels.consentCancel).getAttribute('href'),
          labels.prefix + '/login?next=%2Fcart',
        );
        await shoot(page, locale + '-social-consent');

        // 같은 이메일의 계정이 있다
        await callback('AUTH_002');
        await main.getByRole('alert').waitFor();
        assert.deepEqual(await main.getByRole('link').allInnerTexts(), [
          labels.linkLogin,
          labels.restart,
        ]);
        assert.equal(
          await link(main, labels.restart).getAttribute('href'),
          labels.prefix + '/login?next=%2Fcart',
        );
        await shoot(page, locale + '-social-conflict');
        await link(main, labels.linkLogin).click();
        await page.waitForURL(origin + labels.prefix + RELINK_LOGIN);
      },
    );
  }

  await t.test('이른 스크립트가 돌지 못해도 라우터가 토큰을 되살리지 않는다', async (subtest) => {
    gateway.reset();
    const token = gateway.issueLink();
    const { page } = await openBrowser(subtest, browser, storefront, gateway, [token]);
    let stripped = false;
    await page.route('**' + RESET_PAGE, async (route) => {
      const response = await route.fetch();
      const body = await response.text();
      const rest = body.replace(/<script>[^<]*__cfResetHash[^<]*<\/script>/, '<script></script>');
      stripped = rest !== body;
      await route.fulfill({ response, body: rest });
    });
    await page.goto(mailLink(origin, token));
    await openForm(page, copy.ko);
    assert.equal(stripped, true);
    await expectNoTrace(page, token);
    await refreshRouter(page);
    await expectNoTrace(page, token);
    assert.equal(await page.evaluate(() => history.state?.__NA), true);
  });

  await t.test('라우터가 주소를 다시 써도 토큰이 되살아나지 않는다', async (subtest) => {
    gateway.reset();
    const labels = copy.ko;
    const first = gateway.issueLink();
    const second = gateway.issueLink();
    const { page, requests } = await openBrowser(subtest, browser, storefront, gateway, [
      first,
      second,
      NEW_PASSWORD,
    ]);
    // 화면이 스크립트로 쓰는 주소를 모두 본다 — 잠깐이라도 토큰을 다시 쓰면 잡힌다
    await page.addInitScript(() => {
      window.__written = [];
      for (const name of ['pushState', 'replaceState']) {
        const original = History.prototype[name];
        History.prototype[name] = function (state, unused, url) {
          window.__written.push(String(url), JSON.stringify(state ?? null));
          return original.call(this, state, unused, url);
        };
      }
    });
    const expectNeverRewritten = async () => {
      const written = await page.evaluate(() => window.__written.join('\n'));
      assert.notEqual(written, '');
      assert.ok(![first, second].some((token) => written.includes(token)), 'Token was rewritten');
    };
    await page.goto(origin + '/login');
    await page.goto(mailLink(origin, first));
    await openForm(page, labels);
    await expectNoTrace(page, first);

    await refreshRouter(page);
    await expectNoTrace(page, first);
    // 새로 그려도 메모리의 토큰은 남아 폼을 그대로 쓴다
    await page.getByLabel(labels.password, { exact: true }).waitFor();
    // 라우터가 다루는 기록 항목이어야 뒤로 가기가 된다
    assert.equal(await page.evaluate(() => history.state?.__NA), true);

    // 열린 탭에서 다른 메일 링크를 열면 문서 이동 없이 hash 만 바뀐다
    const documents = () => requests.filter((request) => request.isNavigationRequest()).length;
    const before = documents();
    await page.evaluate((hash) => {
      location.hash = hash;
    }, 'token=' + second);
    await page.waitForFunction(() => location.hash === '');
    assert.equal(documents(), before);
    await expectNoTrace(page, first, second);
    await refreshRouter(page);
    await expectNoTrace(page, first, second);

    // 앱 안에서 다른 화면으로 갔다가 뒤로 · 앞으로 · 같은 주소로 다시 와도 되살아나지 않는다
    await page.evaluate(() => window.next.router.push('/password-reset/request'));
    await page.waitForURL(origin + REQUEST_PAGE);
    await heading(page, '비밀번호 재설정').waitFor();
    await expectNoTrace(page, first, second);
    await page.goBack();
    await heading(page, labels.missing).waitFor();
    await expectNoTrace(page, first, second);
    await page.goForward();
    await page.waitForURL(origin + REQUEST_PAGE);
    await page.evaluate(() => window.next.router.push('/password-reset'));
    await page.waitForURL(origin + RESET_PAGE);
    await heading(page, labels.missing).waitFor();
    await expectNoTrace(page, first, second);

    await expectNeverRewritten();

    // 새 문서로 떠났다가 뒤로 오기 · 새로 고침
    await page.goto(mailLink(origin, first));
    await page.waitForFunction(() => location.hash === '');
    await openForm(page, labels);
    await page.goto(origin + '/login');
    await page.goBack();
    await heading(page, labels.title).waitFor();
    await page.waitForLoadState('networkidle');
    await expectNoTrace(page, first, second);
    await page.reload();
    await heading(page, labels.missing).waitFor();
    await expectNoTrace(page, first, second);

    await expectNeverRewritten();

    // 잘린 주소는 보내지 않는다. query 로 온 토큰은 읽지 않는다
    await page.goto('about:blank');
    await page.goto(origin + RESET_PAGE + '#token=cut-off');
    await heading(page, labels.missing).waitFor();
    assert.equal(new URL(page.url()).hash, '');
    assert.equal(resetCalls(gateway).length, 0);
  });

  await t.test('기존 세션은 붙이지 않고, 성공할 때만 인증 쿠키를 지운다', async (subtest) => {
    gateway.reset();
    const labels = copy.ko;
    const token = gateway.issueLink();
    const { page } = await openBrowser(subtest, browser, storefront, gateway, [
      token,
      NEW_PASSWORD,
    ]);
    await page
      .context()
      .addCookies(
        ['cf_at', 'cf_rt'].map((name) => ({ name, value: 'stale', url: origin, httpOnly: true })),
      );
    const session = async () =>
      (await page.context().cookies(origin)).filter(({ name }) => /^cf_[ar]t$/.test(name)).length;
    await page.goto(mailLink(origin, token));
    await openForm(page, labels);
    await button(page, '전체 메뉴 열기').click();
    await button(page, '로그아웃').waitFor();
    await button(page, '전체 메뉴 닫기').first().click();

    gateway.failReset([503, null, 'AUTH_013']);
    const failed = await submitPassword(page, labels);
    assert.equal(await failed.headerValue('set-cookie'), null);
    assert.equal(await session(), 2);

    gateway.failReset(null);
    await submitPassword(page, labels);
    await heading(page, labels.done).waitFor();
    assert.equal(await session(), 0);
    await page.waitForLoadState('networkidle');
    // 헤더도 로그아웃된 모습으로 다시 그려졌다
    await button(page, '전체 메뉴 열기').click();
    assert.equal(await button(page, '로그아웃').count(), 0);
    await expectNoTrace(page, token, NEW_PASSWORD);
  });

  await t.test('분석에 동의해도 새 비밀번호 화면은 이벤트를 보내지 않는다', async (subtest) => {
    gateway.reset();
    const token = gateway.issueLink();
    const { page, requests } = await openBrowser(subtest, browser, storefront, gateway, [token]);
    const events = () =>
      requests.filter((request) => new URL(request.url()).pathname === ANALYTICS_API);
    await page.goto(mailLink(origin, token));
    await openForm(page, copy.ko);
    await delay(1_500);
    assert.equal(events().length, 0);

    // 분석이 실제로 켜져 있었는지 — 요청 화면은 OTHER 로 보낸다
    const [event] = await Promise.all([
      page.waitForRequest((request) => new URL(request.url()).pathname === ANALYTICS_API),
      page.goto(origin + REQUEST_PAGE),
    ]);
    assert.equal(event.postDataJSON().page, 'OTHER');
  });
});

function isFocused(element) {
  return document.activeElement === element;
}
