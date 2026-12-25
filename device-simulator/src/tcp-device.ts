import net from 'node:net';
import { randomUUID } from 'node:crypto';
import { RECONNECT_BACKOFF_MS, jitteredBackoffMs } from './backoff.js';
import type { DeviceConfig } from './config.js';
import type { Logger } from './logger.js';
import {
  FrameDecoder,
  PROTOCOL_VERSION,
  encodeFrame,
  parseAckData,
  type AckData,
  type Envelope,
} from './protocol.js';
import type { DeviceStatus } from './status.js';

export type AckHandler = (ack: AckData) => void;

export interface DeviceClientOptions {
  host: string;
  port: number;
  logger: Logger;
  authTimeoutMs?: number;
  heartbeatIntervalMs?: number;
  heartbeatTimeoutMs?: number;
  reconnectDelaysMs?: readonly number[];
  random?: () => number;
}

export abstract class DeviceClient {
  readonly id: string;
  readonly name: string;
  readonly type: DeviceConfig['type'];
  readonly pointId: string;

  protected readonly logger: Logger;
  private readonly host: string;
  private readonly port: number;
  private readonly secret: string;
  private readonly authTimeoutMs: number;
  private readonly heartbeatIntervalMs: number;
  private readonly heartbeatTimeoutMs: number;
  private readonly reconnectDelaysMs: readonly number[];
  private readonly random: () => number;

  private socket: net.Socket | null = null;
  private connectedState = false;
  private authenticatedState = false;
  private simulateDownState = false;
  private stopped = false;
  private lastAckAtValue: number | null = null;
  private lastAckCodeValue: number | null = null;
  private retriesValue = 0;
  private reconnectsValue = 0;
  private pendingId: string | null = null;

  private reconnectAttempt = 0;
  private reconnectTimer: NodeJS.Timeout | null = null;
  private hasAuthenticatedOnce = false;

  private authRequestId: string | null = null;
  private authTimer: NodeJS.Timeout | null = null;
  private heartbeatTimer: NodeJS.Timeout | null = null;
  private pongTimer: NodeJS.Timeout | null = null;
  private pendingPingId: string | null = null;
  private readonly ackHandlers = new Map<string, AckHandler>();

  constructor(device: DeviceConfig, options: DeviceClientOptions) {
    this.id = device.id;
    this.name = device.name;
    this.type = device.type;
    this.pointId = device.pointId;
    this.secret = device.secret;
    this.host = options.host;
    this.port = options.port;
    this.logger = options.logger.child(`device:${device.id}`);
    this.authTimeoutMs = options.authTimeoutMs ?? 5000;
    this.heartbeatIntervalMs = options.heartbeatIntervalMs ?? 15000;
    this.heartbeatTimeoutMs = options.heartbeatTimeoutMs ?? 10000;
    this.reconnectDelaysMs = options.reconnectDelaysMs ?? RECONNECT_BACKOFF_MS;
    this.random = options.random ?? Math.random;
  }

  abstract getStatus(): DeviceStatus;

  get connected(): boolean {
    return this.connectedState;
  }

  get authenticated(): boolean {
    return this.authenticatedState;
  }

  get simulateDown(): boolean {
    return this.simulateDownState;
  }

  get retries(): number {
    return this.retriesValue;
  }

  get reconnects(): number {
    return this.reconnectsValue;
  }

  get pendingRequestId(): string | null {
    return this.pendingId;
  }

  get lastAckAt(): number | null {
    return this.lastAckAtValue;
  }

  get lastAckCode(): number | null {
    return this.lastAckCodeValue;
  }

  protected setPendingRequestId(requestId: string | null): void {
    this.pendingId = requestId;
  }

  protected incrementRetries(): void {
    this.retriesValue += 1;
  }

  protected isStopped(): boolean {
    return this.stopped;
  }

  start(): void {
    if (this.stopped) {
      this.stopped = false;
      this.reconnectAttempt = 0;
    }
    if (this.socket || this.reconnectTimer) {
      return;
    }
    this.connect();
  }

  stop(): void {
    if (this.stopped) {
      return;
    }
    this.stopped = true;
    this.clearReconnectTimer();
    const sock = this.socket;
    if (sock) {
      this.dropSocket(sock, false);
    }
    this.onStopped();
    this.logger.debug('设备模拟器已停止');
  }

