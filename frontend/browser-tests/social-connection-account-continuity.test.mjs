// Build the storefront first in frontend/ with dependencies installed, then run:
// NODE_PATH=/path/to/node_modules CHROMIUM_PATH=/usr/bin/chromium node --test browser-tests/social-connection-account-continuity.test.mjs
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
import { isDeepStrictEqual } from 'node:util';
import {
  CUSTOMER,
  EMAIL_LOGIN_API,
  GATEWAY_DETAIL,
  LINKS_API,
  LOGOUT_API,
  PASSWORD,
  PROFILE_API,
  PROVIDER_ORIGIN,
  startSocialConnectionGateway,
} from './fixtures/social-connection-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const PROFILE_PAGE = '/mypage/profile';
const LINKS_PAGE = '/mypage/social';
const AUTH_NAMES = ['cf_at', 'cf_rt'];
const button = (scope, name) => scope.getByRole('button', { name, exact: true });
const link = (scope, name) => scope.getByRole('link', { name, exact: true });
const text = (scope, value) => scope.getByText(value, { exact: true });
const oauthApi = (provider, action) => '/api/v1/auth/oauth/' + provider + '/' + action;
const linkApi = (provider) => LINKS_API + '/' + provider;
const callbackPath = (provider) => '/login/oauth/' + provider;

const copy = {
  kakao: {
    prefix: '',
    lang: 'ko',
    names: { kakao: '카카오', naver: '네이버' },
    email: '이메일',
    password: '비밀번호',
    login: '로그인',
    menu: '전체 메뉴 열기',
    logout: '로그아웃',
    profileName: '이름',
    linked: '연결됨',
    notLinked: '연결 안 됨',
    link: '카카오 연결하기',
    currentPassword: '현재 비밀번호',
    confirmLink: '확인하고 연결',
    done: '카카오 계정을 연결했습니다. 이제 카카오 로그인으로도 이 계정을 이용할 수 있습니다.',
    socialLogin: '카카오로 계속하기',
    conflict:
      '이 간편 로그인 계정은 다른 회원에 연결되어 있거나, 이 계정에 이미 다른 계정이 연결되어 있어 연결할 수 없습니다.',
    cancel: '연결을 취소했습니다.',
    backToLink: '간편 로그인 연결로 돌아가기',
    loginInvalid: '로그인 요청을 확인하지 못했습니다. 처음부터 다시 시도해 주세요.',
  },
  naver: {
    prefix: '/en',
    lang: 'en',
    names: { kakao: 'Kakao', naver: 'Naver' },
    email: 'Email',
    password: 'Password',
    login: 'Sign in',
    menu: 'Open menu',
    logout: 'Sign out',
    profileName: 'Name',
    linked: 'Linked',
    notLinked: 'Not linked',
    link: 'Link Naver',
    currentPassword: 'Current password',
    confirmLink: 'Confirm and link',
    done: 'Your Naver account is linked. You can now sign in to this account with Naver.',
    socialLogin: 'Continue with Naver',
    loginInvalid: 'We could not verify this sign-in request. Please start again.',
    loginFailed: 'We could not sign you in. Please start again.',
  },
};

async function startStorefront(t, gatewayOrigin) {
  const runtime = await mkdtemp(join(tmpdir(), 'cf-social-continuity-'));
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

  // A standalone server treats PORT=0 as its default port.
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
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  closed = once(child, 'close');
  void closed.catch(() => {});
  const ready = Promise.withResolvers();
  let startup = '';
  const onData = (chunk) => {
    startup = (startup + chunk).slice(-1024);
    if (startup.includes('Ready in')) ready.resolve();
  };
  child.stdout.on('data', onData);
  child.stderr.resume();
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
  child.stdout.off('data', onData);
  child.stdout.resume();
  return origin;
}

const FAKE_PROVIDER_LINKS = {
  customer: 'Continue with the fixture identity',
  other: 'Continue with the other fixture identity',
  cancel: 'Cancel at the fixture provider',
  unavailable: 'Use the unavailable fixture identity',
};

function isCallbackPost(path) {
  return /^\/api\/v1\/(?:auth\/oauth\/(?:kakao|naver)\/login|members\/me\/social-accounts\/(?:kakao|naver))$/.test(
    path,
  );
}

