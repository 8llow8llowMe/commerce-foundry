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
import { resolve } from 'node:path';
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
const conversations = '/api/v1/support/conversations';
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
    rows: [
      ['CUSTOMER', '나', '합성 문의입니다.'],
      ['AGENT', '상담원', '합성 답변입니다.'],
      ['AI', '상대방', '합성 안내입니다.'],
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
    rows: [
      ['CUSTOMER', 'You', 'Synthetic inquiry.'],
      ['AGENT', 'Support agent', 'Synthetic reply.'],
      ['AI', 'Other participant', 'Synthetic guidance.'],
    ],
  },
};

function respond(res, dataBody, status = 200) {
  res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  res.end(
    JSON.stringify({
      dataHeader:
        status === 503 ? { success: false, resultCode: 'GATEWAY_002' } : { success: status < 400 },
      dataBody,
    }),
  );
}

async function readBody(req) {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  return JSON.parse(Buffer.concat(chunks));
}

const members = new Map();
const gateway = createServer(async (req, res) => {
  try {
    const url = new URL(req.url, origin);
    if (url.pathname === '/api/v1/store/profile') return respond(res, profile);
    if (!url.pathname.startsWith(conversations)) return respond(res, null, 404);

    const member = members.get(req.headers.authorization);
    if (!member) return respond(res, null, 401);
    switch (`${req.method} ${url.pathname}`) {
      case `POST ${conversations}`:
        return respond(res, conversation);
      case `GET ${detail}`:
        return respond(res, conversation);
      case `GET ${messages}`: {
        const cursor = Number(url.searchParams.get('cursor'));
        const page = member.history.filter(({ seq }) => seq > cursor);
        return respond(res, {
          messages: page,
          hasNext: false,
          nextCursor: page.at(-1)?.seq ?? cursor,
          lastSeq: member.history.at(-1).seq,
        });
      }
      case `POST ${messages}`: {
        const { content } = await readBody(req);
        member.writes.push(content);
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

let runtime;
let storefront;
let browser;
before(async () => {
  gateway.listen(0, loopback);
  await once(gateway, 'listening');
  const app = resolve(import.meta.dirname, '../../..');
  runtime = await mkdtemp(resolve(tmpdir(), 'cf-support-keyboard-'));
  // 실행에 필요한 정적 자산을 테스트 전용 복사본에 배치한다.
  await cp(resolve(app, '.next/standalone'), runtime, { recursive: true, verbatimSymlinks: true });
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