  setSimulatedConnection(shouldBeConnected: boolean): void {
    if (this.stopped) {
      return;
    }
    if (!shouldBeConnected) {
      if (this.simulateDownState) {
        return;
      }
      this.simulateDownState = true;
      this.clearReconnectTimer();
      this.logger.info('切换为模拟断网, 暂停重连');
      const sock = this.socket;
      if (sock) {
        this.dropSocket(sock, false);
      }
      return;
    }

    const wasDown = this.simulateDownState;
    const hadReconnectTimer = this.reconnectTimer !== null;
    this.simulateDownState = false;
    this.reconnectAttempt = 0;
    this.clearReconnectTimer();
    if (wasDown || hadReconnectTimer) {
      this.logger.info('恢复网络, 立即重连');
    }
    if (!this.socket && !this.connectedState) {
      this.connect();
    }
  }

  protected onAuthenticated(): void {
    // 子类按需覆盖
  }

  protected onDisconnected(): void {
    // 子类按需覆盖
  }

  protected onStopped(): void {
    // 子类按需覆盖
  }

  protected onCommand(requestId: string, _data: unknown): void {
    this.logger.warn(`收到未处理的 COMMAND id=${requestId}`);
  }

  protected sendAuthenticated(
    type: string,
    requestId: string,
    data: unknown,
    ackHandler?: AckHandler,
  ): boolean {
    const sock = this.socket;
    if (!sock || !this.authenticatedState || this.stopped) {
      return false;
    }
    if (ackHandler) {
      this.ackHandlers.set(requestId, ackHandler);
    }
    const ok = this.writeEnvelopeToSocket(sock, {
      version: PROTOCOL_VERSION,
      type,
      requestId,
      data,
    });
    if (!ok && ackHandler && this.ackHandlers.get(requestId) === ackHandler) {
      this.ackHandlers.delete(requestId);
    }
    return ok;
  }

  protected commonStatus(): Pick<
    DeviceStatus,
    | 'id'
    | 'name'
    | 'type'
    | 'pointId'
    | 'connected'
    | 'authenticated'
    | 'lastAckAt'
    | 'lastAckCode'
    | 'retries'
    | 'reconnects'
    | 'pendingRequestId'
    | 'simulateDown'
  > {
    return {
      id: this.id,
      name: this.name,
      type: this.type,
      pointId: this.pointId,
      connected: this.connectedState,
      authenticated: this.authenticatedState,
      lastAckAt: this.lastAckAtValue,
      lastAckCode: this.lastAckCodeValue,
      retries: this.retriesValue,
      reconnects: this.reconnectsValue,
      pendingRequestId: this.pendingId,
      simulateDown: this.simulateDownState,
    };
  }

  private connect(): void {
    if (this.stopped || this.simulateDownState || this.socket || this.connectedState) {
      return;
    }
    this.clearReconnectTimer();
    const sock = net.createConnection({ host: this.host, port: this.port });
    this.socket = sock;
    const decoder = new FrameDecoder();
    sock.setNoDelay(true);

    sock.on('connect', () => {
      this.handleConnect(sock);
    });
    sock.on('data', (chunk: Buffer) => {
      this.handleData(sock, decoder, chunk);
    });
    sock.on('error', (error: Error) => {
      this.handleSocketError(sock, error);
    });
    sock.on('close', () => {
      this.handleSocketClose(sock);
    });
  }

  private handleConnect(sock: net.Socket): void {
    if (this.socket !== sock || this.stopped || this.simulateDownState) {
      this.dropSocket(sock, false);
      return;
    }
    this.connectedState = true;
    this.authenticatedState = false;
    this.logger.debug(`TCP 已连接 ${this.host}:${this.port}`);

    const authId = randomUUID();
    this.authRequestId = authId;
    this.clearAuthTimer();
    this.authTimer = setTimeout(() => {
      if (this.socket === sock && !this.authenticatedState) {
        this.logger.warn(`AUTH 超时 (${this.authTimeoutMs}ms)`);
        this.dropSocket(sock, true);
      }
    }, this.authTimeoutMs);

    const ok = this.writeEnvelopeToSocket(sock, {
      version: PROTOCOL_VERSION,
      type: 'AUTH',
      requestId: authId,
      data: { deviceId: this.id, secret: this.secret },
    });
    if (!ok) {
      this.dropSocket(sock, true);
    }
  }

