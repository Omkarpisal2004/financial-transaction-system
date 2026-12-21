import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

const transferSuccesses = new Counter('transfer_successes');
const transferFailures = new Counter('transfer_failures');
const transferDuration = new Trend('transfer_duration');

export const options = {
    scenarios: {
        sustained_transfers: {
            executor: 'constant-vus',
            vus: 20,
            duration: '30s',
        },
    },
    thresholds: {
        checks: ['rate>0.99'],
    },
};

export function setup() {
    const token = __ENV.K6_TOKEN;
    const accountIds = (__ENV.K6_ACCOUNT_IDS || '')
        .split(',')
        .map(id => Number(id));

    if (!token) {
        throw new Error('K6_TOKEN environment variable is missing');
    }

    if (
        accountIds.length !== 40 ||
        accountIds.some(id => !Number.isInteger(id) || id <= 0)
    ) {
        throw new Error('Exactly 40 valid account IDs are required');
    }

    return {
        token,
        accountIds,
    };
}

export default function (data) {
    const accountIndex = __VU - 1;

    const fromAccountId = data.accountIds[accountIndex];
    const toAccountId = data.accountIds[accountIndex + 20];

    const payload = JSON.stringify({
        fromAccountId: fromAccountId,
        toAccountId: toAccountId,
        amount: 100,
    });

    const params = {
        headers: {
            'Content-Type': 'application/json',
            'Authorization': `Bearer ${data.token}`,
            'Idempotency-Key': `k6-${__VU}-${__ITER}-${Date.now()}`,
        },
    };

    const response = http.post(
        `${BASE_URL}/transfers`,
        payload,
        params
    );

    transferDuration.add(response.timings.duration);

    let body = {};

    try {
        body = response.json();
    } catch (error) {
        body = {};
    }

    const successful = check(response, {
        'HTTP status is 201': r => r.status === 201,
        'Transfer status is SUCCESS': () => body.status === 'SUCCESS',
    });

    if (successful) {
        transferSuccesses.add(1);
    } else {
        transferFailures.add(1);
        console.error(
            `VU ${__VU}: Transfer failed. HTTP ${response.status}, body: ${response.body}`
        );
    }

    sleep(0.1);
}

export function handleSummary(data) {
    const metrics = data.metrics;

    const result = {
        total_iterations: metrics.iterations?.values?.count ?? 0,
        successful_transfers: metrics.transfer_successes?.values?.count ?? 0,
        failed_transfers: metrics.transfer_failures?.values?.count ?? 0,
        avg_response_ms: metrics.transfer_duration?.values?.avg ?? 0,
        p90_response_ms: metrics.transfer_duration?.values['p(90)'] ?? 0,
        p95_response_ms: metrics.transfer_duration?.values['p(95)'] ?? 0,
        http_request_rate: metrics.http_reqs?.values?.rate ?? 0,
        http_failure_rate: metrics.http_req_failed?.values?.rate ?? 0,
    };

    return {
        'load-test-summary.json': JSON.stringify(result, null, 2),
        stdout: JSON.stringify(result, null, 2) + '\n',
    };
}
