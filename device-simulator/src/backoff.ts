export function jitteredBackoffMs(
  scheduleMs: readonly number[],
  attemptIndex: number,
  random: () => number = Math.random,
): number {
  if (scheduleMs.length === 0) {
    throw new Error('退避时间表不能为空');
  }
  const index = Math.max(0, Math.min(attemptIndex, scheduleMs.length - 1));
  const base = scheduleMs[index] ?? scheduleMs[scheduleMs.length - 1] ?? 1000;
  const max = scheduleMs[scheduleMs.length - 1] ?? base;
  const boundedRandom = Math.min(1, Math.max(0, random()));
  const jittered = base + base * 0.2 * boundedRandom;
  return Math.round(Math.min(max, jittered));
}

export const RECONNECT_BACKOFF_MS: readonly number[] = [1000, 2000, 4000, 8000, 16000, 30000];
export const TELEMETRY_RETRY_DELAYS_MS: readonly number[] = [1000, 2000, 4000, 8000, 10000];
export const CAMERA_RESTART_BACKOFF_MS: readonly number[] = [1000, 2000, 4000, 8000, 10000];
