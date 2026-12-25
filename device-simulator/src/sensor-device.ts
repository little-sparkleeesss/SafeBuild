import { randomUUID } from 'node:crypto';
import { TELEMETRY_RETRY_DELAYS_MS } from './backoff.js';
import type { DeviceConfig } from './config.js';
import type { DeviceStatus } from './status.js';
import type { TelemetryMetrics } from './protocol.js';
import { DeviceClient, type DeviceClientOptions } from './tcp-device.js';
import type { Pm10Mode } from './types.js';

export interface SensorDeviceOptions extends DeviceClientOptions {
  sampleIntervalMs?: number;
  telemetryAckTimeoutMs?: number;
  telemetryRetryDelaysMs?: readonly number[];
  sampleRandom?: () => number;
}

interface PendingTelemetry {
  requestId: string;
  seq: number;
  ts: number;
  metrics: TelemetryMetrics;
  retryIndex: number;
  inFlight: boolean;
  ackTimer: NodeJS.Timeout | null;
  retryTimer: NodeJS.Timeout | null;
}

export class SensorDevice extends DeviceClient {
  private readonly sampleIntervalMs: number;
  private readonly telemetryAckTimeoutMs: number;
  private readonly telemetryRetryDelaysMs: readonly number[];
  private readonly sampleRandom: () => number;

  private scenario: Pm10Mode = 'NORMAL';
  private seq = 0;
  private pending: PendingTelemetry | null = null;
  private sampleTimer: NodeJS.Timeout | null = null;

  constructor(device: DeviceConfig, options: SensorDeviceOptions) {
    super(device, options);
    this.sampleIntervalMs = options.sampleIntervalMs ?? 1000;
    this.telemetryAckTimeoutMs = options.telemetryAckTimeoutMs ?? 3000;
    this.telemetryRetryDelaysMs = options.telemetryRetryDelaysMs ?? TELEMETRY_RETRY_DELAYS_MS;
    this.sampleRandom = options.sampleRandom ?? Math.random;
  }

  getScenario(): Pm10Mode {
    return this.scenario;
  }

  setScenario(mode: Pm10Mode): void {
    if (mode !== 'NORMAL' && mode !== 'EXCEEDED') {
      throw new Error('pm10Mode 必须为 NORMAL 或 EXCEEDED');
    }
    if (this.scenario === mode) {
      return;
    }
    this.scenario = mode;
    this.logger.info(`PM10 场景切换为 ${mode}`);
  }

  getStatus(): DeviceStatus {
    return {
      ...this.commonStatus(),
      scenario: { pm10Mode: this.scenario },
      actuator: null,
    };
  }

  protected override onAuthenticated(): void {
    this.startSamplingTimer();
    if (this.pending) {
      this.logger.info(
        `重连后重发未确认遥测 seq=${this.pending.seq} requestId=${this.pending.requestId}`,
      );
      this.clearPendingTimers(this.pending);
      this.pending.inFlight = false;
      this.sendSample(this.pending, true);
      return;
    }
    this.tick();
  }

  protected override onDisconnected(): void {
    this.stopSamplingTimer();
    if (this.pending) {
      this.clearPendingTimers(this.pending);
      this.pending.inFlight = false;
      this.setPendingRequestId(this.pending.requestId);
      this.logger.info(
        `连接断开, 保留未确认遥测 seq=${this.pending.seq} requestId=${this.pending.requestId}`,
      );
    } else {
      this.setPendingRequestId(null);
    }
  }

  protected override onStopped(): void {
    this.stopSamplingTimer();
    if (this.pending) {
      this.clearPendingTimers(this.pending);
      this.pending.inFlight = false;
    }
  }

  private startSamplingTimer(): void {
    this.stopSamplingTimer();
    if (this.sampleIntervalMs <= 0) {
      return;
    }
    this.sampleTimer = setInterval(() => {
      this.tick();
    }, this.sampleIntervalMs);
  }

  private stopSamplingTimer(): void {
    if (this.sampleTimer) {
      clearInterval(this.sampleTimer);
      this.sampleTimer = null;
    }
  }

  private tick(): void {
    if (this.isStopped() || !this.authenticated || this.pending) {
      return;
    }
    const sample = this.createSample();
    this.pending = sample;
    this.setPendingRequestId(sample.requestId);
    this.logger.debug(
      `生成遥测 seq=${sample.seq} scenario=${this.scenario} pm10=${sample.metrics.pm10}`,
    );
    this.sendSample(sample, false);
  }

  private createSample(): PendingTelemetry {
    this.seq += 1;
    const pm10 =
      this.scenario === 'EXCEEDED'
        ? this.randomInRange(160, 200)
        : this.randomInRange(60, 100);
    const metrics: TelemetryMetrics = {
      pm10,
      noise: this.randomInRange(55, 70),
      temperature: this.randomInRange(20, 28),
      humidity: this.randomInRange(40, 70),
      windSpeed: this.randomInRange(0, 6),
    };
    return {
      requestId: randomUUID(),
      seq: this.seq,
      ts: Date.now(),
      metrics,
      retryIndex: 0,
      inFlight: false,
      ackTimer: null,
      retryTimer: null,
    };
  }