  private handleData(sock: net.Socket, decoder: FrameDecoder, chunk: Buffer): void {
    if (this.socket !== sock) {
      return;
    }
    let frames: Envelope[];
    try {
      frames = decoder.push(chunk);
    } catch (error) {
      const reason = error instanceof Error ? error.message : String(error);
      this.logger.warn(`TCP 帧解析失败: ${reason}`);
      this.dropSocket(sock, true);
      return;
    }
    for (const frame of frames) {
      if (this.socket !== sock) {
        return;
      }
      try {
        this.handleEnvelope(frame);
      } catch (error) {
        const reason = error instanceof Error ? error.message : String(error);
        this.logger.error(`处理 ${frame.type} 帧异常: ${reason}`);
      }
    }
  }

  private handleEnvelope(envelope: Envelope): void {
    if (envelope.version !== PROTOCOL_VERSION) {
      this.logger.warn(`不支持的协议版本 ${envelope.version}, 忽略 ${envelope.type} 帧`);
      return;
    }

    switch (envelope.type) {
      case 'ACK': {
        const ack = parseAckData(envelope.data);
        if (!ack) {
          this.logger.warn(`收到非法 ACK 帧 id=${envelope.requestId}`);
          return;
        }
        this.lastAckAtValue = Date.now();
        this.lastAckCodeValue = ack.code;
        if (!this.authenticatedState && envelope.requestId === this.authRequestId) {
          this.handleAuthAck(ack);
          return;
        }
        if (!this.authenticatedState) {
          this.logger.debug(`忽略未认证连接上的 ACK id=${envelope.requestId} code=${ack.code}`);
          return;
        }
        const handler = this.ackHandlers.get(envelope.requestId);
        if (!handler) {
          this.logger.debug(`收到无等待者的 ACK id=${envelope.requestId} code=${ack.code}`);
          return;
        }
        this.ackHandlers.delete(envelope.requestId);
        try {
          handler(ack);
        } catch (error) {
          const reason = error instanceof Error ? error.message : String(error);
          this.logger.error(`ACK 处理异常 id=${envelope.requestId}: ${reason}`);
        }
        return;
      }
      case 'PONG': {
        if (this.pendingPingId !== null && envelope.requestId === this.pendingPingId) {
          this.pendingPingId = null;
          this.clearPongTimer();
          this.logger.debug(`收到 PONG id=${envelope.requestId}`);
        } else {
          this.logger.debug(`忽略 PONG id=${envelope.requestId}`);
        }
        return;
      }
      case 'COMMAND': {
        if (!this.authenticatedState) {
          this.logger.debug(`忽略未认证连接上的 COMMAND id=${envelope.requestId}`);
          return;
        }
        this.onCommand(envelope.requestId, envelope.data);
        return;
      }
      default:
        this.logger.debug(`忽略未知帧类型 ${envelope.type}`);
    }
  }

  private handleAuthAck(ack: AckData): void {
    this.clearAuthTimer();
    this.authRequestId = null;
    if (ack.code !== 0) {
      this.logger.warn(
        `设备认证失败 code=${ack.code} message=${this.safeMessage(ack.message)}`,
      );
      const sock = this.socket;
      if (sock) {
        this.dropSocket(sock, true);
      }
      return;
    }

    this.authenticatedState = true;
    if (this.hasAuthenticatedOnce) {
      this.reconnectsValue += 1;
    } else {
      this.hasAuthenticatedOnce = true;
    }
    this.reconnectAttempt = 0;
    this.logger.info(`设备认证成功 name=${this.name} type=${this.type}`);
    this.startHeartbeat();
    this.onAuthenticated();
  }

