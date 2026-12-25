import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  CAMERA_RESTART_BACKOFF_MS,
  RECONNECT_BACKOFF_MS,
  TELEMETRY_RETRY_DELAYS_MS,
  jitteredBackoffMs,
} from '../src/backoff.js';
import { RecentRequestIdCache } from '../src/recent-ids.js';
import { redactSecretsInText } from '../src/redact.js';

test('重连与重试基础退避序列符合约定', () => {
  assert.deepEqual(RECONNECT_BACKOFF_MS, [1000, 2000, 4000, 8000, 16000, 30000]);
  assert.deepEqual(TELEMETRY_RETRY_DELAYS_MS, [1000, 2000, 4000, 8000, 10000]);
  assert.deepEqual(CAMERA_RESTART_BACKOFF_MS, [1000, 2000, 4000, 8000, 10000]);
});

test('jitteredBackoffMs 在基础值上加 0-20% 抖动且不超过上限', () => {
  const schedule = [1000, 2000, 4000, 8000, 16000, 30000];
  assert.deepEqual(
    schedule.map((_, index) => jitteredBackoffMs(schedule, index, () => 0)),
    schedule,
  );
  assert.equal(jitteredBackoffMs(schedule, 0, () => 1), 1200);
  assert.equal(jitteredBackoffMs(schedule, 4, () => 1), 19200);
  assert.equal(jitteredBackoffMs(schedule, 5, () => 1), 30000);
  assert.equal(jitteredBackoffMs(schedule, 99, () => 0.5), 30000);
  assert.equal(jitteredBackoffMs(schedule, -5, () => 0), 1000);
  assert.equal(jitteredBackoffMs([500], 0, () => 1), 500);
});

test('RecentRequestIdCache 仅保留最近 256 个请求 ID', () => {
  const cache = new RecentRequestIdCache(3);
  cache.remember('a');
  cache.remember('b');
  cache.remember('c');
  assert.equal(cache.size, 3);
  cache.remember('b');
  assert.equal(cache.size, 3);
  cache.remember('d');
  assert.equal(cache.has('a'), false);
  assert.equal(cache.has('b'), true);
  assert.equal(cache.has('c'), true);
  assert.equal(cache.has('d'), true);
  assert.equal(cache.size, 3);

  const defaultCache = new RecentRequestIdCache();
  for (let index = 0; index < 257; index += 1) {
    defaultCache.remember(`req-${index}`);
  }
  assert.equal(defaultCache.size, 256);
  assert.equal(defaultCache.has('req-0'), false);
  assert.equal(defaultCache.has('req-1'), true);
  assert.equal(defaultCache.has('req-256'), true);
});

test('redactSecretsInText 隐藏推流密钥与 Bearer 令牌', () => {
  const raw =
    'rtmp://rtmp:1935/live/cam-1?key=super-secret-key failed; Authorization: Bearer abc.def.ghi';
  const redacted = redactSecretsInText(raw);
  assert.equal(redacted.includes('super-secret-key'), false);
  assert.equal(redacted.includes('abc.def.ghi'), false);
  assert.match(redacted, /key=\*\*\*/);
  assert.match(redacted, /Bearer \*\*\*/);
});
