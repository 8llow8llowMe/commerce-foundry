// 빌드한 어드민을 GATEWAY_URL=http://127.0.0.1:1로 실행한 뒤 frontend/에서 실행한다.
// ADMIN_HELP_TEST_ORIGIN=http://127.0.0.1:3211 node --test browser-tests/admin-order-payment-help.test.mjs
// NODE_PATH에서 playwright-core, CHROMIUM_PATH에서 로컬 Chromium을 읽는다.
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { test } from 'node:test';
import {
  PERMANENT,
  READ_PATH as RECONCILIATIONS,
} from '../apps/admin/src/components/payment/refund-reconciliation-browser-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const origin = new URL(process.env.ADMIN_HELP_TEST_ORIGIN ?? 'http://127.0.0.1:3211');
assert.equal(origin.protocol, 'http:');
assert.equal(origin.hostname, '127.0.0.1');

const ORDERS = '/api/v1/admin/orders';
const CLAIMS = '/api/v1/admin/claims';
const PAYMENTS = '/api/v1/admin/payments';
const SETTLEMENTS = '/api/v1/admin/settlements';
const timestamp = '2026-01-02T01:00:00Z';
const money = { amount: 93000, currency: 'KRW' };
const label = (code, name) => ({ code, name, description: name });
const paid = label('PAID', '결제 완료');
const preparing = label('PREPARING', '상품 준비중');
const listOrder = {
  orderId: '42',
  memberId: '10',
  status: paid,
  orderName: '합성 주문',
  totalAmount: money.amount,
  currency: money.currency,
  recipientName: '샘*',
  createdAt: timestamp,
  paymentDueAt: timestamp,
};
const detail = {
  ...listOrder,
  nextStatuses: [preparing],
  items: [],
  amounts: { itemsAmount: money, shippingFee: { ...money, amount: 0 }, totalAmount: money },
  shippingAddress: {
    recipientName: '샘*',
    recipientPhone: '****',
    countryCode: 'KR',
    postalCode: null,
    addressLine1: '샘플 주소',
    addressLine2: null,
    city: null,
    stateProvince: null,
    deliveryMemo: null,
  },
  histories: [],
};
const claim = {
  claimId: '74',
  orderId: '45',
  type: label('CANCELLATION', '취소'),
  status: label('REFUND_FAILED', '환불 실패'),
  expectedRefund: money,
  requestedAt: timestamp,
  items: [],
  recovery: {
    situation: label('REFUND_REJECTED', '결제사 환불 거절'),
    nextAutomaticAttemptAt: null,
    retryable: false,
    refundConfirmable: true,
    completable: false,
    cancellationRejectable: true,
    lastDecision: null,
    version: 1,
  },
  returnApproval: null,
  returnDecision: null,
};
const rejectedClaim = {
  ...claim,
  claimId: PERMANENT.claimId,
  orderId: PERMANENT.orderId,
  status: label('REJECTED', '거절'),
  recovery: {
    ...claim.recovery,
    situation: label('NO_ACTION', '처리할 일 없음'),
    refundConfirmable: false,
    cancellationRejectable: false,
  },
};
const retryClaim = {
  ...claim,
  claimId: '76',
  orderId: '46',
  recovery: {
    ...claim.recovery,
    situation: label('REFUND_UNCONFIRMED', '환불 결과 미확인'),
    retryable: true,
    refundConfirmable: false,
    cancellationRejectable: false,
  },
};
const returnClaim = {
  ...claim,
  claimId: '75',
  orderId: '47',
  type: label('RETURN', '반품'),
  status: label('REQUESTED', '접수'),
  recovery: {
    ...claim.recovery,
    situation: label('NO_ACTION', '처리할 일 없음'),
    refundConfirmable: false,
    cancellationRejectable: false,
  },
  returnDecision: {
    approvable: true,
    rejectable: true,
    reason: null,
    defaultFault: label('SELLER', '판매자 귀책'),
    refundByFault: [{ fault: label('SELLER', '판매자 귀책'), amount: money }],
  },
};
const payment = {
  paymentId: '52',
  orderId: '43',
  status: label('UNKNOWN', '결제 확인 중'),
  amount: money,
  method: null,
  unknownReason: label('TIMEOUT', '승인 응답 시간 초과'),
  orderSynced: false,
  orderSyncFailureCode: null,
  createdAt: timestamp,
  updatedAt: timestamp,
  approvalStartedAt: timestamp,
  approvedAt: null,
};
const paidPayment = {
  ...payment,
  paymentId: '53',
  orderId: claim.orderId,
  status: label('DONE', '결제 완료'),
  unknownReason: null,
  orderSynced: true,
  approvedAt: timestamp,
};
const resultPage = (contents) => ({
  contents,
  page: 0,
  size: 20,
  totalElements: contents.length,
  totalPages: contents.length ? 1 : 0,
});
const reads = new Map([
  ['/api/v1/admin/onboarding/me', { tours: [], tasks: [] }],
  ['/api/v1/admin/notifications/unread-count', { count: 0 }],
  ['/api/v1/admin/notifications', resultPage([])],
  [ORDERS, resultPage([listOrder])],
  [`${ORDERS}/42`, detail],
  [
    `${ORDERS}/43`,
    { ...detail, orderId: '43', status: label('PENDING_PAYMENT', '결제 대기'), nextStatuses: [] },
  ],
  [
    `${ORDERS}/44`,
    {
      ...detail,
      orderId: '44',
      status: label('SHIPPING', '배송 중'),
      nextStatuses: [label('DELIVERED', '배송 완료')],
    },
  ],
  [
    `${ORDERS}/${claim.orderId}`,
    {
      ...detail,
      orderId: claim.orderId,
      status: label('CANCEL_REQUESTED', '취소 요청'),
      nextStatuses: [],
    },
  ],
  [CLAIMS, resultPage([claim])],
  [`${CLAIMS}/${claim.claimId}`, claim],
  [`${CLAIMS}/${rejectedClaim.claimId}`, rejectedClaim],
  [`${CLAIMS}/${retryClaim.claimId}`, retryClaim],
  [`${CLAIMS}/${returnClaim.claimId}`, returnClaim],
  [PAYMENTS, resultPage([paidPayment, payment])],
  [RECONCILIATIONS, resultPage([PERMANENT])],
  [SETTLEMENTS, []],
  [`${SETTLEMENTS}/mismatches`, resultPage([])],
]);