async function openBrowserFlow(t, browser, origin, gateway) {
  const context = await browser.newContext({ serviceWorkers: 'block' });
  const page = await context.newPage();
  page.setDefaultTimeout(10_000);
  const trace = { page, providerVisits: [], documents: [], posts: [], unexpected: [] };
  t.after(async () => {
    await context.close();
    assert.deepEqual(trace.unexpected, []);
  });

  await context.route('**/*', async (route) => {
    const request = route.request();
    const url = new URL(request.url());
    const method = request.method();
    if (url.origin === origin) {
      if (method === 'POST' && isCallbackPost(url.pathname)) {
        // Observe the callback before continuing its real same-origin BFF request.
        const cleaned = await page.evaluate(
          () =>
            location.search === '' &&
            ['cf-social-link', 'cf-social-login'].every(
              (key) => sessionStorage.getItem(key) === null,
            ),
        );
        trace.posts.push({ path: url.pathname, cleaned });
      }
      if (
        ['GET', 'HEAD'].includes(method) ||
        (method === 'POST' &&
          (url.pathname === EMAIL_LOGIN_API ||
            url.pathname === LOGOUT_API ||
            isCallbackPost(url.pathname) ||
            /^\/api\/v1\/members\/me\/social-accounts\/(?:kakao|naver)\/authorize-url$/.test(
              url.pathname,
            )))
      ) {
        return route.continue();
      }
      trace.unexpected.push(method + ' ' + url.pathname);
      return route.abort();
    }
    if (
      url.origin === PROVIDER_ORIGIN &&
      method === 'GET' &&
      request.isNavigationRequest() &&
      request.frame() === page.mainFrame()
    ) {
      try {
        const callbacks = gateway.providerCallbacks(url, origin);
        trace.providerVisits.push(callbacks);
        const choices = Object.entries(callbacks)
          .map(
            ([choice, target]) =>
              '<p><a href="' +
              target.replaceAll('&', '&amp;') +
              '">' +
              FAKE_PROVIDER_LINKS[choice] +
              '</a></p>',
          )
          .join('');
        return route.fulfill({
          contentType: 'text/html',
          body:
            '<!doctype html><title>Fixture authorization</title><h1>Fixture authorization</h1>' +
            choices,
        });
      } catch {
        trace.unexpected.push('Invalid synthetic provider authorization');
        return route.abort();
      }
    }
    if (url.origin === gateway.origin) trace.unexpected.push('Browser reached for the gateway');
    else if (request.isNavigationRequest()) trace.unexpected.push(method + ' ' + url.origin);
    return route.abort();
  });
  await context.routeWebSocket('**/*', (route) => route.close());

  page.on('response', (response) => {
    const url = new URL(response.url());
    if (
      url.origin === origin &&
      /^\/(?:en\/)?login\/oauth\/(?:kakao|naver)$/.test(url.pathname) &&
      response.request().resourceType() === 'document'
    ) {
      trace.documents.push({ path: url.pathname, response });
    }
  });
  return trace;
}

async function expectApi(page, origin, method, path, status, action) {
  const [response] = await Promise.all([
    page.waitForResponse(
      (item) => item.url() === origin + path && item.request().method() === method,
    ),
    action(),
  ]);
  assert.equal(response.status(), status, method + ' ' + path);
  assert.ok(
    (await response.request().headerValue('authorization')) === null,
    'Browser request sent authorization',
  );
  return response;
}

async function authCookies(page, origin) {
  return (await page.context().cookies(origin))
    .filter(({ name }) => AUTH_NAMES.includes(name))
    .sort((first, second) => first.name.localeCompare(second.name));
}

async function expectSession(page, origin) {
  const cookies = await authCookies(page, origin);
  assert.deepEqual(
    cookies.map(({ name }) => name),
    AUTH_NAMES,
  );
  assert.ok(
    cookies.every(
      ({ httpOnly, secure, sameSite, path }) =>
        httpOnly && secure && sameSite === 'Lax' && path === '/',
    ),
    'Session cookies must retain their security attributes',
  );
  assert.equal(await page.evaluate(() => /(?:^|;\s*)cf_(?:at|rt)=/.test(document.cookie)), false);
  return cookies;
}

