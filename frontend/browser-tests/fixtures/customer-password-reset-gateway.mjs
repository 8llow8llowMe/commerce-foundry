import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const REQUEST_API = '/api/v1/auth/password-reset-requests';
export const RESET_API = '/api/v1/auth/password-reset';
export const LOGIN_API = '/api/v1/auth/login';
export const SOCIAL_LOGIN_API = '/api/v1/auth/oauth/kakao/login';
export const ANALYTICS_API = '/api/v1/analytics/events';
const PROFILE_API = '/api/v1/store/profile';
/** 화면에 나오면 안 되는 서버 문구 */
export const GATEWAY_DETAIL = '화면에 보이면 안 되는 서버 문구';
export const EMAIL = 'reset-fixture@example.com';
export const NEW_PASSWORD = 'FixturePassword1880';

const STORE_PROFILE = {
  storeName: 'Fixture store',
  companyName: 'Fixture company',
  representativeName: 'Fixture representative',
  countryCode: 'KR',
  businessRegistrationNumber: '000-00-00000',
  address: 'Fixture address',
  customerServiceEmail: 'care@example.com',
};

function envelope(response, status, dataBody = null, resultCode = null, headers = {}) {
  response.writeHead(status, {
    'content-type': 'application/json',
    'cache-control': 'no-store',
    ...headers,
  });
  response.end(
    JSON.stringify({
      dataHeader: {
        success: status < 400,
        resultCode,
        resultMessage: resultCode ? GATEWAY_DETAIL : null,
        fieldErrors: null,
      },
      dataBody,
    }),
  );
}

/** 고객 비밀번호 재설정 계약(BE #1879 · #1894)을 흉내 내는 게이트웨이. 메일은 보내지 않는다 — 시험이 `issueLink` 로 링크를 받는다 */
export async function startPasswordResetGateway() {
  /** 받은 요청 전부. 토큰이 재설정 본문 밖으로 나갔는지 훑는다 */
  const received = [];
  const problems = [];
  const links = new Map();
  let requestFailure = null;
  let resetFailure = null;
  let socialCode = null;
  let password = null;

  const server = createServer(async (request, response) => {
    const { method, url, headers } = request;
    const chunks = [];
    for await (const chunk of request) chunks.push(chunk);
    const raw = Buffer.concat(chunks).toString();
    received.push({ method, url, headers: JSON.stringify(headers), body: raw });
    try {
      assert.equal(headers.cookie, undefined, 'Gateway received a browser cookie');
      if (method === 'GET' && url === PROFILE_API) return envelope(response, 200, STORE_PROFILE);

      if (method === 'POST' && url === REQUEST_API) {
        assert.deepEqual(Object.keys(JSON.parse(raw)), ['email']);
        if (requestFailure) return envelope(response, ...requestFailure);
        return envelope(response, 200);
      }

      if (method === 'POST' && url === RESET_API) {
        assert.equal(headers.authorization, undefined, 'Reset carried the browser session');
        const body = JSON.parse(raw);
        assert.deepEqual(Object.keys(body).sort(), ['newPassword', 'token']);
        if (resetFailure === 'drop') return request.socket.destroy();
        if (resetFailure) return envelope(response, ...resetFailure);
        const link = links.get(body.token);
        if (!link || link.used) return envelope(response, 400, null, 'AUTH_066');
        link.used = true;
        password = body.newPassword;
        return envelope(response, 200, link.dataBody);
      }

      if (method === 'POST' && url === LOGIN_API) {
        const body = JSON.parse(raw);
        if (body.email !== EMAIL || password === null || body.password !== password) {
          return envelope(response, 400, null, 'AUTH_001');
        }
        return envelope(response, 200, {
          accessToken: 'fixture-access',
          refreshToken: 'fixture-refresh',
        });
      }

      if (method === 'POST' && url === SOCIAL_LOGIN_API) {
        assert.ok(socialCode, 'Unexpected social sign-in');
        return envelope(response, 409, null, socialCode);
      }

      if (method === 'POST' && url === ANALYTICS_API) {
        response.writeHead(204);
        return response.end();
      }

      assert.equal(method, 'GET', 'Unexpected fixture mutation');
      return envelope(response, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
    } catch (cause) {
      problems.push(method + ' ' + url.split('?')[0] + ' ' + cause.message);
      return envelope(response, 500, null, 'FIXTURE_UNEXPECTED_REQUEST');
    }
  });

  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  return {
    origin: 'http://127.0.0.1:' + server.address().port,
    received,
    /** 메일에 실렸을 토큰. `dataBody` 는 이 링크를 쓴 성공 응답의 본문이다 */
    issueLink(dataBody = { socialAccountsUnlinked: false }) {
      const token = randomBytes(32).toString('base64url');
      links.set(token, { used: false, dataBody });
      return token;
    },
    /** `[status, dataBody, code, headers]`, 'drop'(응답 없이 끊기) 또는 null(정상) */
    failReset(failure) {
      resetFailure = failure;
    },
    failRequest(failure) {
      requestFailure = failure;
    },
    /** 소셜 로그인이 이 코드로 거절된다(신규 가입 동의 AUTH_056 · 같은 이메일 AUTH_002) */
    rejectSocial(code) {
      socialCode = code;
    },
    reset() {
      received.length = 0;
      links.clear();
      requestFailure = null;
      resetFailure = null;
      socialCode = null;
      password = null;
    },
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
      assert.deepEqual(problems, []);
    },
  };
}
