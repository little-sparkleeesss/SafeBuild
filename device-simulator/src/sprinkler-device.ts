import { randomUUID } from 'node:crypto';
import type { DeviceConfig } from './config.js';
import { isRecord, type CommandAckPayload, type StatePayload } from './protocol.js';
import { RecentRequestIdCache } from './recent-ids.js';
import type { DeviceStatus } from './status.js';
import { DeviceClient, type DeviceClientOptions } from './tcp-device.js';
import type { ActuatorState } from './types.js';

export interface SprinklerDeviceOptions extends DeviceClientOptions {
  stateIntervalMs?: number;
  defaultDurationSec?: number;
  minDurationSec?: number;
  maxDurationSec?: number;
}

export class SprinklerDevice extends DeviceClient {
  private readonly stateIntervalMs: number;
  private readonly defaultDurationSec: number;
  private readonly minDurationSec: number;
  private readonly maxDurationSec: number;
  private readonly recentRequestIds = new RecentRequestIdCache(256);

  private actuatorState: ActuatorState = 'IDLE';
  private stopAtValue: number | null = null;
  private stopTimer: NodeJS.Timeout | null = null;
  private stateTimer: NodeJS.Timeout | null = null;

  constructor(device: DeviceConfig, options: SprinklerDeviceOptions) {
    super(device, options);
    this.stateIntervalMs = options.stateIntervalMs ?? 15000;
    this.minDurationSec = options.minDurationSec ?? 1;
    this.maxDurationSec = options.maxDurationSec ?? 300;
    if (
      !Number.isFinite(this.minDurationSec) ||
      !Number.isFinite(this.maxDurationSec) ||
      this.minDurationSec <= 0 ||
      this.maxDurationSec < this.minDurationSec
    ) {
      throw new Error('喷淋时长范围配置不合法');
    }
    const rawDefault = options.defaultDurationSec;
    this.defaultDurationSec =
      rawDefault !== undefined && Number.isFinite(rawDefault)
        ? Math.min(this.maxDurationSec, Math.max(this.minDurationSec, rawDefault))
        : Math.min(this.maxDurationSec, Math.max(this.minDurationSec, 60));
  }

  getStatus(): DeviceStatus {
    return {
      ...this.commonStatus(),
      scenario: null,
      actuator: { state: this.actuatorState, stopAt: this.stopAtValue },
    };
  }

  protected override onAuthenticated(): void {
    this.startStateTimer();
    this.logger.info(`认证后立即上报当前 STATE=${this.actuatorState}`);
    this.sendState();
  }

  protected override onDisconnected(): void {
    this.stopStateTimer();
    this.setPendingRequestId(null);
  }

  protected override onStopped(): void {
    this.stopStateTimer();
    this.clearStopTimer();
  }

  protected override onCommand(requestId: string, data: unknown): void {
    if (this.recentRequestIds.has(requestId)) {
      this.logger.info(
        `收到重复 COMMAND id=${requestId}, 仅回执不重复执行, 当前状态=${this.actuatorState}`,
      );
      this.sendCommandAck(requestId, {
        accepted: true,
        state: this.actuatorState,
        reason: 'DUPLICATE',
      });
      return;
    }

    if (!isRecord(data)) {
      this.rejectCommand(requestId, 'INVALID_COMMAND');
      return;
    }
    const action = data.action;
    if (action === 'SPRAY_ON') {
      this.handleSprayOn(requestId, data.durationSec);
      return;
    }
    if (action === 'SPRAY_OFF') {
      this.handleSprayOff(requestId);
      return;
    }
    this.rejectCommand(requestId, 'INVALID_COMMAND');
  }

  private handleSprayOn(requestId: string, rawDurationSec: unknown): void {
    const numericDuration =
      typeof rawDurationSec === 'number' && Number.isFinite(rawDurationSec)
        ? rawDurationSec
        : this.defaultDurationSec;
    const durationSec = this.clampDuration(numericDuration);
    const durationMs = Math.max(1, Math.round(durationSec * 1000));
    const now = Date.now();

    this.recentRequestIds.remember(requestId);
    this.actuatorState = 'SPRAYING';
    this.stopAtValue = now + durationMs;
    this.scheduleAutoStop(durationMs);
    this.logger.info(
      `接受 COMMAND id=${requestId} action=SPRAY_ON durationSec=${durationSec} stopAt=${this.stopAtValue}`,
    );
    this.sendCommandAck(requestId, { accepted: true, state: 'SPRAYING' });
    this.sendState();
  }