  private startHeartbeat(): void {
    this.clearHeartbeatTimer();
    this.clearPongTimer();
    this.pendingPingId = null;
    if (this.heartbeatIntervalMs <= 0) {
      return;
    }
    this.heartbeatTimer = setInterval(() => {
      if (!this.authenticatedState || !this.socket) {
        return;
      }
      if (this.pendingPingId !== null) {
        this.logger.warn('心跳 PONG 超时, 重新连接');
        const sock = this.socket;
        if (sock) {
          this.dropSocket(sock, true);
        }
        return;
      }
      const pingId = randomUUID();
      this.pendingPingId = pingId;
      const ok = this.sendAuthenticated('PING', pingId, {});
      if (!ok) {
        this.pendingPingId = null;
        return;
      }
      this.pongTimer = setTimeout(() => {
        if (this.pendingPingId !== pingId) {
          return;
        }
        this.pendingPingId = null;
        this.logger.warn(`心跳 PONG 超时 (${this.heartbeatTimeoutMs}ms), 重新连接`);
        const sock = this.socket;
        if (sock) {
          this.dropSocket(sock, true);
        }
      }, this.heartbeatTimeoutMs);
    }, this.heartbeatIntervalMs);
  }

  private writeEnvelopeToSocket(sock: net.Socket, envelope: Envelope): boolean {
    if (sock.destroyed || !sock.writable) {
      return false;
    }
    let frame: Buffer;
    try {
      frame = encodeFrame(envelope);
    } catch (error) {
      const reason = error instanceof Error ? error.message : String(error);
      this.logger.error(`编码 ${envelope.type} 帧失败: ${reason}`);
      return false;
    }
    try {
      sock.write(frame, (error) => {
        if (error) {
          this.logger.warn(`写出 ${envelope.type} 帧失败: ${error.message}`);
          if (this.socket === sock) {
            this.dropSocket(sock, true);
          }
        }
      });
      return true;
    } catch (error) {
      const reason = error instanceof Error ? error.message : String(error);
      this.logger.warn(`写出 ${envelope.type} 帧异常: ${reason}`);
      this.dropSocket(sock, true);
      return false;
    }
  }

  private handleSocketError(sock: net.Socket, error: Error): void {
    if (this.socket !== sock) {
      return;
    }
    this.logger.warn(`TCP 错误: ${error.message}`);
    this.dropSocket(sock, true);
  }

  private handleSocketClose(sock: net.Socket): void {
    if (this.socket !== sock) {
      return;
    }
    this.dropSocket(sock, true);
  }

  private dropSocket(sock: net.Socket, scheduleReconnect: boolean): void {
    if (this.socket !== sock) {
      return;
    }
    const wasAuthenticated = this.authenticatedState;
    this.socket = null;
    this.connectedState = false;
    this.authenticatedState = false;
    this.clearAuthTimer();
    this.authRequestId = null;
    this.clearHeartbeatTimer();
    this.clearPongTimer();
    this.pendingPingId = null;
    this.ackHandlers.clear();

    sock.removeAllListeners();
    sock.on('error', () => undefined);
    sock.destroy();

    if (wasAuthenticated) {
      this.logger.info('TCP 连接已断开');
    } else {
      this.logger.debug('TCP 连接已释放');
    }
    this.onDisconnected();
    if (scheduleReconnect && !this.stopped && !this.simulateDownState) {
      this.scheduleReconnect();
    }
  }

  private scheduleReconnect(): void {
    if (this.reconnectTimer || this.stopped || this.simulateDownState || this.socket) {
      return;
    }
    const delay = jitteredBackoffMs(this.reconnectDelaysMs, this.reconnectAttempt, this.random);
    this.reconnectAttempt += 1;
    this.logger.info(`将在 ${delay}ms 后重连 (第 ${this.reconnectAttempt} 次)`);
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null;
      this.connect();
    }, delay);
  }

  private clearReconnectTimer(): void {
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
  }

  private clearAuthTimer(): void {
    if (this.authTimer) {
      clearTimeout(this.authTimer);
      this.authTimer = null;
    }
  }

  private clearHeartbeatTimer(): void {
    if (this.heartbeatTimer) {
      clearInterval(this.heartbeatTimer);
      this.heartbeatTimer = null;
    }
  }

  private clearPongTimer(): void {
    if (this.pongTimer) {
      clearTimeout(this.pongTimer);
      this.pongTimer = null;
    }
  }

  private safeMessage(message: string): string {
    const singleLine = message.replace(/[\r\n]+/g, ' ').trim();
    return singleLine.length > 160 ? `${singleLine.slice(0, 160)}...` : singleLine || '-';
  }
}
