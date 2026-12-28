import { describe, expect, it, vi } from 'vitest';
import { WITHDRAWAL_MEMBER_HEADER } from '../withdrawal-member';
import type { AuthCookieConfig } from './cookies';
import { REISSUE_PATH } from './reissue';
import { createWithdrawalHandler, WITHDRAWAL_PATH } from './withdrawal';

const GATEWAY = 'http://gateway.test:8000';
const PASSWORD = 'FixturePassword1935';
const WITHDRAWN_AT = '2026-12-28T00:00:00Z';
const MEMBER = '1935000000000000001';
const OTHER = '1935000000000000002';
/** 회원 아이디를 실은 access 토큰. 이름은 어느 토큰인지 구별하려는 것이다 */
const accessOf = (name: string, member = MEMBER) =>
  `access-${name}.${Buffer.from(JSON.stringify({ sub: member })).toString('base64url')}.sig`;
const COOKIES: AuthCookieConfig = {
  accessName: 'cf_at',
  refreshName: 'cf_rt',
  accessMaxAgeSec: 1800,
  refreshMaxAgeSec: 1209600,
  secure: false,
};
const CLEARED = [
  'cf_at=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0',
  'cf_rt=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0',
];

const envelope = (
  status: number,
  dataBody: unknown = null,
  resultCode: string | null = null,
  headers: Record<string, string> = {},
) =>
  Response.json(
    {
      dataHeader: { success: status < 400, resultCode, resultMessage: null, fieldErrors: null },
      dataBody,
    },
    { status, headers },
  );
const withdrawn = () => envelope(200, { withdrawnAt: WITHDRAWN_AT });
const unauthorized = () => envelope(401, null, 'SECURITY_001');

/** 재발급 결과는 refresh 값으로 잠시 재사용된다 — 시험마다 다른 값을 쓴다 */
let sequence = 0;
const tokens = () => {
  sequence += 1;
  return { oldRefresh: `refresh-old-${sequence}`, nextRefresh: `refresh-next-${sequence}` };
};

const request = ({
  cookie = null,
  body = { currentPassword: PASSWORD } as unknown,
  site = 'same-origin',
  headers = {},
  member = MEMBER as string | null,
}: {
  cookie?: string | null;
  body?: unknown;
  site?: string;
  headers?: Record<string, string>;
  member?: string | null;
}) => {
  const merged = new Headers({ 'sec-fetch-site': site, ...headers });
  if (cookie) merged.set('cookie', cookie);
  if (member !== null) merged.set(WITHDRAWAL_MEMBER_HEADER, member);
  return new Request(`http://localhost:3000${WITHDRAWAL_PATH}`, {
    method: 'POST',
    headers: merged,
    body: typeof body === 'string' ? body : JSON.stringify(body),
  });
};

/** 재발급은 `reissue`, 탈퇴는 `replies` 를 순서대로 답한다. 남은 답이 없으면 연결 실패다 */
function setup(replies: (Response | Error)[], reissue?: Response | Error) {
  const fetchImpl = vi.fn<typeof fetch>(async (input) => {
    const reply = String(input).endsWith(REISSUE_PATH) ? reissue : replies.shift();
    if (!reply) throw new Error('unexpected request');
    if (reply instanceof Error) throw reply;
    return reply;
  });
  const calls = () =>
    fetchImpl.mock.calls.map(([input, init]) => ({
      path: String(input).slice(GATEWAY.length),
      authorization: new Headers(init?.headers).get('authorization'),
      body: JSON.parse(init?.body as string) as unknown,
    }));
  const handler = createWithdrawalHandler({
    gatewayUrl: GATEWAY,
    cookies: COOKIES,
    fetch: fetchImpl,
  });
  return { fetchImpl, calls, handler };
}

/** 응답 본문 · Set-Cookie 아닌 헤더에 비밀번호와 토큰이 없고, 저장되지 않는다 */
async function readSafely(response: Response, ...secrets: string[]) {
  expect(response.headers.get('cache-control')).toBe('private, no-store');
  const text = await response.text();
  const headers = [...response.headers].filter(([name]) => name !== 'set-cookie');
  for (const secret of [PASSWORD, 'access-', 'refresh-', ...secrets]) {
    expect(text + JSON.stringify(headers)).not.toContain(secret);
  }
  return JSON.parse(text) as { dataHeader: { resultCode: string | null }; dataBody: unknown };
}