async function expectProtectedLogin(page, origin, labels, path) {
  await page.goto(origin + labels.prefix + path);
  await page.waitForURL(origin + labels.prefix + '/login?next=' + encodeURIComponent(path));
  await page.getByRole('heading', { name: labels.login, exact: true }).waitFor();
  assert.equal((await authCookies(page, origin)).length, 0);
}

async function expectProfile(page, origin, labels, action) {
  const response = await expectApi(page, origin, 'GET', PROFILE_API, 200, action);
  const profile = (await response.json()).dataBody;
  assert.ok(
    profile?.memberId === CUSTOMER.memberId && profile?.email === CUSTOMER.email,
    'Profile came from the original fixture member',
  );
  const textbox = page.getByRole('main').getByLabel(labels.profileName, { exact: true });
  assert.equal(await textbox.inputValue(), CUSTOMER.name);
  assert.equal(await page.locator('html').getAttribute('lang'), labels.lang);
}

async function signInWithEmail(page, origin, labels) {
  await expectProtectedLogin(page, origin, labels, PROFILE_PAGE);
  const main = page.getByRole('main');
  await main.getByLabel(labels.email, { exact: true }).fill(CUSTOMER.email);
  await main.getByLabel(labels.password, { exact: true }).fill(PASSWORD);
  await expectProfile(page, origin, labels, async () => {
    const response = await expectApi(page, origin, 'POST', EMAIL_LOGIN_API, 200, () =>
      button(main, labels.login).click(),
    );
    assert.ok((await response.json()).dataBody === null, 'Email sign-in response exposed data');
  });
  return expectSession(page, origin);
}

async function expectProviderList(page, origin, labels, expected, action) {
  const response = await expectApi(page, origin, 'GET', LINKS_API, 200, action);
  assert.ok(
    isDeepStrictEqual((await response.json()).dataBody, {
      passwordEnabled: true,
      providers: expected,
    }),
  );
  for (const [provider, name] of Object.entries(labels.names)) {
    const main = page.getByRole('main');
    const row = main.getByRole('listitem').filter({ has: text(page, name) });
    await text(row, expected.includes(provider) ? labels.linked : labels.notLinked).waitFor();
  }
}

async function beginLink(page, origin, provider, labels) {
  const main = page.getByRole('main');
  await button(main, labels.link).click();
  await main.getByLabel(labels.currentPassword, { exact: true }).fill(PASSWORD);
  const authorize = await expectApi(
    page,
    origin,
    'POST',
    linkApi(provider) + '/authorize-url',
    200,
    () => button(main, labels.confirmLink).click(),
  );
  assert.ok((await authorize.headerValue('set-cookie')) === null);
  await page.getByRole('heading', { name: 'Fixture authorization' }).waitFor();
}

async function beginLogin(page, origin, provider, labels) {
  const authorize = await expectApi(
    page,
    origin,
    'GET',
    oauthApi(provider, 'authorize-url'),
    200,
    () => button(page.getByRole('main'), labels.socialLogin).click(),
  );
  assert.ok((await authorize.headerValue('set-cookie')) === null);
  await page.getByRole('heading', { name: 'Fixture authorization' }).waitFor();
}

async function expectCallbackClean(trace, provider, labels, fromDocument, posts) {
  assert.deepEqual(
    trace.posts,
    posts.map((path) => ({ path, cleaned: true })),
  );
  const documents = trace.documents.slice(fromDocument);
  const initial = callbackPath(provider);
  const localized = labels.prefix + initial;
  assert.deepEqual(
    documents.map(({ path }) => path),
    labels.prefix ? [initial, localized] : [initial],
  );
  for (const { response } of documents) {
    const cache = await response.headerValue('cache-control');
    assert.ok(cache?.split(',').some((directive) => directive.trim() === 'no-store'));
    assert.equal(await response.headerValue('referrer-policy'), 'no-referrer');
  }
  assert.equal(
    await trace.page.evaluate(() =>
      ['cf-social-link', 'cf-social-login'].every((key) => sessionStorage.getItem(key) === null),
    ),
    true,
  );
}

async function chooseProvider(trace, choice) {
  await link(trace.page, FAKE_PROVIDER_LINKS[choice]).click();
}

