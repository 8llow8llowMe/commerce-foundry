// frontend/ 에서 pnpm build 뒤 실행한다. 테스트 도구는 워크스페이스 밖에 설치한다.
// tools_dir=$(mktemp -d)
// npm install --prefix "$tools_dir" --no-save playwright-core@1.62.1
// NODE_PATH="$tools_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium node --test apps/storefront/src/components/support/support-widget-keyboard.browser.mjs
// 포트 3422를 이미 사용 중이면 CF_SUPPORT_KEYBOARD_PORT 로 다른 로컬 포트를 지정한다.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { basename, resolve } from 'node:path';
import { createInterface } from 'node:readline';
import { after, before, test } from 'node:test';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const loopback = '127.0.0.1';
const storefrontHost = 'localhost';
const port = Number(process.env.CF_SUPPORT_KEYBOARD_PORT ?? 3422);
assert.ok(
  Number.isInteger(port) && port > 0 && port <= 65535,
  'CF_SUPPORT_KEYBOARD_PORT 는 1–65535 사이의 정수여야 합니다.',
);
const origin = `http://${storefrontHost}:${port}`;
const supportPrefix = '/api/v1/support/';
const conversations = supportPrefix + 'conversations';
const faqPath = supportPrefix + 'faqs';
const loginPath = '/api/v1/auth/login';
const logoutPath = '/api/v1/auth/logout';
const guidePath = '/api/v1/store/customer-care-guides';
const ordersPath = '/api/v1/orders';
const detail = conversations + '/223';
const messages = detail + '/messages';
const conversation = { id: '223', status: 'HUMAN_ACTIVE' };
const profile = {
  storeName: 'Synthetic store',
  companyName: 'Synthetic company',
  representativeName: 'Synthetic',
  countryCode: 'KR',
  businessRegistrationNumber: '000-00-00000',
  address: 'Synthetic address',
  customerServiceEmail: 'support@example.test',
};
const cases = {
  ko: {
    prefix: '',
    care: '고객센터',
    entry: '상담으로 문의하기',
    dialog: '고객 상담',
    close: '닫기',
    topic: '사이즈',
    input: '메시지',
    draft: '상품 사이즈를 문의하고 싶어요.',
    send: '보내기',
    submitKey: 'Enter',
    error: '요청을 완료하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    receipt: '메시지가 접수되었습니다.',
    history: '상담 대화',
    faqEmpty: '이 언어로 게시된 자주 묻는 질문이 아직 없습니다.',
    rows: [
      ['CUSTOMER', '나', '합성 문의입니다.'],
      ['AGENT', '상담원', '합성 답변입니다.'],
      ['AI', '자동 답변', '합성 안내입니다.'],
    ],
  },
  en: {
    prefix: '/en',
    care: 'Customer care',
    entry: 'Open customer support',
    dialog: 'Customer support',
    close: 'Close',
    topic: 'Sizing',
    input: 'Message',
    draft: 'I have a question about product sizing.',
    send: 'Send',
    submitKey: 'Space',
    error: 'The request could not be completed. Try again shortly.',
    receipt: 'Your message was received.',
    history: 'Support conversation',
    faqEmpty: 'There are no published FAQs in this language yet.',
    rows: [
      ['CUSTOMER', 'You', 'Synthetic inquiry.'],
      ['AGENT', 'Support agent', 'Synthetic reply.'],
      ['AI', 'Automated reply', 'Synthetic guidance.'],
    ],
  },
};

const quickActionLabels = {
  ko: {
    guide: '교환·반품 안내 보기',
    published: '합성 교환·반품 안내입니다.',
    guideRegion: '교환 및 반품',
    ready: '교환·반품 안내를 불러왔습니다.',
    exchange: '교환/환불',
    exchangeDraft: '교환이나 환불 신청 방법을 알려 주세요.',
    order: '주문',
    orderDraft: '주문에 대해 문의하고 싶어요.',
    ordersEmpty: '아직 주문한 내역이 없습니다.',
    guestEntry: '로그인하고 상담하기',
  },
  en: {
    guide: 'View exchange and return guide',
    published: 'Synthetic exchange and return guide.',
    guideRegion: 'Exchanges and returns',
    ready: 'The exchange and return guide is ready.',
    exchange: 'Exchanges and refunds',
    exchangeDraft: 'How do I request an exchange or refund?',
    order: 'Orders',
    orderDraft: 'I have a question about my order.',
    ordersEmpty: 'You haven’t placed any orders yet.',
    guestEntry: 'Sign in to chat with support',
  },
};

const orderNumber = '4611686018427387904';
const shipmentLabels = {
  ko: {
    topic: '배송',
    historyLink: '주문 내역 보기 (새 탭에서 열림)',
    prefix: '배송 조회 주문번호',
    author: '자동 답변',
    announcement: '새 자동 답변이 도착했습니다.',
    confirmed: '확인된 배송 상태는 배송 중입니다.',
    unavailable: '배송 상태를 확인할 수 없습니다. 마이페이지의 주문 내역을 확인해 주세요.',
    waiting: '상담원 연결을 기다리고 있습니다.',
    requestAgent: '상담원 연결 요청',
    continuation: '이 문의를 계속하고 싶습니다.',
  },
  en: {
    topic: 'Delivery',
    historyLink: 'View order history (opens in a new tab)',
    prefix: 'Track order',
    author: 'Automated reply',
    announcement: 'A new automated reply is available.',
    confirmed: 'The confirmed shipment status is in transit.',
    unavailable: 'We could not confirm the shipment status. Please check your order history.',
    waiting: 'Waiting for a support agent.',
    requestAgent: 'Request an agent',
    continuation: 'I would like to continue this conversation.',
  },
};

const handoffLabels = {
  ko: {
    requesting: '상담원 연결을 요청하고 있습니다.',
    cancelling: '상담원 연결 요청을 취소하고 있습니다.',
    checking: '상담원 연결 요청 상태를 확인하고 있습니다.',
    unavailable: '최신 상담 상태를 확인하지 못했습니다. 대화를 새로고침해 주세요.',
    refresh: '대화 새로고침',
    cancel: '연결 요청 취소',
    connected: '상담원이 연결되었습니다.',
    reply: '새 상담원 답장이 도착했습니다.',
  },
  en: {
    requesting: 'Requesting a support agent.',
    cancelling: 'Cancelling the request for a support agent.',
    checking: 'Checking the status of your agent request.',
    unavailable:
      'We could not check the latest conversation status. Please refresh the conversation.',
    refresh: 'Refresh conversation',
    cancel: 'Cancel agent request',
    connected: 'A support agent has joined.',
    reply: 'A new reply from support is available.',
  },
};

function respond(
  res,
  dataBody,
  status = 200,
  resultCode = status === 503 ? 'GATEWAY_002' : undefined,
) {
  res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  res.end(
    JSON.stringify({
      dataHeader: { success: status < 400, resultCode },
      dataBody,
    }),
  );
}

async function readBody(req) {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  return JSON.parse(Buffer.concat(chunks));
}

const latch = () => ({ arrived: Promise.withResolvers(), release: Promise.withResolvers() });

async function waitForFixture(pending, description) {
  let timeout;
  try {
    await Promise.race([
      pending.promise,
      new Promise((_, reject) => {
        timeout = setTimeout(() => reject(new Error(description)), 10_000);
      }),
    ]);
  } finally {
    clearTimeout(timeout);
  }
}

const members = new Map();
let sessionIsolation;
let quickActions;
let assistanceEntry;
let publicGuide;

function shipmentMessage(seq, authorType, content) {
  return {
    id: String(100 + seq),
    conversationId: conversation.id,
    seq,
    authorType,
    status: 'COMPLETED',
    content,
  };
}

function acceptShipmentMessage(member, content, key) {
  const { labels, outcome } = member.shipment;
  assert.match(key ?? '', /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/i);
  member.keys.push(key);
  if (member.writes.length === 2) {
    assert.equal(member.status, 'WAITING_AGENT');
    assert.equal(content, labels.continuation);
    const message = shipmentMessage(member.history.at(-1).seq + 1, 'CUSTOMER', content);
    member.history.push(message);
    return message;
  }

  assert.deepEqual(member.writes, [labels.prefix + ' ' + orderNumber]);
  const message = shipmentMessage(1, 'CUSTOMER', labels.prefix + ' [CARD]');
  member.history.push(message);
  if (outcome === 'dependencyFailure') {
    // #1226 keeps the customer POST successful and exposes only the conversation status.
    member.status = 'WAITING_AGENT';
  } else {
    member.history.push(shipmentMessage(2, 'AI', labels[outcome]));
  }
  return message;
}

