import { once } from 'node:events';
import { createServer } from 'node:http';

export const LOOPBACK = '127.0.0.1';
export const PAGE_PATH = '/stocks/reorder-suggestions';
export const LIST_TARGET = '/api/v1/admin/stocks/reorder-suggestions?page=0&size=20';
export const EXPLANATION_TARGET = '/api/v1/admin/stocks/reorder-suggestions/explanations';
export const EXPLANATION_OPERATOR_HEADER = 'x-cf-reorder-explanation-operator';
export const OWNER_ID = '229103';
export const SKU_ID = '229201';
export const SETTING_TARGET = `/api/v1/admin/stocks/${SKU_ID}/reorder-setting`;
export const ONBOARDING_PATH = '/api/v1/admin/onboarding/me';

const operatorIds = { ADMIN: '229101', MANAGER: '229102', OWNER: OWNER_ID };

export function adminCookie(origin, role = 'ADMIN') {
  const claims = Buffer.from(JSON.stringify({ sub: operatorIds[role], role })).toString(
    'base64url',
  );
  return {
    url: origin,
    name: 'cf_admin_at',
    value: `synthetic.${claims}.unsigned-fixture`,
    httpOnly: true,
    sameSite: 'Lax',
  };
}

const metadata = (code, name, description) => ({ code, name, description });
export const CALCULATED_AT = '2026-12-02T05:25:00.654321Z';
const recommendation = {
  skuId: SKU_ID,
  productId: '229301',
  productName: '합성 파우치',
  optionValueKey: '229401:229402',
  optionName: '색상: 남색 · 크기: M',
  availableQuantity: 41,
  netSoldQuantity: 886,
  effectiveDays: 20,
  daysOfCover: 0,
  leadTimeDays: 9,
  leadTimeSource: metadata('SKU', '상품별 납기', '이 상품 옵션에 입력한 납기를 썼습니다.'),
  incomingQuantity: null,
  reorderPointQuantity: 665,
  // 프런트 재계산을 검출할 수 있게 현재 산식과 다른 서버 고정값을 쓴다.
  recommendedQuantity: 1307,
  recentSoldQuantity: 328,
  previousSoldQuantity: 285,
  status: metadata(
    'REORDER_NOW',
    '지금 주문 필요',
    '입고까지 버틸 재고가 부족합니다. 추천 수량만큼 주문을 검토해 주세요.',
  ),
  uncertainties: [
    metadata(
      'INCOMING_UNKNOWN',
      '입고 예정 모름',
      '이미 주문해 기다리는 수량을 모르는 상태로 계산했습니다. 추천 수량이 많게 나올 수 있습니다.',
    ),
    metadata(
      'SHORT_HISTORY',
      '판매 기간 짧음',
      '등록된 지 오래되지 않아 짧은 기간의 판매로 계산했습니다.',
    ),
  ],
  explanation: null,
  explanationGeneratedAt: null,
};

const missingLeadTime = {
  skuId: '229202',
  productId: '229302',
  productName: '합성 수납함',
  optionValueKey: '',
  optionName: null,
  availableQuantity: 22,
  netSoldQuantity: 28,
  effectiveDays: 28,
  daysOfCover: 22,
  leadTimeDays: null,
  leadTimeSource: metadata('NONE', '납기 없음', '납기를 몰라 추천 수량을 계산하지 않았습니다.'),
  incomingQuantity: 3,
  reorderPointQuantity: null,
  recommendedQuantity: null,
  recentSoldQuantity: 8,
  previousSoldQuantity: 6,
  status: metadata(
    'LEAD_TIME_MISSING',
    '납기 입력 필요',
    '최근 판매가 있지만 납기를 몰라 수량을 계산하지 못했습니다. 납기를 입력해 주세요.',
  ),
  uncertainties: [],
  explanation: null,
  explanationGeneratedAt: null,
};

export function snapshot(contents = [recommendation, missingLeadTime]) {
  return {
    calculatedAt: CALCULATED_AT,
    stale: false,
    salesWindowDays: 28,
    defaultLeadTimeDays: null,
    safetyDays: 6,
    coverDays: 15,
    suggestions: {
      contents,
      page: 0,
      size: 20,
      totalElements: contents.length,
      totalPages: contents.length === 0 ? 0 : 1,
    },
  };
}

export function setting(leadTimeDays, incomingQuantity, updatedAt) {
  return {
    skuId: SKU_ID,
    configured: leadTimeDays !== null || incomingQuantity !== null,
    leadTimeDays,
    incomingQuantity,
    incomingUpdatedAt: incomingQuantity === null ? null : updatedAt,
    updatedAt,
  };
}

function respond(res, { status = 200, code = null, dataBody = null } = {}) {
  res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  res.end(
    JSON.stringify({
      dataHeader: {
        success: status < 400,
        resultCode: code,
        resultMessage: code,
        fieldErrors: null,
      },
      dataBody,
    }),
  );
}

export async function startReorderGateway() {
  let scenario;
  const server = createServer(async (req, res) => {
    const { method, url: target, headers } = req;
    const authorized = scenario && headers.authorization === `Bearer ${scenario.token}`;
    if (method === 'GET' && target === ONBOARDING_PATH && authorized && !headers.cookie) {
      return respond(res, {
        dataBody: {
          tours: [
            {
              guideKey: 'console',
              guideVersion: 1,
              status: { code: 'COMPLETED', name: '완료' },
              currentStep: null,
              finishedAt: CALCULATED_AT,
            },
          ],
          tasks: [],
        },
      });
    }

    if (!scenario) return respond(res, { status: 404, code: 'FIXTURE_UNEXPECTED_REQUEST' });
    const request = {
      method,
      target,
      authorized,
      cookie: headers.cookie ?? null,
      operator: headers[EXPLANATION_OPERATOR_HEADER] ?? null,
      contentType: headers['content-type'] ?? null,
      body: null,
    };
    const step = scenario.steps[scenario.requests.push(request) - 1];
    if (!step || method !== step.method || target !== step.target) {
      return respond(res, { status: 404, code: 'FIXTURE_UNEXPECTED_REQUEST' });
    }
    if (!authorized || request.cookie !== null) {
      return respond(res, { status: 401, code: 'SECURITY_001' });
    }
    if (method === 'PUT' || method === 'POST') {
      try {
        req.setEncoding('utf8');
        let json = '';
        for await (const chunk of req) json += chunk;
        request.body = JSON.parse(json);
      } catch {
        return respond(res, { status: 400, code: 'COMMON_004' });
      }
    }
    await step.hold;
    respond(res, step);
  });

  const listening = once(server, 'listening');
  server.listen(0, LOOPBACK);
  await listening;
  return {
    origin: `http://${LOOPBACK}:${server.address().port}`,
    use(steps, token) {
      scenario = { steps, requests: [], token };
      return scenario.requests;
    },
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}
