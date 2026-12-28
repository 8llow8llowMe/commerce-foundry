import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const WITHDRAWAL_API = '/api/v1/members/me/withdrawal';
export const LOGIN_API = '/api/v1/auth/login';
export const LOGOUT_API = '/api/v1/auth/logout';
const LINKS_API = '/api/v1/members/me/social-accounts';
const PROFILE_API = '/api/v1/members/me';
const REISSUE_API = '/api/v1/auth/token/reissue';
/** 화면에 나오면 안 되는 서버 문구 */
export const GATEWAY_DETAIL = '화면에 보이면 안 되는 서버 문구';
export const PASSWORD = 'FixturePassword1935';

function envelope(response, status, dataBody = null, resultCode = null) {
  response.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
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

/**
 * 회원 탈퇴 계약(BE #884)을 흉내 내는 게이트웨이. 탈퇴하면 그 회원의 토큰은 모두 거절되고 다시 로그인할 수 없다.
 * 간편 로그인 전용 계정은 본문의 refresh 가 지금 살아 있고 최근 로그인에서 온 것일 때만 탈퇴한다.
 */
export async function startWithdrawalGateway() {
  /** 받은 요청 전부. 비밀번호가 탈퇴 · 로그인 본문 밖으로 나갔는지 훑는다 */
  const received = [];
  const problems = [];
  const members = new Map();
  const access = new Map();
  const refresh = new Map();
  /** 발급한 토큰 전부. 브라우저가 받는 본문에 없는지 본다 */
  const issued = [];

  function issue(member) {
    // BFF 가 payload 의 sub 를 화면이 보낸 회원 아이디와 대조한다
    const claims = Buffer.from(JSON.stringify({ sub: member.memberId })).toString('base64url');
    const pair = {
      accessToken: ['h', claims, randomBytes(24).toString('base64url')].join('.'),
      refreshToken: randomBytes(24).toString('base64url'),
    };
    issued.push(pair.accessToken, pair.refreshToken);
    access.set(pair.accessToken, member);
    refresh.set(pair.refreshToken, member);
    return pair;
  }

  function forget(tokens, member) {
    for (const [token, owner] of tokens) if (owner === member) tokens.delete(token);
  }

  function revoke(member) {
    forget(access, member);
    forget(refresh, member);
  }

  async function withdraw(request, response, member, body) {
    const allowed = member.passwordEnabled ? ['currentPassword', 'refreshToken'] : ['refreshToken'];
    assert.deepEqual(Object.keys(body).sort(), allowed);
    // BFF 는 언제나 지금 살아 있는 refresh 를 싣는다(재발급 뒤에는 새 것)
    assert.equal(refresh.get(body.refreshToken), member, 'Stale refresh token in the body');
    await member.hold;
    const { failure } = member;
    if (Array.isArray(failure)) return envelope(response, failure[0], null, failure[1]);
    if (member.passwordEnabled && body.currentPassword !== PASSWORD) {
      return envelope(response, 400, null, 'AUTH_058');
    }
    if (!member.passwordEnabled && !member.recent) return envelope(response, 400, null, 'AUTH_073');
    member.withdrawn = true;
    revoke(member);
    // 처리는 끝났는데 응답이 오지 않는다
    if (failure === 'drop') return request.socket.destroy();
    return envelope(response, 200, { withdrawnAt: '2026-12-28T00:00:00Z' });
  }

  const server = createServer(async (request, response) => {
    const { method, url, headers } = request;
    const chunks = [];
    for await (const chunk of request) chunks.push(chunk);
    const raw = Buffer.concat(chunks).toString();
    const token = headers.authorization?.slice('Bearer '.length);
    const member = access.get(token) ?? null;
    received.push({ method, url, headers: JSON.stringify(headers), body: raw, member });
    try {
      assert.equal(headers.cookie, undefined, 'Gateway received a browser cookie');
      assert.equal(headers['x-cf-withdrawal-member'], undefined, 'Gateway received a BFF header');

      if (method === 'POST' && url === LOGIN_API) {
        const body = JSON.parse(raw);
        const found = members.get(body.email);
        if (!found?.passwordEnabled || found.withdrawn || body.password !== PASSWORD) {
          return envelope(response, 400, null, 'AUTH_001');
        }
        return envelope(response, 200, issue(found));
      }
      if (method === 'POST' && url === REISSUE_API) {
        const { refreshToken } = JSON.parse(raw);
        const owner = refresh.get(refreshToken);
        if (!owner) return envelope(response, 401, null, 'AUTH_012');
        refresh.delete(refreshToken);
        return envelope(response, 200, issue(owner));
      }
      if (method === 'POST' && url === LOGOUT_API) {
        if (!member) return envelope(response, 401, null, 'AUTH_011');
        access.delete(token);
        refresh.delete(JSON.parse(raw).refreshToken);
        return envelope(response, 200);
      }

      if ([PROFILE_API, LINKS_API, WITHDRAWAL_API].includes(url)) {
        if (!member) return envelope(response, 401, null, 'AUTH_011');
        if (method === 'POST' && url === WITHDRAWAL_API) {
          return await withdraw(request, response, member, JSON.parse(raw));
        }
        assert.equal(method, 'GET', 'Unexpected fixture mutation');
        const { memberId, email, passwordEnabled, providers, blockers, enabled } = member;
        if (url === LINKS_API) return envelope(response, 200, { passwordEnabled, providers });
        if (url === PROFILE_API) {
          return envelope(response, 200, {
            memberId,
            email,
            name: '시험 회원',
            phone: null,
            marketingAgreed: false,
          });
        }
        return envelope(response, 200, {
          withdrawable: blockers.length === 0,
          blockers,
          socialProviders: providers,
          ...(enabled === undefined ? {} : { enabled }),
        });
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
    /** 계약에 없는 요청 — 시험 끝에 비어 있어야 한다 */
    problems,
    issued,
    /**
     * `failure`: 탈퇴 요청에 줄 `[status, code]` 또는 'drop'(탈퇴시킨 뒤 응답 없이 끊기). `hold`: 답하기 전에 기다릴 약속.
     * `recent`: 간편 로그인 전용 계정이 최근에 로그인했는지
     */
    addMember(values = {}) {
      const member = {
        memberId: String(1935000000000000001n + BigInt(members.size)),
        email: 'withdraw-' + randomBytes(6).toString('hex') + '@example.test',
        passwordEnabled: true,
        providers: [],
        blockers: [],
        enabled: true,
        recent: true,
        failure: null,
        hold: null,
        withdrawn: false,
        ...values,
      };
      members.set(member.email, member);
      return member;
    },
    signIn: issue,
    /** 게이트웨이까지 온 이 회원의 탈퇴 요청 수 */
    withdrawals: (member) =>
      received.filter(
        (call) => call.method === 'POST' && call.url === WITHDRAWAL_API && call.member === member,
      ).length,
    /** access 만 끊는다 — refresh 로 다시 받을 수 있다 */
    expireAccess: (member) => forget(access, member),
    /** 다른 기기에서 로그인을 모두 끊었다 */
    revoke,
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}