const gateway = createServer(async (req, res) => {
  try {
    if (!req.url?.startsWith('/api/v1/')) return respond(res, null, 404);
    const url = new URL(req.url, origin);
    if (url.pathname === '/api/v1/store/profile') return respond(res, profile);
    if (req.method === 'GET' && url.pathname === faqPath) {
      assert.match(url.searchParams.get('locale') ?? '', /^(KO|EN)$/);
      assert.equal(req.headers.authorization, undefined);
      assert.equal(req.headers.cookie, undefined);
      assert.equal(req.headers['x-support-guest-token'], undefined);
      return respond(res, { contents: [], page: 0, size: 10, totalElements: 0, totalPages: 0 });
    }
    if (publicGuide && req.method === 'GET' && url.pathname === guidePath) {
      assert.equal(req.headers.authorization, undefined);
      assert.equal(req.headers.cookie, undefined);
      assert.equal(url.search, '?locale=' + publicGuide.locale);
      return respond(res, publicGuide);
    }
    if (assistanceEntry && req.method === 'GET' && url.pathname === guidePath) {
      assert.equal(req.headers.authorization, undefined);
      assert.equal(req.headers.cookie, undefined);
      assert.equal(url.search, '?locale=' + assistanceEntry.guide.locale);
      return respond(res, assistanceEntry.guide);
    }
    if (quickActions && req.method === 'GET' && url.pathname === guidePath) {
      const locale = url.searchParams.get('locale');
      const copy = quickActionLabels[locale];
      if (!copy) return respond(res, null, 404);
      return respond(res, {
        locale,
        publishedAt: '2026-12-01T00:00:00Z',
        exchangeReturnText: (copy.published + '\n').repeat(
          Math.floor(3900 / (copy.published.length + 1)),
        ),
      });
    }
    if (quickActions && req.method === 'GET' && url.pathname === ordersPath) {
      const member = req.headers.authorization === quickActions.authorization;
      quickActions.orderReads.push(member);
      return member ? respond(res, { contents: [], hasNext: false }) : respond(res, null, 401);
    }
    if (sessionIsolation && req.method === 'POST' && url.pathname === loginPath) {
      const { email, password } = await readBody(req);
      const account = sessionIsolation.accounts.find((candidate) => candidate.email === email);
      assert.ok(account, 'A synthetic account must perform the login.');
      assert.equal(password, sessionIsolation.password);
      assert.equal(req.headers.authorization, undefined);
      assert.equal(req.headers.cookie, undefined);
      sessionIsolation.authCalls.push(['login', account.id]);
      members.set('Bearer ' + account.accessToken, account);
      return respond(res, { accessToken: account.accessToken, refreshToken: account.refreshToken });
    }
    if (sessionIsolation && req.method === 'POST' && url.pathname === logoutPath) {
      const { first, logout, authCalls } = sessionIsolation;
      assert.equal(req.headers.authorization, 'Bearer ' + first.accessToken);
      assert.equal(req.headers.cookie, undefined);
      assert.deepEqual(await readBody(req), { refreshToken: first.refreshToken });
      authCalls.push(['logout', first.id]);
      logout.arrived.resolve();
      await logout.release.promise;
      members.delete('Bearer ' + first.accessToken);
      return respond(res, null);
    }
    if (!url.pathname.startsWith(supportPrefix)) return respond(res, null, 404);

    const member = members.get(req.headers.authorization);
    sessionIsolation?.supportCalls.push([
      member?.id ?? null,
      req.method,
      url.pathname + url.search,
    ]);
    if (!member) return respond(res, null, 401);
    assert.equal(req.headers.cookie, undefined);
    assert.equal(req.headers['x-support-guest-token'], undefined);
    const memberDetail = conversations + '/' + (member.id ?? conversation.id);
    const memberMessages = memberDetail + '/messages';
    const { cancelRecovery } = member;
    cancelRecovery?.calls.push(`${req.method} ${url.pathname}${url.search}`);
    const current = () => ({
      id: member.id ?? conversation.id,
      ...(member.shipment && {
        locale: member.shipment.locale.toUpperCase(),
        channel: 'WEB',
        lastSeq: member.history.at(-1)?.seq ?? 0,
      }),
      status: member.status ?? conversation.status,
    });
    const { handoffRetry } = member;
    if (req.method === 'POST' && url.pathname === handoffRetry?.path) {
      const { attempts, first, retry, initialStatus, recoveredStatus } = handoffRetry;
      attempts.push(member.status);
      assert.equal(member.status, initialStatus);
      if (attempts.length === 1) {
        first.arrived.resolve();
        await first.release.promise;
        return respond(res, null, 503);
      }
      retry.arrived.resolve();
      await retry.release.promise;
      member.status = recoveredStatus;
      return respond(res, current());
    }
    switch (`${req.method} ${url.pathname}`) {
      case `POST ${conversations}`:
        const locale = member.shipment?.locale ?? assistanceEntry?.guide.locale;
        if (locale) assert.deepEqual(await readBody(req), { locale: locale.toUpperCase() });
        return respond(res, current());
      case `GET ${memberDetail}`:
        if (cancelRecovery?.failDetail) {
          cancelRecovery.failDetail = false;
          cancelRecovery.verification.arrived.resolve();
          await cancelRecovery.verification.release.promise;
          return respond(res, null, 503);
        }
        if (member.handoff?.nextReadFails) {
          member.handoff.nextReadFails = false;
          member.handoff.verification.arrived.resolve();
          await member.handoff.verification.release.promise;
          return respond(res, null, 503);
        }
        return respond(res, current());
      case `POST ${memberDetail}/handoff`:
        if (member.handoff) {
          member.handoff.requests += 1;
          member.handoff.submission.arrived.resolve();
          await member.handoff.submission.release.promise;
          member.handoff.nextReadFails = true;
          member.status = 'WAITING_AGENT';
          return respond(res, null, 409, 'SUPPORT_020');
        }
        assert.equal(member.shipment?.outcome, 'unavailable');
        assert.equal(member.status, 'AI_ACTIVE');
        member.handoffs += 1;
        member.status = 'WAITING_AGENT';
        return respond(res, current());
      case `POST ${memberDetail}/handoff/cancel`:
        if (!cancelRecovery) return respond(res, null, 404);
        cancelRecovery.submission.arrived.resolve();
        await cancelRecovery.submission.release.promise;
        member.status = 'HUMAN_ACTIVE';
        cancelRecovery.failDetail = true;
        return respond(res, null, 409, 'SUPPORT_020');
      case `GET ${memberMessages}`: {
        const cursor = Number(url.searchParams.get('cursor'));
        const page = member.history.filter(({ seq }) => seq > cursor);
        if (cancelRecovery?.holdHistory && cursor === 1) {
          cancelRecovery.retryHistory.arrived.resolve();
          await cancelRecovery.retryHistory.release.promise;
        }
        if (assistanceEntry?.refresh && cursor === 1) {
          const { refresh } = assistanceEntry;
          refresh.arrived.resolve();
          await refresh.release.promise;
          if (res.destroyed) return refresh.finished.resolve();
          res.once('finish', refresh.finished.resolve);
          res.once('close', refresh.finished.resolve);
          return respond(res, null, 503);
        }
        if (sessionIsolation && member === sessionIsolation.first && cursor === 1) {
          const { historyRead } = sessionIsolation;
          historyRead.arrived.resolve();
          await historyRead.release.promise;
          historyRead.finished.resolve();
          if (res.destroyed) return;
        }
        return respond(res, {
          messages: page,
          hasNext: false,
          nextCursor: page.at(-1)?.seq ?? cursor,
          lastSeq: member.history.at(-1)?.seq ?? 0,
        });
      }
      case `POST ${memberMessages}`: {
        const { content } = await readBody(req);
        member.writes.push(content);
        if (member.shipment) {
          return respond(
            res,
            acceptShipmentMessage(member, content, req.headers['idempotency-key']),
          );
        }
        if (member.writes.length === 1) return respond(res, null, 503);

        const message = { seq: member.history.at(-1).seq + 1, authorType: 'CUSTOMER', content };
        member.history.push(message);
        return respond(res, message);
      }
      default:
        return respond(res, null, 404);
    }
  } catch (error) {
    console.error('합성 게이트웨이:', error);
    respond(res, null, 500);
  }
});
gateway.on('connect', (_request, socket) => socket.destroy());

