import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { createServer } from 'node:http';
import { jobItem } from '../../lib/job/test-fixtures.ts';
import { SALES_REPORT_META, salesReportResult } from '../../lib/sales-report/test-fixtures.ts';

export const LOOPBACK = '127.0.0.1';
export const OPERATOR_ID = '501';
export const OPERATOR_HEADER = 'x-cf-sales-report-operator';
export const JOB_NAME = '매출 리포트 만들기';
export const JOB_HREF = `/jobs/${SALES_REPORT_META.jobId}`;
export const REPORT_HREF = `/reports/sales/${SALES_REPORT_META.reportId}`;
export const NOTICE_TITLE = '작업이 끝났습니다';
export const SELECTED_DATE = '2026-11-19';
export const RECEIPT = {
  jobId: SALES_REPORT_META.jobId,
  periodType: SALES_REPORT_META.periodType,
  startDate: SALES_REPORT_META.startDate,
  endDate: SALES_REPORT_META.endDate,
};

const REPORTS = '/api/v1/admin/reports/sales';
const NOTICES = '/api/v1/admin/notifications';
const FIRST_PAGE = '?page=0&size=20';
export const NOTIFICATION_ID = '4611686018427387906';
export const API = {
  reports: REPORTS + FIRST_PAGE,
  register: REPORTS + '?period=WEEKLY&date=' + SELECTED_DATE,
  jobs: '/api/v1/admin/jobs' + FIRST_PAGE,
  job: '/api/v1/admin' + JOB_HREF,
  report: '/api/v1/admin' + REPORT_HREF,
  notices: NOTICES + FIRST_PAGE,
  unread: NOTICES + '/unread-count',
  stream: NOTICES + '/stream',
  read: NOTICES + '/' + NOTIFICATION_ID + '/read',
};

const result = salesReportResult();
const reportMeta = {
  ...SALES_REPORT_META,
  source: { code: 'REQUESTED', name: '요청 생성', description: '운영자가 요청해 만들었습니다.' },
};
const report = { ...reportMeta, notices: result.notices, result };
const notice = {
  notificationId: NOTIFICATION_ID,
  kind: { code: 'JOB_SUCCEEDED', name: '작업 완료', description: '백그라운드 작업이 끝났습니다.' },
  severity: { code: 'INFO', name: '안내', description: '확인하면 됩니다.' },
  title: NOTICE_TITLE,
  linkPath: '/admin' + JOB_HREF,
  read: false,
  createdAt: SALES_REPORT_META.generatedAt,
};
const queuedJob = jobItem('QUEUED', {
  jobId: RECEIPT.jobId,
  type: 'SALES_REPORT',
  typeName: JOB_NAME,
  status: { code: 'QUEUED', name: '대기', description: '실행 차례를 기다립니다.' },
  requestedAt: '2026-11-23T22:29:00Z',
});
const succeededJob = {
  ...queuedJob,
  status: { code: 'SUCCEEDED', name: '성공', description: '실행을 마쳤습니다.' },
  progressPercent: 100,
  cancellable: false,
  finishedAt: report.generatedAt,
};

function page(contents) {
  return {
    contents,
    page: 0,
    size: 20,
    totalElements: contents.length,
    totalPages: contents.length,
  };
}

function success(response, body, status = 200) {
  response.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
  response.end(JSON.stringify({ dataHeader: { success: true }, dataBody: body }));
}

export async function startReportNotificationGateway() {
  // A random, synthetic token only supplies the console claims. This fixture checks the bearer.
  const claims = Buffer.from(JSON.stringify({ sub: OPERATOR_ID, role: 'ADMIN' })).toString(
    'base64url',
  );
  const token = ['e30', claims, `fixture-${randomUUID()}`].join('.');
  const traffic = [];
  const problems = [];
  const counts = new Set();
  let registrationKey = null;
  let stream = null;
  let finished = false;
  let holdCounts = true;
  let read = false;
  let reportOpened = false;

  const server = createServer((request, response) => {
    const endpoint = `${request.method} ${request.url}`;
    try {
      assert.ok(request.headers.authorization === `Bearer ${token}`, endpoint + ': missing bearer');
      assert.equal(request.headers.cookie, undefined, endpoint + ': forwarded cookie');
      assert.equal(request.headers[OPERATOR_HEADER], undefined, endpoint + ': forwarded guard');
      traffic.push(endpoint);

      switch (endpoint) {
        case `GET ${API.reports}`:
          return success(response, page(finished ? [reportMeta] : []));
        case `POST ${API.register}`: {
          assert.equal(registrationKey, null, 'Duplicate report registration');
          const key = request.headers['idempotency-key'];
          assert.match(key ?? '', /^[A-Za-z0-9_-]{16,80}$/);
          registrationKey = key;
          return success(response, RECEIPT, 202);
        }
        case `GET ${API.jobs}`:
          assert.ok(registrationKey, 'Job list loaded before registration');
          return success(response, page([finished ? succeededJob : queuedJob]));
        case `GET ${API.job}`:
          assert.ok(registrationKey, 'Job read before registration');
          return success(
            response,
            finished ? { ...succeededJob, salesReportId: report.reportId } : queuedJob,
          );
        case `GET ${API.report}`:
          assert.ok(reportOpened, 'Report read before opening the job result');
          return success(response, report);
        case `GET ${API.notices}`:
          return success(response, page(finished ? [{ ...notice, read }] : []));
        case `GET ${API.unread}`:
          if (finished && holdCounts) {
            counts.add(response);
            response.once('close', () => counts.delete(response));
            return;
          }
          return success(response, { count: finished && !read ? 1 : 0 });
        case `GET ${API.stream}`:
          assert.equal(stream, null, 'The console should keep its original SSE stream');
          assert.equal(request.headers.accept, 'text/event-stream');
          stream = response;
          response.writeHead(200, {
            'Content-Type': 'text/event-stream',
            'Cache-Control': 'no-cache',
          });
          response.write(': heartbeat\n\n');
          return;
        case `POST ${API.read}`:
          assert.ok(finished && !read, 'Expected a single read of the completed notification');
          read = true;
          return success(response, { ...notice, read });
        case 'GET /api/v1/admin/onboarding/me':
          return success(response, {
            tours: ['console', 'jobs'].map((guideKey) => ({
              guideKey,
              guideVersion: 1,
              status: { code: 'COMPLETED', name: '완료', description: '' },
              currentStep: null,
              finishedAt: queuedJob.requestedAt,
            })),
            tasks: [],
          });
        default:
          assert.fail(`Unexpected gateway request: ${endpoint}`);
      }
    } catch (cause) {
      problems.push(cause.message);
      response.writeHead(500).end();
    }
  });
  server.listen(0, LOOPBACK);
  await once(server, 'listening');

  return {
    origin: `http://${LOOPBACK}:${server.address().port}`,
    token,
    traffic,
    registrationKey: () => registrationKey,
    finishJob() {
      assert.ok(registrationKey && !finished && stream && !stream.destroyed);
      assert.ok(traffic.includes(`GET ${API.jobs}`), 'Complete only after the jobs page loads');
      finished = true;
      const event = `event: notification\ndata: ${JSON.stringify(notice)}\n\n`;
      stream.write(event + event);
    },
    releaseUnreadCount() {
      holdCounts = false;
      for (const response of counts) success(response, { count: read ? 0 : 1 });
      counts.clear();
    },
    allowReportRead() {
      assert.ok(read, 'Open the report after following the completion notification');
      reportOpened = true;
    },
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
      assert.deepEqual(problems, [], 'Fixture rejected unexpected gateway traffic');
    },
  };
}