const button = (scope, name) => scope.getByRole('button', { name, exact: true });
const heading = (scope, name) => scope.getByRole('heading', { name, exact: true });
const link = (scope, name) => scope.getByRole('link', { name, exact: true });
const main = (page) => page.getByRole('main');
const help = (page) => page.getByRole('region', { name: '도움말' });

async function openHelp(page, title) {
  await button(page, '도움말').click();
  await heading(help(page), title).waitFor();
}

async function finishTour(page, steps, copy = {}) {
  await button(help(page), '이 화면 안내 다시 보기').click();
  for (const [index, title] of steps.entries()) {
    const guide = page.getByRole('dialog', { name: title, exact: true });
    await guide.waitFor();
    if (copy[title]) await guide.getByText(copy[title]).waitFor();
    await button(guide, index === steps.length - 1 ? '마치기' : '다음').click();
  }
  await page.locator('.driver-popover').waitFor({ state: 'hidden' });
}

async function startSample(page, name) {
  const scenario = main(page)
    .getByRole('listitem')
    .filter({ has: heading(page, name) });
  await button(scenario, '이 연습 시작').click();
  await button(page, '주문 확인').click();
}

test(
  '주문·결제·클레임 가이드와 샘플 주문은 실제 업무 요청을 보내지 않는다 (#1414)',
  { timeout: 90_000 },
  async (t) => {
    const browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
      args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
    });
    t.after(() => browser.close());

    async function operator(subtest, role) {
      const context = await browser.newContext({
        reducedMotion: 'reduce',
        serviceWorkers: 'block',
      });
      subtest.after(() => context.close());
      await context.addInitScript(() => {
        localStorage.setItem(
          'cf_admin_tour_seen',
          JSON.stringify([
            'console-v1',
            'orders-v2',
            'order-detail-v2',
            'payments-v1',
            'claims-v1',
            'claim-detail-v2',
          ]),
        );
      });
      const principal = Buffer.from(JSON.stringify({ sub: '42', role })).toString('base64url');
      await context.addCookies([
        {
          name: 'cf_admin_at',
          value: `e30.${principal}.synthetic`,
          url: origin.origin,
          httpOnly: true,
        },
      ]);
      const forbidden = [];
      await context.route(/^https?:\/\//, (route) => {
        const request = route.request();
        const url = new URL(request.url());
        if (url.origin !== origin.origin || request.method() !== 'GET') {
          forbidden.push(`${request.method()} ${url.pathname}`);
          return route.abort();
        }
        if (!url.pathname.startsWith('/api/')) return route.continue();
        if (url.pathname === '/api/v1/admin/notifications/stream') {
          return route.fulfill({ contentType: 'text/event-stream', body: ': synthetic\n\n' });
        }
        if (!reads.has(url.pathname)) {
          forbidden.push(`예상하지 않은 GET ${url.pathname}`);
          return route.abort();
        }
        const orderId = url.searchParams.get('orderId');
        const dataBody =
          url.pathname === CLAIMS && orderId && orderId !== claim.orderId
            ? resultPage([])
            : reads.get(url.pathname);
        return route.fulfill({ json: { dataHeader: { success: true }, dataBody } });
      });
      await context.routeWebSocket('**/*', (socket) => {
        forbidden.push('WebSocket');
        return socket.close();
      });
      const page = await context.newPage();
      page.setDefaultTimeout(10_000);
      subtest.after(() => assert.deepEqual(forbidden, []));
      return { page };
    }

    await t.test('실제 주문 투어를 마친 뒤 샘플의 송장과 환불 결과를 확인한다', async (subtest) => {
      const { page } = await operator(subtest, 'OWNER');
      await page.goto(new URL('/orders', origin).href);
      const results = main(page).getByRole('table');
      await link(results, '합성 주문').waitFor();
      await page.getByLabel('주문 상태', { exact: true }).selectOption('PAID');
      const [result] = await Promise.all([
        page.waitForResponse((response) => {
          const url = new URL(response.url());
          return url.pathname === ORDERS && url.searchParams.get('status') === 'PAID';
        }),
        button(main(page), '검색').click(),
      ]);
      assert.equal(result.status(), 200);
      await openHelp(page, '주문');
      await finishTour(page, [
        '주문 찾기',
        '주문 고르기',
        '상태 일괄 변경 조건',
        '피킹 · 포장 검수 대상',
        '송장 일괄 등록 조건',
      ]);
      await link(results, '합성 주문').click();
      await heading(main(page), '현재 상태: 결제 완료').waitFor();
      await openHelp(page, '주문 상세');
      await link(help(page), '샘플 주문으로 연습하기').click();
      await page.waitForURL('**/practice');
      await startSample(page, '주문 준비 → 송장 입력');
      await button(page, '상품 준비중으로 바꾸기').click();
      await page.getByLabel('택배사', { exact: true }).selectOption({ index: 1 });
      await page.getByLabel('송장 번호 (연습용)').fill('PRACTICE-1414');
      await button(page, '송장 등록').click();
      await main(page).getByText('연습 완료 · 주문 준비 → 송장 입력', { exact: true }).waitFor();
      await main(page)
        .getByText(/송장: .*PRACTICE-1414/)
        .waitFor();
      await button(page, '다른 연습 고르기').click();
      await startSample(page, '주문 취소 → 환불 결과');
      await page.getByLabel(/^취소 사유/).fill('합성 연습');
      await button(page, '주문 취소').click();
      await button(page, '환불 결과 보기').click();
      await main(page)
        .getByText(/환불 결과\(연습\):/)
        .waitFor();
    });

    await t.test(
      '결제 대기·배송 중·권한 부족에서 지원하지 않는 처리를 제안하지 않는다',
      async (subtest) => {
        const { page } = await operator(subtest, 'STAFF');
        for (const [id, status] of [
          ['43', '결제 대기'],
          ['44', '배송 중'],
        ]) {
          await page.goto(new URL(`/orders/${id}`, origin).href);
          await heading(main(page), `현재 상태: ${status}`).waitFor();
          assert.equal(await main(page).locator('[data-tour="order-shipment"]').count(), 0);
          await openHelp(page, '주문 상세');
          await help(page)
            .getByText('상품 준비중 주문의 송장 등록 조건', { exact: true })
            .waitFor();
          await finishTour(page, ['현재 상태', '상태 변경 가능 여부', '상태 이력'], {
            '상태 변경 가능 여부': /권한이 없거나 바꿀 수 있는 상태가 없으면 조회만/,
          });
        }
        await page.goto(new URL(`/claims/${claim.claimId}`, origin).href);
        await heading(main(page), '처리 상황').waitFor();
        await openHelp(page, '클레임 상세');
        await help(page).getByText('대표 관리자 결정 조건', { exact: true }).waitFor();
        assert.equal(await button(page, '환불 완료로 확정').count(), 0);
        assert.equal(await button(page, '취소 거절').count(), 0);
        assert.equal(await link(main(page), '이 주문의 결제 기록 보기').count(), 0);
        await page.goto(new URL('/claims/75', origin).href);
        await heading(main(page), '반품 결정').waitFor();
        await main(page)
          .getByText(/반품 승인 · 거절은 주문 관리 권한/)
          .waitFor();
        assert.equal(await button(main(page), '반품 승인').count(), 0);
      },
    );

    await t.test(
      '결제·대사·클레임의 연결과 각 결과 상태를 확인하고 정산 가이드를 읽는다',
      async (subtest) => {
        const { page } = await operator(subtest, 'OWNER');
        await page.goto(new URL('/payments', origin).href);
        await main(page).getByText('사유: 승인 응답 시간 초과').waitFor();
        await main(page).getByText('미수신', { exact: true }).waitFor();
        await openHelp(page, '결제 확인');
        await page.keyboard.press('Escape');
        await link(main(page).getByRole('table'), claim.orderId).click();
        await page.waitForURL(`**/orders/${claim.orderId}`);
        await heading(main(page), '현재 상태: 취소 요청').waitFor();
        await link(main(page), `클레임 ${claim.claimId}`).click();
        await page.waitForURL(`**/claims/${claim.claimId}`);
        await heading(main(page), '처리 상황').waitFor();
        await button(main(page), '환불 완료로 확정').waitFor();
        await openHelp(page, '클레임 상세');
        await finishTour(
          page,
          ['접수 내용', '접수 항목', '처리 상황', '대표 관리자 결정 조건', '반품 결정 가능 여부'],
          {
            '대표 관리자 결정 조건': /외부에서 이미 진행한 환불을 기록/,
          },
        );
        await page.clock.setFixedTime(new Date('2026-01-03T01:00:00Z'));
        await page.goto(new URL('/claims/76', origin).href);
        await button(main(page), '다시 시도').waitFor();
        assert.equal(
          await main(page)
            .getByText(/지났습니다/)
            .count(),
          0,
        );
        await openHelp(page, '클레임 상세');
        await finishTour(
          page,
          ['접수 내용', '접수 항목', '처리 상황', '다시 시도 권한과 조건', '반품 결정 가능 여부'],
          {
            '다시 시도 권한과 조건': /같은 클레임의 처리를 재시도/,
          },
        );
        await page.goto(new URL('/payments', origin).href);
        await link(main(page), '수동 환불 대사').click();
        await page.getByText('수동 환불 대사 확인 가이드', { exact: true }).click();
        await main(page)
          .getByText(/“영구 불일치”는 현재 페이지에만/)
          .waitFor();
        await link(main(page), '영구 불일치').click();
        await main(page).getByText('이 페이지의 영구 불일치 1건').waitFor();
        await link(main(page), PERMANENT.claimId).click();
        await heading(main(page), '취소 · 거절').waitFor();
        assert.equal(await button(main(page), '환불 완료로 확정').count(), 0);
        await page.goto(new URL('/claims/75', origin).href);
        await button(main(page), '반품 승인').waitFor();
        await openHelp(page, '클레임 상세');
        await finishTour(page, ['접수 내용', '접수 항목', '반품 결정 가능 여부'], {
          '반품 결정 가능 여부': /승인하면 환불과 필요한 재고 복원이 이어지고/,
        });
        await page.goto(new URL('/settlements', origin).href);
        await page.getByText('정산 조회 가이드', { exact: true }).click();
        await main(page)
          .getByText(/실제 입금은 수취 계좌 거래 내역과 대조/)
          .waitFor();
        await heading(main(page), '일별 정산 요약').waitFor();
        await heading(main(page), '대사 불일치').waitFor();
      },
    );
  },
);
