import http from 'k6/http';

const origin = 'http://127.0.0.1:3500';
const path = __ENV.PERF_API_PATH;
if (!path?.startsWith('/api/v1/') || path.includes('\\')) {
  throw new Error('Choose an API path on the isolated benchmark origin.');
}

export const options = {
  vus: 3,
  duration: __ENV.PERF_DURATION || '6s',
  discardResponseBodies: true,
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)'],
  thresholds: { http_req_failed: ['rate==0'] },
};

const params = {
  redirects: 0,
  timeout: '3s',
  headers: __ENV.PERF_BEARER ? { Authorization: 'Bearer ' + __ENV.PERF_BEARER } : {},
  responseCallback: http.expectedStatuses(200),
};

export default function () {
  http.get(origin + path, params);
}