async function expectSafeAlert(page, message) {
  const main = page.getByRole('main');
  await text(main.getByRole('alert'), message).waitFor();
  assert.ok(
    !(await main.innerText()).includes(GATEWAY_DETAIL),
    'Storefront displayed upstream detail',
  );
  assert.ok(new URL(page.url()).search === '', 'Callback retained query parameters');
}

async function logout(page, origin, labels) {
  await button(page, labels.menu).click();
  const response = await expectApi(page, origin, 'POST', LOGOUT_API, 200, () =>
    button(page, labels.logout).click(),
  );
  assert.ok((await response.json()).dataBody === null);
  await page.waitForURL((url) => url.pathname.replace(/\/$/, '') === labels.prefix);
  assert.equal((await authCookies(page, origin)).length, 0);
}

async function checkContinuity(t, browser, origin, gateway, provider) {
  const labels = copy[provider];
  const trace = await openBrowserFlow(t, browser, origin, gateway);
  const { page } = trace;
  const original = await signInWithEmail(page, origin, labels);

  await expectProviderList(page, origin, labels, [], () =>
    page.goto(origin + labels.prefix + LINKS_PAGE),
  );
  await beginLink(page, origin, provider, labels);
  await expectProviderList(page, origin, labels, [provider], async () => {
    const completion = await expectApi(page, origin, 'POST', linkApi(provider), 200, () =>
      chooseProvider(trace, 'customer'),
    );
    assert.ok(
      (await completion.request().headerValue('referer')) === null,
      'Callback sent a Referer',
    );
    assert.ok((await completion.headerValue('set-cookie')) === null);
    assert.ok(
      isDeepStrictEqual((await completion.json()).dataBody, {
        passwordEnabled: true,
        providers: [provider],
      }),
    );
  });
  await text(page.getByRole('status'), labels.done).waitFor();
  assert.ok(page.url() === origin + labels.prefix + LINKS_PAGE + '?linked=' + provider);
  assert.equal(await button(page.getByRole('main'), labels.link).count(), 0);
  assert.ok(
    isDeepStrictEqual(await expectSession(page, origin), original),
    'Linking changed the session',
  );
  await expectCallbackClean(trace, provider, labels, 0, [linkApi(provider)]);

  await logout(page, origin, labels);
  await expectProtectedLogin(page, origin, labels, PROFILE_PAGE);
  const fromDocument = trace.documents.length;
  await beginLogin(page, origin, provider, labels);
  const login = oauthApi(provider, 'login');
  await expectProfile(page, origin, labels, async () => {
    const completion = await expectApi(page, origin, 'POST', login, 200, () =>
      chooseProvider(trace, 'customer'),
    );
    assert.ok(
      (await completion.request().headerValue('referer')) === null,
      'Callback sent a Referer',
    );
    assert.ok((await completion.json()).dataBody === null, 'Social sign-in response exposed data');
  });
  assert.ok(page.url() === origin + labels.prefix + PROFILE_PAGE);
  const renewed = await expectSession(page, origin);
  assert.ok(
    renewed.every((cookie, index) => cookie.value !== original[index].value),
    'Social sign-in reused an old session',
  );
  await expectCallbackClean(trace, provider, labels, fromDocument, [linkApi(provider), login]);
  await expectProviderList(page, origin, labels, [provider], () =>
    page.goto(origin + labels.prefix + LINKS_PAGE),
  );
  assert.deepEqual(
    gateway.calls.filter(({ kind }) => ['link', 'logout', 'login'].includes(kind)),
    [
      { kind: 'link', status: 200, provider, member: CUSTOMER.memberId },
      { kind: 'logout', status: 200, provider: null, member: CUSTOMER.memberId },
      { kind: 'login', status: 200, provider, member: null },
    ],
  );
  assert.ok(
    gateway.calls
      .filter(({ kind }) => ['profile', 'providers'].includes(kind))
      .every(({ member }) => member === CUSTOMER.memberId),
  );
}