let runtime;
let storefront;
let browser;
before(async () => {
  gateway.listen(0, loopback);
  await once(gateway, 'listening');
  const app = resolve(import.meta.dirname, '../../..');
  runtime = await mkdtemp(resolve(tmpdir(), 'cf-support-keyboard-'));
  // 실행에 필요한 정적 자산을 테스트 전용 복사본에 배치한다.
  await cp(resolve(app, '.next/standalone'), runtime, {
    recursive: true,
    verbatimSymlinks: true,
    filter: (source) => !/^\.env(?:\.|$)/.test(basename(source)),
  });
  const standalone = resolve(runtime, 'apps/storefront');
  await cp(resolve(app, '.next/static'), resolve(standalone, '.next/static'), { recursive: true });
  storefront = spawn(process.execPath, ['server.js'], {
    cwd: standalone,
    env: {
      HOSTNAME: storefrontHost,
      PORT: String(port),
      GATEWAY_URL: `http://${loopback}:${gateway.address().port}`,
      STOREFRONT_SUPPORT_WIDGET_ENABLED: 'true',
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
  if (storefront?.pid && storefront.exitCode === null && storefront.signalCode === null) {
    const stopped = once(storefront, 'exit');
    storefront.kill();
    await stopped;
  }
  if (gateway.listening) await new Promise((done) => gateway.close(done));
  if (runtime) await rm(runtime, { recursive: true, force: true });
});

const isFocused = (locator) => locator.evaluate((element) => element === document.activeElement);

async function tabTo(page, target, key, dialog) {
  for (let steps = 0; steps < 30; steps += 1) {
    if (await isFocused(target)) return;
    await page.keyboard.press(key);
    if (dialog) {
      // Chromium 에서 브라우저 UI 쪽으로 순회할 때 activeElement 가 body 일 수 있다.
      assert.ok(
        await dialog.evaluate((element) => {
          const active = document.activeElement;
          return active === document.body || element.contains(active);
        }),
        '키보드 포커스가 모달 밖의 페이지 요소로 이동했습니다.',
      );
    }
  }
  assert.ok(await isFocused(target), `${key} 키로 ${target}에 도달하지 못했습니다.`);
}

function testHandoffRetry(locale, labels, cancel) {
  test(
    cancel
      ? `${locale} 상담원 연결 취소 POST 503 뒤 대기·이력·초안을 보존하고 수동 재시도 한 번으로 대기를 해제한다`
      : `${locale} 상담원 연결 POST 503 뒤 이력과 초안을 보존하고 수동 재시도 한 번으로 대기한다`,
    { timeout: 60_000 },
    async () => {
      const token = `synthetic-handoff-${cancel ? 'cancel' : 'request'}-retry-${locale}`;
      const initialStatus = cancel ? 'WAITING_AGENT' : 'AI_ACTIVE';
      const recoveredStatus = cancel ? 'AI_ACTIVE' : 'WAITING_AGENT';
      const handoffPath = detail + (cancel ? '/handoff/cancel' : '/handoff');
      const initialRows = labels.rows.filter(([authorType]) => authorType !== 'AGENT');
      const handoffRetry = {
        path: handoffPath,
        initialStatus,
        recoveredStatus,
        first: latch(),
        retry: latch(),
        attempts: [],
      };
      const member = {
        status: initialStatus,
        history: initialRows.map(([authorType, , content], index) => ({
          seq: index + 1,
          authorType,
          content,
        })),
        writes: [],
        handoffRetry,
      };
      members.set(`Bearer ${token}`, member);
      const context = await browser.newContext({
        viewport: { width: 390, height: 844 },
        serviceWorkers: 'block',
      });
      try {
        await context.route('**/*', (route) =>
          new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
        );
        await context.addCookies([
          { url: origin, name: 'cf_at', value: token, httpOnly: true, sameSite: 'Lax' },
        ]);
        const page = await context.newPage();
        page.setDefaultTimeout(10_000);
        await page.clock.install();
        const { keyboard } = page;
        const { requestAgent, waiting } = shipmentLabels[locale];
        const copy = handoffLabels[locale];
        const handoffResponse = () =>
          page.waitForResponse(
            (response) =>
              response.url() === origin + handoffPath && response.request().method() === 'POST',
          );
        const posts = [];
        page.on('request', (request) => {
          const { pathname } = new URL(request.url());
          if (request.method() === 'POST' && pathname.startsWith(supportPrefix))
            posts.push(pathname);
        });

        const dialog = page.getByRole('dialog', { name: labels.dialog, exact: true });
        const entry = page.getByRole('button', { name: labels.entry, exact: true });
        const action = dialog.getByRole('button', {
          name: cancel ? copy.cancel : requestAgent,
          exact: true,
        });
        const nextAction = dialog.getByRole('button', {
          name: cancel ? requestAgent : copy.cancel,
          exact: true,
        });
        const input = dialog.getByRole('textbox', { name: labels.input, exact: true });
        const alert = dialog.getByRole('alert');
        const pending = dialog
          .getByRole('status')
          .getByText(cancel ? copy.cancelling : copy.requesting, { exact: true });
        const waitingStatus = dialog.getByRole('status').getByText(waiting, { exact: true });
        const initialWaitingState = cancel ? 'visible' : 'hidden';
        const rows = dialog
          .getByRole('list', { name: labels.history, exact: true })
          .getByRole('listitem');
        const assertDraftAndHistory = async () => {
          assert.equal(await input.inputValue(), labels.draft);
          assert.equal(await rows.count(), initialRows.length);
          for (const [index, [, author, content]] of initialRows.entries()) {
            const row = rows.nth(index);
            assert.equal(await row.getByText(author, { exact: true }).count(), 1);
            assert.equal(await row.getByText(content, { exact: true }).count(), 1);
          }
        };

        assert.equal((await page.goto(origin + labels.prefix + '/customer-care')).status(), 200);
        assert.equal(await page.locator('html').getAttribute('lang'), locale);
        await tabTo(page, entry, 'Tab');
        await keyboard.press('Enter');
        await input.waitFor();
        await waitingStatus.waitFor({ state: initialWaitingState });
        await tabTo(page, input, 'Tab', dialog);
        await keyboard.insertText(labels.draft);
        await assertDraftAndHistory();

        await tabTo(page, action, 'Shift+Tab', dialog);
        const failed = handoffResponse();
        await keyboard.press('Enter');
        await waitForFixture(handoffRetry.first.arrived, '첫 상담원 연결 POST 도착 시간 초과');
        await pending.waitFor();
        assert.ok(await action.isDisabled());
        assert.equal(await waitingStatus.count(), 0);
        assert.equal(member.status, initialStatus);
        handoffRetry.first.release.resolve();
        assert.equal((await failed).status(), 503);
        await alert.getByText(labels.error, { exact: true }).waitFor();
        await pending.waitFor({ state: 'hidden' });
        await waitingStatus.waitFor({ state: initialWaitingState });
        assert.ok(await action.isEnabled());

        // 브라우저 타이머를 진행해도 고객이 다시 누르기 전에는 요청이 늘지 않는다.
        await page.clock.runFor(30_000);
        assert.equal(member.status, initialStatus);
        assert.equal(await waitingStatus.count(), Number(cancel));
        assert.ok(await action.isEnabled());
        assert.ok(await input.isEditable());
        await assertDraftAndHistory();
        assert.deepEqual(handoffRetry.attempts, [initialStatus]);
        assert.deepEqual(posts, [conversations, handoffPath]);

        await tabTo(page, action, 'Tab', dialog);
        const recovered = handoffResponse();
        await keyboard.press('Enter');
        await waitForFixture(handoffRetry.retry.arrived, '수동 상담원 연결 재시도 도착 시간 초과');
        await pending.waitFor();
        assert.ok(await action.isDisabled());
        assert.equal(await nextAction.count(), 0);
        assert.equal(await waitingStatus.count(), 0);
        assert.equal(member.status, initialStatus);
        assert.deepEqual(posts, [conversations, handoffPath, handoffPath]);
        handoffRetry.retry.release.resolve();
        const success = await recovered;
        assert.equal(success.status(), 200);
        assert.equal((await success.json()).dataBody.status, recoveredStatus);
        await nextAction.waitFor();
        await waitingStatus.waitFor({ state: cancel ? 'hidden' : 'visible' });
        await alert.waitFor({ state: 'hidden' });
        assert.ok(await nextAction.isEnabled());
        assert.equal(await action.count(), 0);
        await assertDraftAndHistory();
        await page.clock.runFor(30_000);
        assert.deepEqual(handoffRetry.attempts, [initialStatus, initialStatus]);
        assert.deepEqual(posts, [conversations, handoffPath, handoffPath]);
      } finally {
        handoffRetry.first.release.resolve();
        handoffRetry.retry.release.resolve();
        await context.close();
        members.delete(`Bearer ${token}`);
      }
    },
  );
}

for (const [locale, labels] of Object.entries(cases)) {
  testHandoffRetry(locale, labels, false);
  testHandoffRetry(locale, labels, true);
  test(
    `${locale} 상담원 요청·상태 확인·확인 불가를 알리고 새로고침 뒤 대기를 표시한다`,
    { timeout: 60_000 },
    async () => {
      const token = `synthetic-handoff-status-${locale}`;
      const handoff = {
        submission: latch(),
        verification: latch(),
        requests: 0,
        nextReadFails: false,
      };
      members.set(`Bearer ${token}`, { status: 'AI_ACTIVE', history: [], handoff });
      const context = await browser.newContext({
        viewport: { width: 390, height: 844 },
        serviceWorkers: 'block',
      });
      try {
        await context.route('**/*', (route) =>
          new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
        );
        await context.addCookies([
          { url: origin, name: 'cf_at', value: token, httpOnly: true, sameSite: 'Lax' },
        ]);
        const page = await context.newPage();
        page.setDefaultTimeout(10_000);
        const copy = handoffLabels[locale];
        const { requestAgent, waiting } = shipmentLabels[locale];
        const dialog = page.getByRole('dialog', { name: labels.dialog, exact: true });
        const action = dialog.getByRole('button', { name: requestAgent, exact: true });
        const status = dialog.getByRole('status').first();
        const alert = dialog.getByRole('alert').filter({ hasText: copy.unavailable });
        const enter = page.getByRole('button', { name: labels.entry, exact: true });
        const refresh = dialog.getByRole('button', { name: copy.refresh, exact: true });

        assert.equal((await page.goto(origin + labels.prefix + '/customer-care')).status(), 200);
        assert.equal(await page.locator('html').getAttribute('lang'), locale);
        await tabTo(page, enter, 'Tab');
        await page.keyboard.press('Enter');
        await action.waitFor();
        await tabTo(page, action, 'Tab', dialog);
        await page.keyboard.press('Enter');
        await waitForFixture(
          handoff.submission.arrived,
          '상담원 요청이 게이트웨이에 도착하지 않았습니다.',
        );
        await status.filter({ hasText: copy.requesting }).waitFor();
        assert.ok(await action.isDisabled());
        assert.ok(await isFocused(dialog.getByRole('button', { name: labels.close, exact: true })));

        handoff.submission.release.resolve();
        await waitForFixture(
          handoff.verification.arrived,
          '최신 상태 재확인이 시작되지 않았습니다.',
        );
        await status.filter({ hasText: copy.checking }).waitFor();
        assert.equal(await dialog.getByText(waiting, { exact: true }).count(), 0);
        handoff.verification.release.resolve();
        await alert.waitFor();
        assert.ok(await action.isDisabled());
        assert.equal(await dialog.getByText(waiting, { exact: true }).count(), 0);

        await tabTo(page, refresh, 'Tab', dialog);
        await page.keyboard.press('Enter');
        await status.filter({ hasText: waiting }).waitFor();
        await alert.waitFor({ state: 'hidden' });
        assert.ok(await dialog.getByRole('button', { name: copy.cancel, exact: true }).isEnabled());
        assert.equal(handoff.requests, 1);
      } finally {
        handoff.submission.release.resolve();
        handoff.verification.release.resolve();
        await context.close();
        members.delete(`Bearer ${token}`);
      }
    },
  );
}

for (const [locale, labels] of Object.entries(cases)) {
  test(
    `${locale} 상담원 요청 취소 충돌 뒤 상태와 이력 확인을 마치면 쓰기를 다시 허용한다`,
    { timeout: 60_000 },
    async () => {
      const token = `synthetic-cancel-recovery-${locale}`;
      const [, , inquiry] = labels.rows[0];
      const [, , reply] = labels.rows[1];
      const cancelRecovery = {
        submission: latch(),
        verification: latch(),
        retryHistory: latch(),
        calls: [],
        failDetail: false,
        holdHistory: false,
      };
      const member = {
        status: 'WAITING_AGENT',
        history: [{ seq: 1, authorType: 'CUSTOMER', content: inquiry }],
        writes: [],
        cancelRecovery,
      };
      members.set(`Bearer ${token}`, member);
      const context = await browser.newContext({
        viewport: { width: 390, height: 844 },
        serviceWorkers: 'block',
      });
      try {
        await context.route('**/*', (route) =>
          new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
        );
        await context.addCookies([
          { url: origin, name: 'cf_at', value: token, httpOnly: true, sameSite: 'Lax' },
        ]);
        const page = await context.newPage();
        page.setDefaultTimeout(10_000);
        const copy = handoffLabels[locale];
        const { waiting } = shipmentLabels[locale];
        const dialog = page.getByRole('dialog', { name: labels.dialog, exact: true });
        const enter = page.getByRole('button', { name: labels.entry, exact: true });
        const close = dialog.getByRole('button', { name: labels.close, exact: true });
        const cancel = dialog.getByRole('button', { name: copy.cancel, exact: true });
        const refresh = dialog.getByRole('button', { name: copy.refresh, exact: true });
        const input = dialog.getByRole('textbox', { name: labels.input, exact: true });
        const send = dialog.getByRole('button', { name: labels.send, exact: true });
        const status = dialog.getByRole('status').first();
        const replyNotice = dialog.getByRole('status').filter({ hasText: copy.reply });
        const alert = dialog.getByRole('alert');
        const rows = dialog.getByRole('list', { name: labels.history, exact: true });
        const replyRow = rows.getByText(reply, { exact: true });

        assert.equal((await page.goto(origin + labels.prefix + '/customer-care')).status(), 200);
        await tabTo(page, enter, 'Tab');
        await page.keyboard.press('Enter');
        await status.filter({ hasText: waiting }).waitFor();
        await rows.getByText(inquiry, { exact: true }).waitFor();
        await tabTo(page, input, 'Tab', dialog);
        await page.keyboard.insertText(labels.draft);
        assert.ok(await send.isEnabled());

        await tabTo(page, cancel, 'Shift+Tab', dialog);
        await page.keyboard.press('Enter');
        await waitForFixture(cancelRecovery.submission.arrived, '연결 취소 요청 도착 시간 초과');
        await status.filter({ hasText: copy.cancelling }).waitFor();
        assert.ok(await isFocused(close));

        member.history.push({ seq: 2, authorType: 'AGENT', content: reply });
        cancelRecovery.submission.release.resolve();
        await waitForFixture(cancelRecovery.verification.arrived, '상태 재확인 도착 시간 초과');
        await status.filter({ hasText: copy.checking }).waitFor();
        cancelRecovery.verification.release.resolve();
        await alert.filter({ hasText: copy.unavailable }).waitFor();
        assert.equal(await alert.count(), 1);
        assert.equal(await alert.textContent(), copy.unavailable);
        assert.equal(await status.textContent(), '');
        assert.equal(await dialog.getByText(waiting, { exact: true }).count(), 0);
        assert.equal(await rows.getByRole('listitem').count(), 1);
        assert.equal(await replyNotice.count(), 0);
        assert.equal(await input.inputValue(), labels.draft);
        assert.ok(await cancel.isDisabled());
        assert.ok(await send.isDisabled());
        assert.ok(await isFocused(close));

        cancelRecovery.holdHistory = true;
        await tabTo(page, refresh, 'Tab', dialog);
        const [freshDetail] = await Promise.all([
          page.waitForResponse(
            (response) =>
              response.url() === origin + detail && response.request().method() === 'GET',
          ),
          page.keyboard.press('Enter'),
        ]);
        await waitForFixture(
          cancelRecovery.retryHistory.arrived,
          '새로고침 이력 조회 도착 시간 초과',
        );
        assert.equal(freshDetail.status(), 200);
        await freshDetail.finished();
        assert.equal((await freshDetail.json()).dataBody.status, 'HUMAN_ACTIVE');
        assert.equal(await dialog.getByText(waiting, { exact: true }).count(), 0);
        assert.equal(await dialog.getByText(copy.connected, { exact: true }).count(), 0);
        assert.equal(await replyRow.count(), 0);
        assert.equal(await replyNotice.count(), 0);
        assert.equal(await input.inputValue(), labels.draft);
        assert.ok(await input.isDisabled());
        assert.ok(await cancel.isDisabled());
        assert.ok(await send.isDisabled());
        assert.ok(await isFocused(close));

        cancelRecovery.retryHistory.release.resolve();
        await status.filter({ hasText: copy.connected }).waitFor();
        await replyNotice.waitFor();
        await alert.waitFor({ state: 'hidden' });
        assert.equal(await status.textContent(), copy.connected);
        assert.equal(await replyNotice.count(), 1);
        assert.equal(await replyRow.count(), 1);
        assert.equal(await rows.getByRole('listitem').count(), 2);
        assert.equal(await input.inputValue(), labels.draft);
        assert.ok(await input.isEditable());
        assert.ok(await send.isEnabled());
        assert.ok(await isFocused(close));
        await tabTo(page, input, 'Tab', dialog);
        await page.keyboard.press('Tab');
        assert.ok(await isFocused(send));
        assert.deepEqual(cancelRecovery.calls.slice(0, 3), [
          `POST ${conversations}`,
          `GET ${messages}?cursor=0`,
          `POST ${detail}/handoff/cancel`,
        ]);
        const reads = [`GET ${detail}`, `GET ${messages}?cursor=1`].sort();
        assert.deepEqual(cancelRecovery.calls.slice(3, 5).sort(), reads);
        assert.deepEqual(cancelRecovery.calls.slice(5).sort(), reads);
      } finally {
        cancelRecovery.submission.release.resolve();
        cancelRecovery.verification.release.resolve();
        cancelRecovery.retryHistory.release.resolve();
        await context.close();
        members.delete(`Bearer ${token}`);
      }
    },
  );
}

for (const [locale, labels] of Object.entries(cases)) {
  test(`${locale} 고객 상담 모달의 키보드 진입·송신·포커스 복귀`, { timeout: 60_000 }, async () => {
    const token = `synthetic-keyboard-${locale}`;
    const history = labels.rows.map(([authorType, , content], index) => ({
      seq: index + 1,
      authorType,
      content,
    }));
    const writes = [];
    members.set(`Bearer ${token}`, { history, writes });
    const context = await browser.newContext({
      viewport: { width: 390, height: 844 },
      serviceWorkers: 'block',
    });
    try {
      await context.route('**/*', (route) =>
        new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
      );
      await context.addCookies([
        { url: origin, name: 'cf_at', value: token, httpOnly: true, sameSite: 'Lax' },
      ]);
      const page = await context.newPage();
      page.setDefaultTimeout(10_000);
      const { keyboard } = page;
      const browserWrites = [];
      page.on('request', (req) => {
        if (req.method() === 'POST' && new URL(req.url()).pathname === messages) {
          browserWrites.push(req.url());
        }
      });
      const careLink = page
        .getByRole('contentinfo')
        .getByRole('link', { name: labels.care, exact: true });
      const entry = page.getByRole('button', { name: labels.entry, exact: true });
      const launcher = page.getByRole('button', { name: labels.dialog, exact: true });
      const dialog = page.getByRole('dialog', { name: labels.dialog, exact: true });
      const close = dialog.getByRole('button', { name: labels.close, exact: true });
      const topic = dialog.getByRole('button', { name: labels.topic, exact: true });
      const input = dialog.getByRole('textbox', { name: labels.input, exact: true });
      const send = dialog.getByRole('button', { name: labels.send, exact: true });
      const list = dialog.getByRole('list', { name: labels.history, exact: true });

      assert.equal((await page.goto(`${origin}${labels.prefix}/terms`)).status(), 200);
      await tabTo(page, careLink, 'Tab');
      await keyboard.press('Enter');
      await page.waitForURL(`${origin}${labels.prefix}/customer-care`);
      assert.equal(await page.locator('html').getAttribute('lang'), locale);
      await tabTo(page, entry, 'Tab');
      await keyboard.press('Enter');
      await dialog.waitFor();
      assert.ok(await dialog.evaluate((element) => element.matches(':modal')));
      assert.ok(await isFocused(close), '모달을 열면 닫기 버튼에 초점이 있어야 합니다.');

      await list.waitFor();
      const rows = list.getByRole('listitem');
      assert.equal(await rows.count(), labels.rows.length);
      for (const [index, [, author, content]] of labels.rows.entries()) {
        const row = rows.nth(index);
        await row.getByText(author, { exact: true }).waitFor();
        await row.getByText(content, { exact: true }).waitFor();
        const accessibleRow = await row.ariaSnapshot();
        assert.ok(accessibleRow.includes(author) && accessibleRow.includes(content), accessibleRow);
      }

      await tabTo(page, topic, 'Tab', dialog);
      await keyboard.press('Enter');
      assert.ok(await isFocused(input), '빠른 문의를 선택하면 메시지 입력에 초점이 있어야 합니다.');
      assert.equal(await input.inputValue(), labels.draft);
      await keyboard.press('Control+End');
      await keyboard.press('Enter');
      assert.equal(await input.inputValue(), labels.draft + '\n');
      await keyboard.type('42 cm');
      const draft = labels.draft + '\n42 cm';
      assert.equal(await input.inputValue(), draft);
      assert.deepEqual(browserWrites, [], '입력 중에는 메시지를 전송하지 않아야 합니다.');
      assert.deepEqual(writes, []);

      await keyboard.press('Tab');
      assert.ok(await isFocused(send));
      await tabTo(page, close, 'Tab', dialog);
      await tabTo(page, send, 'Shift+Tab', dialog);
      await keyboard.press(labels.submitKey);
      const alert = dialog.getByRole('alert');
      await alert.getByText(labels.error, { exact: true }).waitFor();
      assert.deepEqual(writes, [draft]);
      assert.equal(await input.inputValue(), draft);

      await tabTo(page, input, 'Tab', dialog);
      await keyboard.press('Tab');
      assert.ok(
        await isFocused(send),
        '송신 오류 뒤에도 입력과 송신 버튼에 키보드로 접근해야 합니다.',
      );
      await keyboard.press(labels.submitKey);
      await dialog.getByRole('status').getByText(labels.receipt, { exact: true }).waitFor();
      await alert.waitFor({ state: 'hidden' });
      assert.deepEqual(writes, [draft, draft]);
      assert.deepEqual(browserWrites, [origin + messages, origin + messages]);

      // 접수 알림은 후속 상태 조회가 끝나기 전에 표시된다.
      await input.and(dialog.locator('textarea:enabled')).waitFor();
      await tabTo(page, input, 'Tab', dialog);
      await keyboard.press('Escape');
      await dialog.waitFor({ state: 'hidden' });
      assert.ok(
        await isFocused(entry),
        'Escape 로 닫으면 고객센터 진입 버튼에 초점이 돌아가야 합니다.',
      );

      await tabTo(page, launcher, 'Shift+Tab');
      await keyboard.press('Space');
      await dialog.waitFor();
      assert.ok(await isFocused(close));
      await keyboard.press('Enter');
      await dialog.waitFor({ state: 'hidden' });
      assert.ok(
        await isFocused(launcher),
        '닫기 버튼을 실행하면 플로팅 위젯 버튼에 초점이 돌아가야 합니다.',
      );
    } finally {
      await context.close();
      members.delete(`Bearer ${token}`);
    }
  });
}

for (const [locale, labels] of Object.entries(cases)) {
  const shipment = shipmentLabels[locale];
  for (const outcome of ['confirmed', 'unavailable', 'dependencyFailure']) {
    test(`${locale} 배송 문의 ${outcome}와 기존 상담 이어가기`, { timeout: 60_000 }, async () => {
      const token = `synthetic-shipment-${locale}-${outcome}`;
      const member = {
        status: 'AI_ACTIVE',
        history: [],
        writes: [],
        keys: [],
        handoffs: 0,
        shipment: { locale, labels: shipment, outcome },
      };
      members.set('Bearer ' + token, member);
      const context = await browser.newContext({
        viewport: { width: 390, height: 844 },
        serviceWorkers: 'block',
        proxy: {
          server: `http://${loopback}:${gateway.address().port}`,
          bypass: '<-loopback>,' + new URL(origin).host,
        },
      });
      try {
        const carePath = labels.prefix + '/customer-care';
        const allowedReads = [carePath, detail, messages];
        const allowedWrites = [conversations, messages, detail + '/handoff'];
        const browserRequests = [];
        await context.route('**/*', (route) => {
          const request = route.request();
          const url = new URL(request.url());
          if (url.origin !== origin) return route.abort();
          if (url.pathname.startsWith('/api/')) {
            browserRequests.push(request.method() + ' ' + url.pathname);
          }
          if (
            request.method() === 'GET' &&
            (allowedReads.includes(url.pathname) || url.pathname.startsWith('/_next/static/'))
          )
            return route.continue();
          if (request.method() === 'POST' && allowedWrites.includes(url.pathname)) {
            return route.continue();
          }
          return route.abort();
        });
        await context.routeWebSocket('**/*', (route) => route.close());
        await context.addCookies([
          { url: origin, name: 'cf_at', value: token, httpOnly: true, sameSite: 'Lax' },
        ]);
        const page = await context.newPage();
        page.setDefaultTimeout(10_000);
        const dialog = page.getByRole('dialog', { name: labels.dialog, exact: true });
        const input = dialog.getByRole('textbox', { name: labels.input, exact: true });
        const send = dialog.getByRole('button', { name: labels.send, exact: true });
        const entry = page.getByRole('button', { name: labels.entry, exact: true });
        const close = dialog.getByRole('button', { name: labels.close, exact: true });
        const topic = dialog.getByRole('button', { name: shipment.topic, exact: true });
        const history = dialog.getByRole('list', { name: labels.history, exact: true });
        const rows = history.getByRole('listitem');
        const status = dialog.getByRole('status');
        const notice = status.getByText(shipment.announcement, { exact: true });

        async function openWidget() {
          await tabTo(page, entry, 'Tab');
          await page.keyboard.press('Enter');
          await input.waitFor();
          assert.ok(await isFocused(close));
        }

        async function submit(content) {
          await tabTo(page, input, 'Tab', dialog);
          await input.fill(content);
          await page.keyboard.press('Tab');
          assert.ok(await isFocused(send));
          const [response] = await Promise.all([
            page.waitForResponse(
              (reply) => reply.url() === origin + messages && reply.request().method() === 'POST',
            ),
            page.keyboard.press('Enter'),
          ]);
          assert.equal(response.status(), 200);
          return (await response.json()).dataBody;
        }

        assert.equal((await page.goto(origin + carePath)).status(), 200);
        assert.equal(await page.locator('html').getAttribute('lang'), locale);
        await openWidget();
        await tabTo(page, topic, 'Tab', dialog);
        await page.keyboard.press('Enter');
        assert.equal(await topic.getAttribute('aria-expanded'), 'true');
        assert.equal(await input.inputValue(), '');
        const hint = await input.getAttribute('aria-describedby');
        assert.ok(hint);
        assert.ok((await page.locator(`[id="${hint}"]`).innerText()).includes(shipment.prefix));
        const orderLink = dialog.getByRole('link', { name: shipment.historyLink, exact: true });
        assert.equal(await orderLink.getAttribute('href'), labels.prefix + '/mypage/orders');
        assert.deepEqual(member.writes, []);
        const masked = shipment.prefix + ' [CARD]';
        assert.deepEqual(await submit(shipment.prefix + ' ' + orderNumber), {
          id: '101',
          conversationId: '223',
          seq: 1,
          authorType: 'CUSTOMER',
          status: 'COMPLETED',
          content: masked,
        });
        await rows.first().getByText(masked, { exact: true }).waitFor();
        await status.getByText(labels.receipt, { exact: true }).waitFor();

        if (outcome === 'dependencyFailure') {
          await status.getByText(shipment.waiting, { exact: true }).waitFor();
          assert.equal(await rows.count(), 1);
          assert.equal(await notice.count(), 0);
          assert.equal(await input.getAttribute('aria-describedby'), null);
        } else {
          await rows.nth(1).getByText(shipment.author, { exact: true }).waitFor();
          await rows.nth(1).getByText(shipment[outcome], { exact: true }).waitFor();
          await notice.waitFor();
          assert.equal(await rows.count(), 2);
        }
        assert.ok(!(await history.textContent()).includes(orderNumber));
        assert.ok(!(await history.textContent()).includes('AI_FAILURE'));

        if (outcome === 'unavailable') {
          const requestAgent = dialog.getByRole('button', {
            name: shipment.requestAgent,
            exact: true,
          });
          await tabTo(page, requestAgent, 'Tab', dialog);
          await page.keyboard.press('Enter');
          await status.getByText(shipment.waiting, { exact: true }).waitFor();
        }
        if (outcome !== 'confirmed') {
          assert.equal(
            await dialog.getByRole('button', { name: shipment.requestAgent, exact: true }).count(),
            0,
          );
          await submit(shipment.continuation);
          await rows.last().getByText(shipment.continuation, { exact: true }).waitFor();
          assert.equal(new Set(member.keys).size, 2);
        }

        await page.keyboard.press('Escape');
        await dialog.waitFor({ state: 'hidden' });
        assert.ok(await isFocused(entry));
        await openWidget();
        assert.equal(await rows.count(), outcome === 'unavailable' ? 3 : 2);
        await rows.first().getByText(masked, { exact: true }).waitFor();
        assert.equal(await notice.count(), 0, '이전 답변을 새 답변으로 다시 알리지 않습니다.');
        assert.equal(member.handoffs, outcome === 'unavailable' ? 1 : 0);
        assert.equal(member.keys.length, outcome === 'confirmed' ? 1 : 2);
        assert.ok(
          browserRequests.every(
            (request) =>
              allowedWrites.map((path) => 'POST ' + path).includes(request) ||
              [detail, messages].map((path) => 'GET ' + path).includes(request),
          ),
        );
        assert.equal(
          browserRequests.filter((request) => request === 'POST ' + messages).length,
          member.keys.length,
        );
      } finally {
        await context.close();
        members.delete('Bearer ' + token);
      }
    });
  }
}

for (const [locale, labels] of Object.entries(cases)) {
  test(`${locale} 빠른 문의와 주문 내역을 사용하고 같은 언어의 페이지 이동 뒤 초안을 이어 쓴다`, async () => {
    const copy = quickActionLabels[locale];
    const shipment = shipmentLabels[locale];
    const token = `synthetic-quick-actions-${locale}`;
    const authorization = `Bearer ${token}`;
    const inquiry = 'Synthetic existing inquiry';
    const member = {
      status: 'WAITING_AGENT',
      history: [shipmentMessage(1, 'CUSTOMER', inquiry)],
      writes: [],
    };
    quickActions = { authorization, orderReads: [] };
    members.set(authorization, member);

    const context = await browser.newContext({
      serviceWorkers: 'block',
      viewport: { width: 390, height: 640 },
    });
    context.setDefaultTimeout(10_000);
    const careHref = `${origin}${labels.prefix}/customer-care`;
    const ordersHref = `${origin}${labels.prefix}/mypage/orders`;
    const loginHref = `${origin}${labels.prefix}/login?next=%2Fmypage%2Forders`;
    const browserGuideReads = [];
    const browserOrdersReads = [];
    const browserSupportCalls = [];
    try {
      await context.route('**/*', (route) => {
        const request = route.request();
        const url = new URL(request.url());
        if (url.origin !== origin) return route.abort();
        if (url.pathname === guidePath) browserGuideReads.push(url.search);
        if (url.pathname === ordersPath) browserOrdersReads.push(url.search);
        if (url.pathname.startsWith(supportPrefix)) browserSupportCalls.push(url.pathname);
        return route.continue();
      });
      await context.routeWebSocket('**/*', (route) => route.close());

      const page = await context.newPage();
      const dialog = page.getByRole('dialog', { name: labels.dialog, exact: true });
      const orderLink = dialog.getByRole('link', { name: shipment.historyLink, exact: true });
      const entry = page.getByRole('button', { name: labels.entry, exact: true });
      assert.equal((await page.goto(careHref)).status(), 200);
      await page.getByRole('link', { name: copy.guestEntry, exact: true }).waitFor();
      assert.equal(await entry.count(), 0);
      assert.equal(await dialog.count(), 0);
      assert.equal(
        await page.getByRole('link', { name: shipment.historyLink, exact: true }).count(),
        0,
      );
      await page.goto(ordersHref);
      await page.waitForURL(loginHref);
      assert.equal(browserOrdersReads.length, 0);
      assert.equal(browserSupportCalls.length, 0);
      assert.deepEqual(quickActions.orderReads, []);

      await context.addCookies([
        { url: origin, name: 'cf_at', value: token, httpOnly: true, sameSite: 'Lax' },
      ]);
      assert.equal((await page.goto(careHref)).status(), 200);
      await tabTo(page, entry, 'Tab');
      await page.keyboard.press('Enter');
      const input = dialog.getByRole('textbox', { name: labels.input, exact: true });
      const history = dialog.getByRole('list', { name: labels.history, exact: true });
      const waiting = dialog.getByText(shipment.waiting, { exact: true });
      await input.waitFor();
      await history.getByText(inquiry, { exact: true }).waitFor();
      await waiting.waitFor();
      assert.equal(
        await dialog
          .getByRole('button', { name: shipment.topic, exact: true })
          .getAttribute('aria-expanded'),
        'false',
      );
      assert.equal(await orderLink.getAttribute('href'), labels.prefix + '/mypage/orders');
      assert.equal(await orderLink.getAttribute('target'), '_blank');
      assert.ok((await orderLink.getAttribute('rel')).split(' ').includes('noopener'));
      assert.deepEqual(browserGuideReads, []);
      assert.deepEqual(browserOrdersReads, []);

      const exchange = dialog.getByRole('button', { name: copy.exchange, exact: true });
      await tabTo(page, exchange, 'Tab', dialog);
      await page.keyboard.press('Enter');
      assert.equal(await input.inputValue(), copy.exchangeDraft);
      assert.ok(await isFocused(input));
      await input.fill('');
      const order = dialog.getByRole('button', { name: copy.order, exact: true });
      await tabTo(page, order, 'Shift+Tab', dialog);
      await page.keyboard.press('Enter');
      assert.equal(await input.inputValue(), copy.orderDraft);
      assert.ok(await isFocused(input));
      const suffix = ' Existing synthetic draft.';
      const draft = copy.orderDraft + suffix;
      await page.keyboard.type(suffix);
      assert.equal(await input.inputValue(), draft);
      assert.ok(await order.isDisabled());

      const guide = dialog.getByRole('button', { name: copy.guide, exact: true });
      await tabTo(page, guide, 'Shift+Tab', dialog);
      await page.keyboard.press('Enter');
      assert.equal(await guide.getAttribute('aria-expanded'), 'true');
      await dialog.getByRole('status').getByText(copy.ready, { exact: true }).waitFor();
      const region = dialog.getByRole('region', { name: copy.guideRegion, exact: true });
      await region.getByText(copy.published).waitFor();
      assert.ok(await region.evaluate((element) => element.scrollHeight > element.clientHeight));
      assert.ok((await region.textContent()).length >= 3800);
      await tabTo(page, region, 'Tab', dialog);
      await page.keyboard.press('End');
      await page.waitForFunction(() => document.activeElement.scrollTop > 0);
      for (const control of [input, orderLink]) {
        assert.ok(
          await control.evaluate((element) => {
            const { top, bottom } = element.getBoundingClientRect();
            const dialog = element.closest('dialog').getBoundingClientRect();
            return top >= dialog.top && bottom <= Math.min(dialog.bottom, innerHeight);
          }),
        );
      }
      assert.deepEqual(browserGuideReads, [`?locale=${locale}`]);
      assert.deepEqual(browserOrdersReads, []);
      assert.equal(await input.inputValue(), draft);

      await tabTo(page, orderLink, 'Shift+Tab', dialog);
      const [popup] = await Promise.all([
        context.waitForEvent('page'),
        page.keyboard.press('Enter'),
      ]);
      await popup.waitForURL(ordersHref);
      await popup.getByText(copy.ordersEmpty, { exact: true }).waitFor();
      assert.deepEqual(quickActions.orderReads, [true]);
      assert.equal(browserOrdersReads.length, 1);
      await popup.close();

      assert.equal(page.url(), careHref);
      assert.ok(await dialog.evaluate((element) => element.matches(':modal')));
      assert.equal(await input.inputValue(), draft);
      await history.getByText(inquiry, { exact: true }).waitFor();
      await waiting.waitFor();
      assert.deepEqual(member.writes, []);
      assert.deepEqual(browserSupportCalls, [conversations, messages]);

      await page.keyboard.press('Escape');
      await dialog.waitFor({ state: 'hidden' });
      assert.ok(await isFocused(entry));
      const termsPath = labels.prefix + '/terms';
      await page.getByRole('contentinfo').locator(`a[href="${termsPath}"]`).click();
      await page.waitForURL(origin + termsPath);
      assert.equal(await page.locator('html').getAttribute('lang'), locale);
      const launcher = page.getByRole('button', { name: labels.dialog, exact: true });
      await tabTo(page, launcher, 'Tab');
      await page.keyboard.press('Enter');
      await history.getByText(inquiry, { exact: true }).waitFor();
      await waiting.waitFor();
      assert.ok(await isFocused(dialog.getByRole('button', { name: labels.close, exact: true })));
      assert.equal(await input.inputValue(), draft);
      assert.ok(await order.isDisabled());
      const delivery = dialog.getByRole('button', { name: shipment.topic, exact: true });
      await tabTo(page, delivery, 'Tab', dialog);
      await page.keyboard.press('Enter');
      assert.equal(await delivery.getAttribute('aria-expanded'), 'true');
      assert.ok(await isFocused(delivery));
      assert.equal(await input.inputValue(), draft);
      // 닫기 이벤트가 도착하기 전에 같은 위젯을 다시 연다.
      await launcher.evaluate((button) => {
        document.getElementById(button.getAttribute('aria-controls')).close();
        button.click();
      });
      await history.getByText(inquiry, { exact: true }).waitFor();
      assert.equal(await input.inputValue(), draft);
      assert.deepEqual(member.writes, []);
      assert.deepEqual(browserSupportCalls, [
        conversations,
        messages,
        conversations,
        messages,
        conversations,
        messages,
      ]);
    } finally {
      await context.close();
      members.delete(authorization);
      quickActions = undefined;
    }
  });
}

const assistanceLabels = {
  ko: {
    id: 'delivery-period',
    heading: '배송 기간',
    search: '고객 안내 검색',
    query: '합성 배송 기간',
    guest: '로그인하고 배송 기간 문의하기',
    member: '배송 기간 문의하기',
    refresh: '대화 새로고침',
    otherHeading: '교환 및 반품',
    email: '이메일',
    password: '비밀번호',
    signIn: '로그인',
  },
  en: {
    id: 'exchange-return',
    heading: 'Exchanges and returns',
    search: 'Search customer guides',
    query: 'Synthetic exchanges',
    guest: 'Sign in to ask about Exchanges and returns',
    member: 'Chat with support about Exchanges and returns',
    refresh: 'Refresh conversation',
    otherHeading: 'Delivery times',
    email: 'Email',
    password: 'Password',
    signIn: 'Sign in',
  },
};

for (const [locale, copy] of Object.entries(assistanceLabels)) {
  test(`${locale} 게시 안내에서 로그인하고 같은 안내로 돌아와 키보드로 상담한다`, async () => {
    const labels = cases[locale];
    const account = {
      id: '226',
      email: `${locale}-guide-reader@example.test`,
      accessToken: `synthetic-assistance-reader-${locale}`,
      refreshToken: `synthetic-assistance-refresh-${locale}`,
      status: 'WAITING_AGENT',
      history: [{ seq: 1, authorType: 'CUSTOMER', content: 'Synthetic existing inquiry.' }],
      writes: [],
    };
    const password = 'fixture-only-password';
    const authCalls = [];
    const supportCalls = [];
    sessionIsolation = { accounts: [account], password, authCalls, supportCalls };
    assistanceEntry = {
      guide: {
        locale,
        publishedAt: '2026-12-01T00:00:00Z',
        deliveryPeriodText: locale === 'ko' ? '합성 배송 기간' : 'Synthetic delivery times',
        exchangeReturnText: locale === 'ko' ? '합성 교환 안내' : 'Synthetic exchanges',
      },
    };
    const context = await browser.newContext({
      viewport: { width: 390, height: 740 },
      serviceWorkers: 'block',
    });
    context.setDefaultTimeout(10_000);
    const careUrl = origin + labels.prefix + '/customer-care';
    const returnPath = '/customer-care#' + copy.id;
    const loginUrl = origin + labels.prefix + '/login?next=' + encodeURIComponent(returnPath);
    const browserPrivateCalls = [];
    try {
      await context.route('**/*', (route) => {
        const request = route.request();
        const url = new URL(request.url());
        if (url.origin !== origin) return route.abort();
        if (url.pathname.startsWith(supportPrefix) || url.pathname === ordersPath) {
          browserPrivateCalls.push([request.method(), url.pathname + url.search]);
        }
        return route.continue();
      });
      await context.routeWebSocket('**/*', (route) => route.close());
      const page = await context.newPage();
      const search = page.getByRole('searchbox', { name: copy.search, exact: true });
      const guide = page.getByRole('region', { name: copy.heading, exact: true });
      const heading = guide.getByRole('heading', { name: copy.heading, exact: true });
      const other = page.getByRole('region', { name: copy.otherHeading, exact: true });
      const guest = guide.getByRole('link', { name: copy.guest, exact: true });
      const entry = guide.getByRole('button', { name: copy.member, exact: true });
      const dialog = page.getByRole('dialog', { name: labels.dialog, exact: true });
      const history = dialog.getByRole('list', { name: labels.history, exact: true });

      assert.equal((await page.goto(careUrl)).status(), 200);
      await page.getByText(labels.faqEmpty, { exact: true }).waitFor();
      await other.waitFor();
      await search.fill(copy.query);
      await other.waitFor({ state: 'hidden' });
      await guest.waitFor();
      assert.equal(await guest.getAttribute('href'), loginUrl.slice(origin.length));
      assert.equal(await dialog.count(), 0);
      assert.deepEqual(browserPrivateCalls, []);
      await tabTo(page, guest, 'Tab');
      await page.keyboard.press('Enter');
      await page.waitForURL(loginUrl);

      await page.getByRole('textbox', { name: copy.email, exact: true }).fill(account.email);
      await page.getByLabel(copy.password, { exact: true }).fill(password);
      await page.getByRole('button', { name: copy.signIn, exact: true }).click();
      await page.waitForURL(careUrl + '#' + copy.id);
      await entry.waitFor();
      await page.getByText(labels.faqEmpty, { exact: true }).waitFor();
      await page.waitForFunction((id) => {
        const target = document.activeElement;
        if (target?.id !== id) return false;
        const { top, bottom } = target.getBoundingClientRect();
        return top >= 0 && bottom <= window.innerHeight;
      }, copy.id);
      assert.equal(await search.inputValue(), '');
      assert.equal(await dialog.count(), 0);
      assert.deepEqual(authCalls, [['login', account.id]]);
      assert.deepEqual(browserPrivateCalls, []);
      assert.deepEqual(supportCalls, []);
      await page.keyboard.press('Tab');
      assert.ok(await isFocused(entry));

      await search.fill(copy.query);
      await tabTo(page, entry, 'Tab');
      await page.keyboard.press('Enter');
      await history.getByText(account.history[0].content, { exact: true }).waitFor();
      await dialog.getByText(shipmentLabels[locale].waiting, { exact: true }).waitFor();
      assert.ok(await isFocused(dialog.getByRole('button', { name: labels.close, exact: true })));
      await page.keyboard.press('Escape');
      await dialog.waitFor({ state: 'hidden' });
      assert.ok(await isFocused(entry));
      assert.equal(await search.inputValue(), copy.query);
      assert.equal(page.url(), careUrl + '#' + copy.id);
      await heading.waitFor();

      await search.fill('nonmatching synthetic search');
      await entry.waitFor({ state: 'hidden' });
      await page.getByRole('button', { name: labels.entry, exact: true }).waitFor();
      // A guide can be removed while a customer is using the page. The general entry stays available.
      Object.assign(assistanceEntry.guide, { deliveryPeriodText: null, exchangeReturnText: null });
      assert.equal((await page.reload()).status(), 200);
      assert.equal(await guide.count(), 0);
      await page.getByRole('button', { name: labels.entry, exact: true }).waitFor();
      assert.deepEqual(browserPrivateCalls, [
        ['POST', conversations],
        ['GET', conversations + '/' + account.id + '/messages?cursor=0'],
      ]);
      assert.deepEqual(
        supportCalls,
        browserPrivateCalls.map((call) => [account.id, ...call]),
      );
      assert.deepEqual(account.writes, []);
    } finally {
      await context.close();
      members.delete('Bearer ' + account.accessToken);
      sessionIsolation = undefined;
      assistanceEntry = undefined;
    }
  });
}

for (const [locale, copy] of Object.entries(assistanceLabels)) {
  test(`${locale} 회원이 게시 안내에서 다시 연 위젯은 이전 조회와 겹쳐도 같은 상담을 복원한다`, async () => {
    const labels = cases[locale];
    const token = `synthetic-guide-reopen-${locale}`;
    const inquiry = 'Previously saved synthetic inquiry.';
    const member = {
      status: 'WAITING_AGENT',
      history: [shipmentMessage(1, 'CUSTOMER', inquiry)],
      writes: [],
    };
    const refresh = {
      arrived: Promise.withResolvers(),
      release: Promise.withResolvers(),
      finished: Promise.withResolvers(),
    };
    assistanceEntry = {
      guide: {
        locale,
        publishedAt: '2026-12-01T00:00:00Z',
        deliveryPeriodText: 'Synthetic delivery guide.',
        exchangeReturnText: 'Synthetic return guide.',
      },
      refresh,
    };
    members.set('Bearer ' + token, member);
    const context = await browser.newContext({
      viewport: { width: 390, height: 740 },
      serviceWorkers: 'block',
    });
    context.setDefaultTimeout(7_000);
    const termsPath = labels.prefix + '/terms';
    const careUrl = origin + labels.prefix + '/customer-care';
    const requests = [];
    try {
      await context.route('**/*', (route) =>
        new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
      );
      await context.addCookies([
        { url: origin, name: 'cf_at', value: token, httpOnly: true, sameSite: 'Lax' },
      ]);
      const page = await context.newPage();
      page.on('request', (request) => {
        const url = new URL(request.url());
        if (url.pathname.startsWith(supportPrefix))
          requests.push([request.method(), url.pathname + url.search]);
      });
      const footer = page.getByRole('contentinfo');
      const careLink = footer.getByRole('link', { name: labels.care, exact: true });
      const guide = page.getByRole('region', { name: copy.heading, exact: true });
      const entry = guide.getByRole('button', { name: copy.member, exact: true });
      const dialog = page.getByRole('dialog', { name: labels.dialog, exact: true });
      const history = dialog.getByRole('list', { name: labels.history, exact: true });
      const input = dialog.getByRole('textbox', { name: labels.input, exact: true });
      const close = dialog.getByRole('button', { name: labels.close, exact: true });
      const waiting = dialog.getByText(shipmentLabels[locale].waiting, { exact: true });
      const stored = history.getByText(inquiry, { exact: true });

      assert.equal((await page.goto(origin + termsPath)).status(), 200);
      await careLink.click();
      await page.waitForURL(careUrl);
      assert.deepEqual(requests, []);
      await tabTo(page, entry, 'Tab');
      await page.keyboard.press('Enter');
      await stored.waitFor();
      await waiting.waitFor();
      assert.ok(await isFocused(close));
      const topic = dialog.getByRole('button', { name: labels.topic, exact: true });
      await tabTo(page, topic, 'Tab', dialog);
      await page.keyboard.press('Enter');
      assert.ok(await isFocused(input));
      assert.equal(await input.inputValue(), labels.draft);
      await page.keyboard.press('Escape');
      await dialog.waitFor({ state: 'hidden' });
      assert.ok(await isFocused(entry));

      await footer.locator(`a[href="${termsPath}"]`).click();
      await page.waitForURL(origin + termsPath);
      await careLink.click();
      await page.waitForURL(careUrl);
      assert.equal(requests.length, 2);
      await entry.click();
      await stored.waitFor();
      await waiting.waitFor();
      assert.equal(await input.inputValue(), labels.draft);

      const previous = page.waitForRequest(
        (request) => request.url() === `${origin}${messages}?cursor=1`,
      );
      await dialog.getByRole('button', { name: copy.refresh, exact: true }).click();
      const previousRead = await previous;
      await waitForFixture(refresh.arrived, '기존 상담 이력의 조회 도착 시간 초과');
      const canceled = page.waitForEvent('requestfailed', (request) => request === previousRead);
      void canceled.catch(() => {});
      const resumed = page.waitForRequest(
        (request) => request.method() === 'POST' && request.url() === origin + conversations,
      );
      void resumed.catch(() => {});
      // 브라우저의 닫기 이벤트가 전달되기 전에 같은 게시 안내 버튼을 누른다.
      await entry.evaluate((button) => {
        document.querySelector('dialog[open]').close();
        button.click();
      });
      await resumed;
      await stored.waitFor();
      await waiting.waitFor();
      assert.equal(await history.getByRole('listitem').count(), 1);
      assert.equal(await input.inputValue(), labels.draft);
      assert.ok(await isFocused(close));
      assert.equal((await canceled).failure()?.errorText, 'net::ERR_ABORTED');
      refresh.release.resolve();
      await waitForFixture(refresh.finished, '이전 상담 이력의 지연 응답 종료 시간 초과');
      assert.equal(await dialog.getByRole('alert').count(), 0);
      assert.equal(await stored.count(), 1);
      assert.deepEqual(requests, [
        ['POST', conversations],
        ['GET', messages + '?cursor=0'],
        ['POST', conversations],
        ['GET', messages + '?cursor=0'],
        ['GET', detail],
        ['GET', messages + '?cursor=1'],
        ['POST', conversations],
        ['GET', messages + '?cursor=0'],
      ]);
      assert.deepEqual(member.writes, []);
      await page.keyboard.press('Escape');
      await dialog.waitFor({ state: 'hidden' });
      assert.ok(await isFocused(entry));
    } finally {
      refresh.release.resolve();
      await context.close();
      members.delete('Bearer ' + token);
      assistanceEntry = undefined;
    }
  });
}

test('다른 탭 로그인 전후 상담 표시와 대기·이력 격리', { timeout: 60_000 }, async () => {
  const labels = cases.en;
  const careUrl = origin + '/en/customer-care';
  const loginUrl = origin + '/en/login?next=%2Fcustomer-care';
  const guestLoginText = 'Sign in to chat with support';
  const draft = 'Synthetic draft for the first member.';
  const lateReply = 'Synthetic late reply for the first member.';
  const makeAccount = (id, name, status, content) => ({
    id,
    email: name + '@example.test',
    accessToken: 'synthetic-access-' + name,
    refreshToken: 'synthetic-refresh-' + name,
    status,
    history: [{ seq: 1, authorType: 'CUSTOMER', content }],
  });
  const first = makeAccount('224', 'first-member', 'WAITING_AGENT', 'First member inquiry.');
  const second = makeAccount('225', 'second-member', 'AI_ACTIVE', 'Second member inquiry.');
  const authCalls = [];
  const supportCalls = [];
  const browserSupportCalls = [];
  const logout = latch();
  const observerRefresh = latch();
  const historyRead = { ...latch(), finished: Promise.withResolvers() };
  const password = 'fixture-only-password';
  sessionIsolation = {
    first,
    accounts: [first, second],
    password,
    authCalls,
    supportCalls,
    logout,
    historyRead,
  };
  const context = await browser.newContext({ serviceWorkers: 'block' });

  try {
    await context.route('**/*', (route) => {
      const request = route.request();
      const url = new URL(request.url());
      if (url.origin !== origin) return route.abort();
      if (url.pathname.startsWith(supportPrefix)) {
        browserSupportCalls.push([request.method(), url.pathname + url.search]);
      }
      return route.continue();
    });
    await context.routeWebSocket('**/*', (route) => route.close());
    // BE 계약의 쿠키 이름을 합성 대조용으로만 쓴다. 현재 FE에는 비회원 발급/이력 구현이 없다.
    await context.addCookies([
      {
        url: origin,
        name: 'cf_gs',
        value: 'synthetic-unused-guest',
        httpOnly: true,
        sameSite: 'Lax',
      },
    ]);
    const page = await context.newPage();
    const authPage = await context.newPage();
    page.setDefaultTimeout(10_000);
    authPage.setDefaultTimeout(10_000);

    async function assertSessionCookies(openPage, account) {
      const actual = (await context.cookies(origin)).filter(({ name }) =>
        ['cf_at', 'cf_rt'].includes(name),
      );
      if (account) {
        assert.deepEqual(
          actual
            .sort((left, right) => left.name.localeCompare(right.name))
            .map(({ name, value, httpOnly, sameSite }) => [name, value, httpOnly, sameSite]),
          [
            ['cf_at', account.accessToken, true, 'Lax'],
            ['cf_rt', account.refreshToken, true, 'Lax'],
          ],
        );
      } else {
        assert.deepEqual(actual, []);
      }
      assert.doesNotMatch(
        await openPage.evaluate(() => document.cookie),
        /(?:^|;\s*)(?:cf_at|cf_rt|cf_gs)=/,
      );
    }

    async function signIn(openPage, account) {
      await openPage.getByRole('link', { name: guestLoginText, exact: true }).click();
      await openPage.waitForURL(loginUrl);
      await openPage.getByRole('textbox', { name: 'Email', exact: true }).fill(account.email);
      await openPage.getByLabel('Password', { exact: true }).fill(password);
      const [response] = await Promise.all([
        openPage.waitForResponse(
          (reply) => reply.url() === origin + loginPath && reply.request().method() === 'POST',
        ),
        openPage.getByRole('button', { name: 'Sign in', exact: true }).click(),
      ]);
      assert.equal(response.status(), 200);
      assert.equal((await response.json()).dataBody, null);
      await openPage.waitForURL(careUrl);
      await openPage.getByRole('button', { name: labels.entry, exact: true }).waitFor();
      await openPage.getByText(labels.faqEmpty, { exact: true }).waitFor();
      await assertSessionCookies(openPage, account);
    }

    const entry = page.getByRole('button', { name: labels.entry, exact: true });
    const floatingLauncher = page.getByRole('button', {
      name: labels.dialog,
      exact: true,
      includeHidden: true,
    });
    const observerGuestLink = page.getByRole('link', { name: guestLoginText, exact: true });
    const dialog = page.getByRole('dialog', { name: labels.dialog, exact: true });
    const dialogInDom = page.getByRole('dialog', {
      name: labels.dialog,
      exact: true,
      includeHidden: true,
    });
    const input = dialog.getByRole('textbox', { name: labels.input, exact: true });
    const refresh = dialog.getByRole('button', { name: 'Refresh conversation', exact: true });
    const history = dialog.getByRole('list', { name: labels.history, exact: true });
    const waiting = dialog.getByText(shipmentLabels.en.waiting, { exact: true });
    const firstText = first.history[0].content;
    const secondText = second.history[0].content;

    assert.equal((await page.goto(careUrl)).status(), 200);
    await page.getByRole('heading', { name: labels.care, exact: true }).waitFor();
    await page.getByText(labels.faqEmpty, { exact: true }).waitFor();
    assert.equal(await entry.count(), 0);
    assert.equal(await dialogInDom.count(), 0);
    await assertSessionCookies(page);
    assert.deepEqual(browserSupportCalls, []);
    assert.deepEqual(supportCalls, []);

    await signIn(page, first);
    await floatingLauncher.waitFor();
    let observerDocumentRequests = 0;
    page.on('request', (request) => {
      if (request.resourceType() === 'document' && request.frame() === page.mainFrame()) {
        observerDocumentRequests += 1;
      }
    });
    await entry.click();
    await waiting.waitFor();
    await history.getByText(firstText, { exact: true }).waitFor();
    await input.fill(draft);

    // Gate the old member's REST response and the real logout independently.
    first.history.push({ seq: 2, authorType: 'AGENT', content: lateReply });
    const oldReadUrl = origin + conversations + '/' + first.id + '/messages?cursor=1';
    await refresh.click();
    await waitForFixture(
      historyRead.arrived,
      '이전 회원의 보류 대상 이력 요청이 도착하지 않았습니다.',
    );
    assert.equal((await authPage.goto(careUrl)).status(), 200);
    await authPage.getByRole('button', { name: 'Open menu', exact: true }).click();
    const [canceled] = await Promise.all([
      page.waitForEvent('requestfailed', { predicate: (request) => request.url() === oldReadUrl }),
      waitForFixture(logout.arrived, '실제 로그아웃 요청이 도착하지 않았습니다.'),
      authPage.getByRole('button', { name: 'Sign out', exact: true }).click(),
    ]);
    await dialogInDom.waitFor({ state: 'detached' });
    assert.equal(canceled.failure()?.errorText, 'net::ERR_ABORTED');
    assert.equal(await page.getByText(firstText, { exact: true }).count(), 0);
    assert.equal(await page.getByText(shipmentLabels.en.waiting, { exact: true }).count(), 0);
    await assertSessionCookies(authPage, first);

    await page.route(careUrl + '**', async (route) => {
      if (route.request().headers().rsc === '1') {
        observerRefresh.arrived.resolve();
        await observerRefresh.release.promise;
      }
      return route.fallback();
    });
    const logoutResponse = authPage.waitForResponse(
      (reply) => reply.url() === origin + logoutPath && reply.request().method() === 'POST',
    );
    logout.release.resolve();
    const reply = await logoutResponse;
    assert.equal(reply.status(), 200);
    assert.equal((await reply.json()).dataBody, null);
    await waitForFixture(
      observerRefresh.arrived,
      '다른 탭의 서버 세션 갱신이 시작되지 않았습니다.',
    );
    await page.evaluate(
      () => new Promise((done) => requestAnimationFrame(() => requestAnimationFrame(done))),
    );
    assert.equal(await floatingLauncher.count(), 0);
    assert.equal(await dialogInDom.count(), 0);
    observerRefresh.release.resolve();

    const loggedOutSupportCount = browserSupportCalls.length;
    await authPage.waitForURL(origin + '/en');
    await assertSessionCookies(authPage);
    assert.equal((await authPage.goto(careUrl)).status(), 200);
    await authPage.getByRole('link', { name: guestLoginText, exact: true }).waitFor();
    assert.equal(
      await authPage.getByRole('button', { name: labels.entry, exact: true }).count(),
      0,
    );
    assert.equal(await authPage.getByText(firstText, { exact: true }).count(), 0);
    await observerGuestLink.waitFor();
    await floatingLauncher.waitFor({ state: 'detached' });
    assert.equal(await entry.count(), 0);

    assert.equal(browserSupportCalls.length, loggedOutSupportCount);
    await signIn(authPage, second);
    await observerGuestLink.waitFor({ state: 'detached' });
    await entry.waitFor();
    await floatingLauncher.waitFor();
    assert.equal(observerDocumentRequests, 0);
    assert.equal(browserSupportCalls.length, loggedOutSupportCount);
    await entry.click();
    await history.getByText(secondText, { exact: true }).waitFor();
    historyRead.release.resolve();
    await waitForFixture(historyRead.finished, '보류한 이전 회원 이력 응답이 끝나지 않았습니다.');
    await page.evaluate(() => new Promise((done) => requestAnimationFrame(done)));
    assert.equal(await history.getByRole('listitem').count(), 1);
    await history.getByText(secondText, { exact: true }).waitFor();
    assert.equal(await waiting.count(), 0);
    assert.equal(await input.inputValue(), '');
    assert.equal(await page.getByText(lateReply, { exact: true }).count(), 0);

    assert.deepEqual(authCalls, [
      ['login', first.id],
      ['logout', first.id],
      ['login', second.id],
    ]);
    assert.deepEqual(
      supportCalls.filter(([id]) => id === second.id),
      [
        [second.id, 'POST', conversations],
        [second.id, 'GET', conversations + '/' + second.id + '/messages?cursor=0'],
      ],
    );
    assert.ok(
      supportCalls.every(([id, , path]) => {
        if (id !== first.id && id !== second.id) return false;
        const owned = conversations + '/' + id;
        return path === conversations || path === owned || path.startsWith(owned + '/messages?');
      }),
      'Only authenticated support requests for the corresponding member may reach the gateway.',
    );
  } finally {
    logout.release.resolve();
    observerRefresh.release.resolve();
    historyRead.release.resolve();
    await context.close();
    members.delete('Bearer ' + first.accessToken);
    members.delete('Bearer ' + second.accessToken);
    sessionIsolation = undefined;
  }
});

const publicGuideLabels = {
  ko: {
    heading: '고객 안내',
    search: '고객 안내 검색',
    oneMatch: '1개 안내를 찾았습니다.',
    delivery: '합성 배송 안내입니다.',
  },
  en: {
    heading: 'Customer guides',
    search: 'Search customer guides',
    oneMatch: 'Search results (1)',
    delivery: 'Synthetic delivery guide.',
  },
};

for (const [locale, copy] of Object.entries(publicGuideLabels)) {
  test(`${locale} 공개 고객 안내의 해시 이동이 검색에서 숨긴 게시 안내를 복원한다`, async () => {
    const careUrl = origin + cases[locale].prefix + '/customer-care';
    const exchangeText = quickActionLabels[locale].published;
    publicGuide = {
      locale,
      publishedAt: '2026-12-01T00:00:00Z',
      deliveryPeriodText: (copy.delivery + '\n').repeat(45),
      exchangeReturnText: (exchangeText + '\n').repeat(45),
    };
    const context = await browser.newContext({
      viewport: { width: 390, height: 740 },
      serviceWorkers: 'block',
    });

    try {
      await context.route('**/*', (route) =>
        new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
      );
      const page = await context.newPage();
      page.setDefaultTimeout(7_000);
      const guide = page.getByRole('region', { name: copy.heading, exact: true });
      const search = guide.getByRole('searchbox', { name: copy.search, exact: true });
      const delivery = guide.locator('#delivery-period');
      const exchange = guide.locator('#exchange-return');
      const exchangeBody = guide.getByText(exchangeText);
      const exchangeLink = guide.locator('a[href="#exchange-return"]');
      const deliveryLink = guide.locator('a[href="#delivery-period"]');

      async function waitForHeading(id) {
        await page.waitForFunction((targetId) => {
          const heading = document.getElementById(targetId);
          if (!heading || document.activeElement !== heading) return false;
          const box = heading.getBoundingClientRect();
          return (
            box.top >= document.querySelector('header').getBoundingClientRect().bottom &&
            box.bottom <= window.innerHeight
          );
        }, id);
      }

      async function changeFragment(id) {
        await page.evaluate(
          (fragment) =>
            new Promise((done) => {
              window.addEventListener(
                'hashchange',
                () => requestAnimationFrame(() => requestAnimationFrame(done)),
                { once: true },
              );
              window.location.hash = fragment;
            }),
          id,
        );
      }

      async function assertSearch(query = copy.delivery) {
        const [matchingLink, otherLink] =
          query === copy.delivery ? [deliveryLink, exchangeLink] : [exchangeLink, deliveryLink];
        assert.equal(await search.inputValue(), query);
        assert.equal(await guide.getByRole('status').textContent(), copy.oneMatch);
        assert.equal(await matchingLink.count(), 1);
        assert.equal(await otherLink.count(), 0);
      }

      assert.equal((await page.goto(careUrl + '#exchange-return')).status(), 200);
      await waitForHeading('exchange-return');
      await deliveryLink.click();
      await page.waitForURL(careUrl + '#delivery-period');
      await waitForHeading('delivery-period');

      // 링크를 누른 뒤 hashchange 가 오기 전에 검색창으로 옮긴 초점은 그대로 둔다.
      await search.evaluate(
        (input) =>
          new Promise((done, fail) => {
            let moved = false;
            window.addEventListener(
              'hashchange',
              () => {
                if (!moved) fail(new Error('hashchange arrived before the focus moved.'));
                requestAnimationFrame(() => requestAnimationFrame(done));
              },
              { once: true, capture: true },
            );
            document.querySelector('a[href="#exchange-return"]').click();
            // 클릭을 화면에 반영한 뒤, hashchange 작업이 돌기 전이다.
            queueMicrotask(() => {
              input.focus();
              moved = true;
            });
          }),
      );
      assert.ok(await isFocused(search));
      await deliveryLink.click();
      await page.waitForURL(careUrl + '#delivery-period');
      await waitForHeading('delivery-period');

      await search.fill(copy.delivery);
      await exchange.waitFor({ state: 'detached' });
      assert.ok(await isFocused(search));
      await assertSearch();

      await page.goBack();
      await page.waitForURL(careUrl + '#exchange-return');
      await waitForHeading('exchange-return');
      await exchangeBody.waitFor();
      await assertSearch();

      await search.fill(exchangeText);
      await delivery.waitFor({ state: 'detached' });
      assert.ok(await isFocused(search));
      await page.goForward();
      await page.waitForURL(careUrl + '#delivery-period');
      await waitForHeading('delivery-period');
      await guide.getByText(copy.delivery).waitFor();
      await assertSearch(exchangeText);

      await search.fill(copy.delivery);
      await exchange.waitFor({ state: 'detached' });
      await changeFragment('%65xchange-return');
      await waitForHeading('exchange-return');
      await assertSearch();

      await changeFragment('%invalid');
      assert.ok(await isFocused(exchange));
      await exchangeBody.waitFor();
      await assertSearch();

      await search.focus();
      await changeFragment('unknown-guide');
      await exchange.waitFor({ state: 'detached' });
      assert.equal(await exchangeBody.count(), 0);
      assert.ok(await isFocused(search));
      await assertSearch();

      publicGuide.exchangeReturnText = null;
      await page.goto('about:blank');
      assert.equal((await page.goto(careUrl + '#delivery-period')).status(), 200);
      await waitForHeading('delivery-period');
      await search.fill(copy.delivery);
      await changeFragment('exchange-return');
      assert.equal(await exchange.count(), 0);
      assert.equal(await exchangeBody.count(), 0);
      assert.ok(await isFocused(search));
      await assertSearch();
    } finally {
      await context.close();
      publicGuide = undefined;
    }
  });
}