describe('createWithdrawalHandler', () => {
  it('refresh 는 쿠키에서 꺼내 넣고, 성공하면 쿠키를 지운다', async () => {
    const { oldRefresh } = tokens();
    const { fetchImpl, calls, handler } = setup([
      envelope(200, { withdrawnAt: WITHDRAWN_AT, extra: 'refresh-extra' }, null, {
        'set-cookie': 'upstream=1',
      }),
    ]);
    const response = await handler(
      request({
        cookie: `cf_at=${accessOf('1')}; cf_rt=${oldRefresh}`,
        // 브라우저가 보낸 refresh 와 모르는 칸은 버린다
        body: { currentPassword: PASSWORD, refreshToken: 'refresh-browser', memberId: '7' },
        headers: {
          'accept-language': 'en',
          'x-real-ip': '203.0.113.7',
          'x-forwarded-for': '198.51.100.1',
          authorization: 'Bearer access-browser',
        },
      }),
    );

    expect(response.status).toBe(200);
    expect(response.headers.getSetCookie()).toEqual(CLEARED);
    expect((await readSafely(response)).dataBody).toEqual({ withdrawnAt: WITHDRAWN_AT });
    expect(calls()).toEqual([
      {
        path: WITHDRAWAL_PATH,
        authorization: `Bearer ${accessOf('1')}`,
        body: { currentPassword: PASSWORD, refreshToken: oldRefresh },
      },
    ]);
    const init = fetchImpl.mock.calls[0]![1]!;
    const sent = new Headers(init.headers);
    expect(init).toMatchObject({ method: 'POST', cache: 'no-store', redirect: 'manual' });
    expect(sent.get('content-type')).toBe('application/json');
    expect(sent.get('accept-language')).toBe('en');
    expect(sent.get('x-forwarded-for')).toBe('203.0.113.7');
    expect(sent.has('cookie')).toBe(false);
    expect(sent.has(WITHDRAWAL_MEMBER_HEADER)).toBe(false);
  });

  it.each([
    ['빈 객체', {}],
    ['문자열이 아닌 비밀번호', { currentPassword: 1935 }],
  ])('비밀번호가 없으면 refresh 만 보낸다 (%s)', async (_case, body) => {
    const { oldRefresh } = tokens();
    const { calls, handler } = setup([withdrawn()]);
    await handler(request({ cookie: `cf_at=${accessOf('1')}; cf_rt=${oldRefresh}`, body }));
    expect(calls()[0]!.body).toEqual({ refreshToken: oldRefresh });
  });

  it.each([
    ['깨진 JSON', '{"refreshToken":"refresh-browser"'],
    ['빈 본문', ''],
    ['객체가 아닌 값', '["x"]'],
    ['null', 'null'],
  ])(
    '읽을 수 없는 본문이면 refresh 를 넣지 않고 게이트웨이가 거절하게 한다 (%s)',
    async (_, body) => {
      const { oldRefresh } = tokens();
      const { calls, handler } = setup([envelope(400, null, 'AUTH_073')]);
      const response = await handler(
        request({ cookie: `cf_at=${accessOf('1')}; cf_rt=${oldRefresh}`, body }),
      );
      expect(calls()[0]!.body).toEqual({});
      expect(response.status).toBe(400);
      expect(response.headers.getSetCookie()).toEqual([]);
    },
  );

  it.each([
    {
      name: '첫 401',
      cookie: `cf_at=${accessOf('old')}; `,
      replies: () => [unauthorized(), withdrawn()],
    },
    { name: 'access 없음', cookie: '', replies: () => [withdrawn()] },
  ])('재발급한 뒤 새 access · 새 refresh 로 보낸다 ($name)', async ({ cookie, replies }) => {
    const { oldRefresh, nextRefresh } = tokens();
    const first = cookie !== '';
    const { calls, handler } = setup(
      replies(),
      envelope(200, { accessToken: accessOf('next'), refreshToken: nextRefresh }),
    );
    const response = await handler(request({ cookie: `${cookie}cf_rt=${oldRefresh}` }));

    expect(calls()).toEqual([
      ...(first
        ? [
            {
              path: WITHDRAWAL_PATH,
              authorization: `Bearer ${accessOf('old')}`,
              body: { currentPassword: PASSWORD, refreshToken: oldRefresh },
            },
          ]
        : []),
      { path: REISSUE_PATH, authorization: null, body: { refreshToken: oldRefresh } },
      {
        path: WITHDRAWAL_PATH,
        authorization: `Bearer ${accessOf('next')}`,
        body: { currentPassword: PASSWORD, refreshToken: nextRefresh },
      },
    ]);
    expect(response.status).toBe(200);
    // 탈퇴했으니 새로 받은 쿠키도 심지 않는다
    expect(response.headers.getSetCookie()).toEqual(CLEARED);
    await readSafely(response);
  });

  it.each([
    ['다시 401', () => unauthorized(), 401, 'SECURITY_001'],
    ['본인 확인 실패', () => envelope(400, null, 'AUTH_058'), 400, 'AUTH_058'],
    ['연결 끊김', () => new Error('down'), 503, 'BFF_002'],
    ['모양이 다른 200', () => envelope(200, null), 503, 'BFF_002'],
  ])(
    '재발급 뒤 실패하면 회전된 쿠키를 심고 더 보내지 않는다 (%s)',
    async (_case, reply, status, code) => {
      const { oldRefresh, nextRefresh } = tokens();
      const { calls, handler } = setup(
        [unauthorized(), reply(), withdrawn()],
        envelope(200, { accessToken: accessOf('next'), refreshToken: nextRefresh }),
      );
      const response = await handler(
        request({ cookie: `cf_at=${accessOf('old')}; cf_rt=${oldRefresh}` }),
      );
      expect(calls()).toHaveLength(3);
      expect(response.status).toBe(status);
      expect(response.headers.getSetCookie()).toEqual([
        expect.stringContaining(`cf_at=${accessOf('next')}; Path=/; HttpOnly`),
        expect.stringMatching(new RegExp(`^cf_rt=${nextRefresh};.*HttpOnly`)),
      ]);
      expect((await readSafely(response)).dataHeader.resultCode).toBe(code);
    },
  );

  it.each([
    { name: '첫 401', cookie: `cf_at=${accessOf('old')}; `, withdrawals: 1 },
    { name: 'access 없음', cookie: '', withdrawals: 1 },
  ])('재발급이 거절되면 쿠키를 지우고 401 을 넘긴다 ($name)', async ({ cookie, withdrawals }) => {
    const { oldRefresh } = tokens();
    const { calls, handler } = setup(
      [unauthorized(), withdrawn()],
      envelope(401, null, 'AUTH_012'),
    );
    const response = await handler(request({ cookie: `${cookie}cf_rt=${oldRefresh}` }));
    expect(response.status).toBe(401);
    expect(response.headers.getSetCookie()).toEqual(CLEARED);
    const sent = calls().filter(({ path }) => path === WITHDRAWAL_PATH);
    expect(sent).toHaveLength(withdrawals);
    if (!cookie) expect(sent[0]).toMatchObject({ authorization: null, body: {} });
    await readSafely(response);
  });

  it.each([`cf_at=${accessOf('old')}; `, ''])(
    '재발급이 일시 장애면 쿠키를 건드리지 않고 503 이다 (%s)',
    async (cookie) => {
      const { oldRefresh } = tokens();
      const { handler } = setup([unauthorized(), withdrawn()], envelope(503, null, 'AUTH_013'));
      const response = await handler(request({ cookie: `${cookie}cf_rt=${oldRefresh}` }));
      expect(response.status).toBe(503);
      expect(response.headers.getSetCookie()).toEqual([]);
      expect((await readSafely(response)).dataHeader.resultCode).toBe('BFF_002');
    },
  );

  it.each([
    [400, 'AUTH_058'],
    [404, 'AUTH_003'],
    [409, 'AUTH_074'],
    [429, 'AUTH_059'],
    [500, 'AUTH_075'],
    [503, 'AUTH_013'],
    [503, 'AUTH_071'],
  ])('%i %s 는 다시 보내지 않고 그대로 넘긴다', async (status, code) => {
    const { oldRefresh } = tokens();
    const { fetchImpl, handler } = setup([
      envelope(status, { refreshToken: 'refresh-leak' }, code, { 'retry-after': '30' }),
      withdrawn(),
    ]);
    const response = await handler(
      request({ cookie: `cf_at=${accessOf('1')}; cf_rt=${oldRefresh}` }),
    );
    expect(fetchImpl).toHaveBeenCalledOnce();
    expect(response.status).toBe(status);
    expect(response.headers.get('retry-after')).toBe('30');
    expect(response.headers.getSetCookie()).toEqual([]);
    expect(await readSafely(response)).toMatchObject({
      dataHeader: { resultCode: code },
      dataBody: null,
    });
  });

  it.each([
    ['연결 끊김', () => new Error(`down ${PASSWORD}`)],
    ['봉투 아님', () => new Response('ok')],
    ['withdrawnAt 없음', () => envelope(200, {})],
    ['withdrawnAt 이 문자열이 아님', () => envelope(200, { withdrawnAt: 1 })],
    ['다른 2xx', () => envelope(202, { withdrawnAt: WITHDRAWN_AT })],
    [
      '실패 봉투를 실은 200',
      () =>
        Response.json({
          dataHeader: { success: false, resultCode: null, resultMessage: null, fieldErrors: null },
          dataBody: { withdrawnAt: WITHDRAWN_AT },
        }),
    ],
  ])('성공인지 모르면 503 BFF_002 이고 쿠키를 지우지 않는다 (%s)', async (_case, reply) => {
    const { oldRefresh } = tokens();
    const { fetchImpl, handler } = setup([reply(), withdrawn()]);
    const response = await handler(
      request({ cookie: `cf_at=${accessOf('1')}; cf_rt=${oldRefresh}` }),
    );
    expect(fetchImpl).toHaveBeenCalledOnce();
    expect(response.status).toBe(503);
    expect(response.headers.getSetCookie()).toEqual([]);
    expect((await readSafely(response)).dataHeader.resultCode).toBe('BFF_002');
  });

  describe('화면이 아는 회원과 보낼 토큰의 회원이 다르면 보내지 않는다', () => {
    const issue = (member: string, refreshToken: string) =>
      envelope(200, { accessToken: accessOf('next', member), refreshToken });
    const sentTo = (calls: { path: string }[]) => calls.map(({ path }) => path);

    it.each([
      ['다른 회원의 토큰', accessOf('1', OTHER), MEMBER],
      ['헤더 없음', accessOf('1'), null],
      ['빈 헤더', accessOf('1'), ''],
      ['읽을 수 없는 토큰', 'access-opaque', MEMBER],
      ['읽을 수 없는 토큰과 null 헤더', 'access-opaque', 'null'],
    ])('처음 토큰: %s', async (_case, access, member) => {
      const { oldRefresh, nextRefresh } = tokens();
      const { fetchImpl, handler } = setup([withdrawn()], issue(MEMBER, nextRefresh));
      const response = await handler(
        request({ cookie: `cf_at=${access}; cf_rt=${oldRefresh}`, member }),
      );
      expect(fetchImpl).not.toHaveBeenCalled();
      expect(response.status).toBe(409);
      expect(response.headers.getSetCookie()).toEqual([]);
      expect((await readSafely(response)).dataHeader.resultCode).toBe('BFF_008');
    });

    it.each([
      { name: '첫 401', cookie: `cf_at=${accessOf('old')}; `, paths: [WITHDRAWAL_PATH] },
      { name: 'access 없음', cookie: '', paths: [] },
    ])('재발급 뒤 토큰 — 새 쿠키는 심는다 ($name)', async ({ cookie, paths }) => {
      const { oldRefresh, nextRefresh } = tokens();
      const { calls, handler } = setup(
        [...paths.map(unauthorized), withdrawn()],
        issue(OTHER, nextRefresh),
      );
      const response = await handler(request({ cookie: `${cookie}cf_rt=${oldRefresh}` }));
      expect(sentTo(calls())).toEqual([...paths, REISSUE_PATH]);
      expect(response.status).toBe(409);
      expect(response.headers.getSetCookie()).toEqual([
        expect.stringContaining(`cf_at=${accessOf('next', OTHER)}; Path=/; HttpOnly`),
        expect.stringContaining(`cf_rt=${nextRefresh}; Path=/; HttpOnly`),
      ]);
      expect((await readSafely(response)).dataHeader.resultCode).toBe('BFF_008');
    });

    it('access 도 헤더도 없으면 재발급하지 않는다', async () => {
      const { fetchImpl, handler } = setup([withdrawn()]);
      const response = await handler(
        request({ cookie: `cf_rt=${tokens().oldRefresh}`, member: null }),
      );
      expect(response.status).toBe(409);
      expect(fetchImpl).not.toHaveBeenCalled();
    });

    it('토큰이 아예 없으면 대조하지 않고 게이트웨이의 401 을 넘긴다', async () => {
      const { calls, handler } = setup([unauthorized()]);
      const response = await handler(request({ member: null }));
      expect(response.status).toBe(401);
      expect(calls()).toEqual([{ path: WITHDRAWAL_PATH, authorization: null, body: {} }]);
    });
  });

  it('다른 origin 이면 게이트웨이를 부르지 않고 403 이다', async () => {
    const { fetchImpl, handler } = setup([withdrawn()]);
    const response = await handler(
      request({ cookie: `cf_at=${accessOf('1')}`, site: 'cross-site' }),
    );
    expect(response.status).toBe(403);
    expect((await readSafely(response)).dataHeader.resultCode).toBe('BFF_003');
    expect(fetchImpl).not.toHaveBeenCalled();
  });
});