test(
  'linked sign-in returns to the original storefront account',
  { timeout: 120_000 },
  async (t) => {
    const gateway = await startSocialConnectionGateway();
    t.after(() => gateway.close());
    const origin = await startStorefront(t, gateway.origin);
    const browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
      args: [
        '--no-proxy-server',
        '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE localhost, EXCLUDE 127.0.0.1',
      ],
    });
    t.after(() => browser.close());

    for (const provider of ['kakao', 'naver']) {
      await t.test(
        provider + ' links, signs out and signs in to the same member',
        async (subtest) => {
          gateway.reset();
          await checkContinuity(subtest, browser, origin, gateway, provider);
        },
      );
    }

    await t.test(
      'conflict, replay and cancellation keep the existing account unlinked',
      async (subtest) => {
        gateway.reset();
        const provider = 'kakao';
        const labels = copy[provider];
        const trace = await openBrowserFlow(subtest, browser, origin, gateway);
        const { page } = trace;
        const original = await signInWithEmail(page, origin, labels);
        const socialPage = origin + LINKS_PAGE;
        await expectProviderList(page, origin, labels, [], () =>
          page.goto(socialPage + '?linked=kakao'),
        );
        assert.equal(await text(page.getByRole('status'), labels.done).count(), 0);

        await beginLink(page, origin, provider, labels);
        const conflict = await expectApi(page, origin, 'POST', linkApi(provider), 409, () =>
          chooseProvider(trace, 'other'),
        );
        assert.equal((await conflict.json()).dataHeader.resultCode, 'AUTH_057');
        assert.ok(
          (await conflict.request().headerValue('referer')) === null,
          'Callback sent a Referer',
        );
        assert.ok((await conflict.headerValue('set-cookie')) === null);
        await expectSafeAlert(page, labels.conflict);
        await link(page.getByRole('main'), labels.backToLink).waitFor();
        await expectCallbackClean(trace, provider, labels, 0, [linkApi(provider)]);

        await page.reload();
        await expectSafeAlert(page, labels.loginInvalid);
        await page.goto(trace.providerVisits[0].other);
        await expectSafeAlert(page, labels.loginInvalid);
        assert.deepEqual(
          trace.posts.map(({ path }) => path),
          [linkApi(provider)],
        );

        await expectProviderList(page, origin, labels, [], () => page.goto(socialPage));
        await beginLink(page, origin, provider, labels);
        const fromDocument = trace.documents.length;
        await chooseProvider(trace, 'cancel');
        await expectSafeAlert(page, labels.cancel);
        await expectCallbackClean(trace, provider, labels, fromDocument, [linkApi(provider)]);
        await expectProviderList(page, origin, labels, [], () =>
          link(page.getByRole('main'), labels.backToLink).click(),
        );
        assert.equal(await text(page.getByRole('status'), labels.done).count(), 0);
        await expectProfile(page, origin, labels, () => page.goto(origin + PROFILE_PAGE));
        assert.ok(isDeepStrictEqual(await expectSession(page, origin), original));
        assert.deepEqual(
          gateway.calls.filter(({ kind }) => ['link', 'login'].includes(kind)),
          [{ kind: 'link', status: 409, provider, member: CUSTOMER.memberId }],
        );
      },
    );

    await t.test(
      'failed social sign-in stays signed out after callback reload',
      async (subtest) => {
        gateway.reset();
        const provider = 'naver';
        const labels = copy[provider];
        const trace = await openBrowserFlow(subtest, browser, origin, gateway);
        const { page } = trace;
        await expectProtectedLogin(page, origin, labels, PROFILE_PAGE);
        await beginLogin(page, origin, provider, labels);

        const login = oauthApi(provider, 'login');
        const failure = await expectApi(page, origin, 'POST', login, 503, () =>
          chooseProvider(trace, 'unavailable'),
        );
        assert.ok(
          (await failure.request().headerValue('referer')) === null,
          'Callback sent a Referer',
        );
        assert.ok((await failure.headerValue('set-cookie')) === null);
        await expectSafeAlert(page, labels.loginFailed);
        await expectCallbackClean(trace, provider, labels, 0, [login]);

        await page.reload();
        await expectSafeAlert(page, labels.loginInvalid);
        await expectProtectedLogin(page, origin, labels, PROFILE_PAGE);
        assert.deepEqual(
          trace.posts.map(({ path }) => path),
          [login],
        );
        assert.deepEqual(
          gateway.calls.filter(({ kind }) => ['link', 'login', 'profile'].includes(kind)),
          [{ kind: 'login', status: 503, provider, member: null }],
        );
      },
    );
  },
);
