import http from 'k6/http';
import { check } from 'k6';
import { uuidv4 } from './uuid.js';

// Random transfers among many accounts, through the real HTTP API.
const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const ACCOUNTS = 200;

export const options = {
  scenarios: {
    transfers: { executor: 'constant-vus', vus: Number(__ENV.VUS || 32), duration: __ENV.DURATION || '30s' },
  },
  thresholds: { 'http_req_failed{type:transfer}': ['rate<0.001'], 'http_req_duration{type:transfer}': ['p(99)<500'] },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

function post(path, body, type) {
  return http.post(BASE + path, JSON.stringify(body), {
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': uuidv4() },
    tags: { type },
  });
}

export function setup() {
  const ids = [];
  for (let i = 0; i < ACCOUNTS; i++) {
    const id = post('/accounts', { owner: `load-${i}`, currency: 'BRL' }, 'setup').json('id');
    post(`/accounts/${id}/deposits`, { amount: 100000000 }, 'setup');
    ids.push(id);
  }
  return ids;
}

export default function (ids) {
  const from = Math.floor(Math.random() * ACCOUNTS);
  const to = (from + 1 + Math.floor(Math.random() * (ACCOUNTS - 1))) % ACCOUNTS;
  const res = post('/transfers', { fromAccount: ids[from], toAccount: ids[to], amount: 100, currency: 'BRL' }, 'transfer');
  check(res, { created: (r) => r.status === 201 });
}

export function teardown() {
  check(http.get(`${BASE}/reconciliation`), { 'books are consistent': (r) => r.json('consistent') === true });
}