  private randomInRange(min: number, max: number): number {
    const raw = this.sampleRandom();
    const bounded = Math.min(1, Math.max(0, Number.isFinite(raw) ? raw : 0));
    return Number((min + (max - min) * bounded).toFixed(2));
  }

  private sendSample(sample: PendingTelemetry, isRetry: boolean): void {
    if (this.pending !== sample) {
      return;
    }
    this.clearPendingTimers(sample);
    if (this.isStopped() || !this.authenticated) {
      sample.inFlight = false;
      return;
    }
    if (isRetry) {
      this.incrementRetries();
      this.logger.info(
        `重发未确认遥测 seq=${sample.seq} requestId=${sample.requestId} (累计重试 ${this.retries})`,
      );
    }
    sample.inFlight = true;
    this.setPendingRequestId(sample.requestId);
    const ok = this.sendAuthenticated(
      'TELEMETRY',
      sample.requestId,
      { seq: sample.seq, ts: sample.ts, metrics: sample.metrics },
      (ack) => {
        this.handleAck(sample, ack);
      },
    );
    if (!ok) {
      sample.inFlight = false;
      return;
    }
    sample.ackTimer = setTimeout(() => {
      this.handleAckTimeout(sample);
    }, this.telemetryAckTimeoutMs);
  }

  private handleAck(sample: PendingTelemetry, ack: { code: number; message: string }): void {
    if (this.pending !== sample) {
      return;
    }
    if (ack.code === 0) {
      this.clearPendingTimers(sample);
      sample.inFlight = false;
      this.pending = null;
      this.setPendingRequestId(null);
      this.logger.debug(`遥测已确认 seq=${sample.seq} requestId=${sample.requestId}`);
      return;
    }
    if (ack.code === 2001) {
      if (!sample.inFlight) {
        this.logger.debug(`忽略重试等待期间的重复 2001 ACK seq=${sample.seq}`);
        return;
      }
      if (sample.ackTimer) {
        clearTimeout(sample.ackTimer);
        sample.ackTimer = null;
      }
      sample.inFlight = false;
      this.logger.warn(
        `遥测暂不可用 (2001), 保留 requestId 稍后重试 seq=${sample.seq} requestId=${sample.requestId}`,
      );
      this.scheduleRetry(sample);
      return;
    }

    this.clearPendingTimers(sample);
    sample.inFlight = false;
    this.pending = null;
    this.setPendingRequestId(null);
    this.logger.error(
      `遥测被拒绝 code=${ack.code} message=${this.truncateAckMessage(ack.message)} seq=${sample.seq} requestId=${sample.requestId}`,
    );
  }

  private handleAckTimeout(sample: PendingTelemetry): void {
    sample.ackTimer = null;
    if (this.pending !== sample || !sample.inFlight) {
      return;
    }
    sample.inFlight = false;
    this.logger.warn(
      `遥测 ACK 超时 (${this.telemetryAckTimeoutMs}ms), 保留 requestId 重试 seq=${sample.seq} requestId=${sample.requestId}`,
    );
    this.scheduleRetry(sample);
  }

  private scheduleRetry(sample: PendingTelemetry): void {
    if (this.isStopped() || this.pending !== sample) {
      return;
    }
    if (sample.retryTimer) {
      clearTimeout(sample.retryTimer);
      sample.retryTimer = null;
    }
    const delays = this.telemetryRetryDelaysMs;
    const index = Math.min(sample.retryIndex, Math.max(0, delays.length - 1));
    const delay = delays[index] ?? 10000;
    sample.retryIndex += 1;
    this.logger.info(
      `将在 ${delay}ms 后重试遥测 seq=${sample.seq} requestId=${sample.requestId}`,
    );
    sample.retryTimer = setTimeout(() => {
      sample.retryTimer = null;
      if (this.pending !== sample || this.isStopped()) {
        return;
      }
      if (this.authenticated) {
        this.sendSample(sample, true);
      }
    }, delay);
  }

  private clearPendingTimers(sample: PendingTelemetry): void {
    if (sample.ackTimer) {
      clearTimeout(sample.ackTimer);
      sample.ackTimer = null;
    }
    if (sample.retryTimer) {
      clearTimeout(sample.retryTimer);
      sample.retryTimer = null;
    }
  }

  private truncateAckMessage(message: string): string {
    const singleLine = message.replace(/[\r\n]+/g, ' ').trim();
    return singleLine.length > 160 ? `${singleLine.slice(0, 160)}...` : singleLine || '-';
  }
}