  private handleSprayOff(requestId: string): void {
    this.recentRequestIds.remember(requestId);
    this.actuatorState = 'IDLE';
    this.stopAtValue = null;
    this.clearStopTimer();
    this.logger.info(`接受 COMMAND id=${requestId} action=SPRAY_OFF, 立即停止喷淋`);
    this.sendCommandAck(requestId, { accepted: true, state: 'IDLE' });
    this.sendState();
  }

  private rejectCommand(requestId: string, reason: string): void {
    this.logger.warn(`拒绝非法 COMMAND id=${requestId} reason=${reason}`);
    this.sendCommandAck(requestId, {
      accepted: false,
      state: this.actuatorState,
      reason,
    });
  }

  private sendCommandAck(commandId: string, payload: CommandAckPayload): void {
    this.setPendingRequestId(commandId);
    const ok = this.sendAuthenticated('COMMAND_ACK', commandId, payload, (ack) => {
      if (this.pendingRequestId === commandId) {
        this.setPendingRequestId(null);
      }
      if (ack.code === 0) {
        this.logger.debug(`COMMAND_ACK 已被后端确认 id=${commandId}`);
      } else {
        this.logger.warn(`COMMAND_ACK 收到错误 ACK id=${commandId} code=${ack.code}`);
      }
    });
    if (!ok && this.pendingRequestId === commandId) {
      this.setPendingRequestId(null);
    }
  }

  private sendState(): void {
    if (!this.authenticated) {
      return;
    }
    const requestId = randomUUID();
    const payload: StatePayload = { state: this.actuatorState };
    this.setPendingRequestId(requestId);
    const ok = this.sendAuthenticated('STATE', requestId, payload, (ack) => {
      if (this.pendingRequestId === requestId) {
        this.setPendingRequestId(null);
      }
      if (ack.code === 0) {
        this.logger.debug(`STATE 已确认 state=${payload.state} id=${requestId}`);
      } else {
        this.logger.warn(
          `STATE 收到错误 ACK code=${ack.code} state=${payload.state} id=${requestId}`,
        );
      }
    });
    if (!ok && this.pendingRequestId === requestId) {
      this.setPendingRequestId(null);
    }
  }

  private startStateTimer(): void {
    this.stopStateTimer();
    if (this.stateIntervalMs <= 0) {
      return;
    }
    this.stateTimer = setInterval(() => {
      if (this.authenticated) {
        this.sendState();
      }
    }, this.stateIntervalMs);
  }

  private stopStateTimer(): void {
    if (this.stateTimer) {
      clearInterval(this.stateTimer);
      this.stateTimer = null;
    }
  }

  private scheduleAutoStop(delayMs: number): void {
    this.clearStopTimer();
    this.stopTimer = setTimeout(() => {
      this.handleAutoStop();
    }, delayMs);
  }

  private handleAutoStop(): void {
    this.stopTimer = null;
    if (this.actuatorState !== 'SPRAYING') {
      return;
    }
    if (this.stopAtValue !== null) {
      const remainingMs = this.stopAtValue - Date.now();
      if (remainingMs > 0) {
        this.stopTimer = setTimeout(() => {
          this.handleAutoStop();
        }, remainingMs);
        return;
      }
    }
    this.actuatorState = 'IDLE';
    this.stopAtValue = null;
    this.logger.info('喷淋时长已到, 自动停止并切换为 IDLE');
    if (this.authenticated) {
      this.sendState();
    }
  }

  private clearStopTimer(): void {
    if (this.stopTimer) {
      clearTimeout(this.stopTimer);
      this.stopTimer = null;
    }
  }

  private clampDuration(value: number): number {
    if (!Number.isFinite(value)) {
      return this.defaultDurationSec;
    }
    return Math.min(this.maxDurationSec, Math.max(this.minDurationSec, value));
  }
}
