export const PROTOCOL_VERSION = 1;
export const MAX_FRAME_SIZE = 64 * 1024;

export interface Envelope<T = unknown> {
  version: number;
  type: string;
  requestId: string;
  data: T;
}

export interface AckData {
  code: number;
  message: string;
  data?: unknown;
}

export interface TelemetryMetrics {
  pm10: number;
  noise: number;
  temperature: number;
  humidity: number;
  windSpeed: number;
}

export interface TelemetryPayload {
  seq: number;
  ts: number;
  metrics: TelemetryMetrics;
}

export interface StatePayload {
  state: 'IDLE' | 'SPRAYING';
}

export interface CommandPayload {
  action: string;
  durationSec?: unknown;
}

export interface CommandAckPayload {
  accepted: boolean;
  state?: 'IDLE' | 'SPRAYING';
  reason?: string;
}

export class ProtocolFrameError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'ProtocolFrameError';
  }
}

export function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function isValidEnvelope(value: unknown): value is Envelope {
  if (!isRecord(value)) {
    return false;
  }
  return (
    typeof value.version === 'number' &&
    Number.isFinite(value.version) &&
    typeof value.type === 'string' &&
    value.type.length > 0 &&
    typeof value.requestId === 'string' &&
    value.requestId.length > 0 &&
    isRecord(value.data)
  );
}

export function parseAckData(value: unknown): AckData | null {
  if (!isRecord(value)) {
    return null;
  }
  if (typeof value.code !== 'number' || !Number.isFinite(value.code)) {
    return null;
  }
  if (value.message !== undefined && typeof value.message !== 'string') {
    return null;
  }
  const ack: AckData = {
    code: value.code,
    message: typeof value.message === 'string' ? value.message : '',
  };
  if ('data' in value) {
    ack.data = value.data;
  }
  return ack;
}

export function encodeFrame(envelope: Envelope): Buffer {
  let json: string;
  try {
    json = JSON.stringify(envelope);
  } catch (error) {
    throw new ProtocolFrameError(
      `无法序列化帧: ${error instanceof Error ? error.message : String(error)}`,
    );
  }
  const payload = Buffer.from(json, 'utf8');
  if (payload.length === 0) {
    throw new ProtocolFrameError('帧内容为空');
  }
  if (payload.length > MAX_FRAME_SIZE) {
    throw new ProtocolFrameError(`帧长度 ${payload.length} 超过上限 ${MAX_FRAME_SIZE}`);
  }
  const frame = Buffer.allocUnsafe(4 + payload.length);
  frame.writeUInt32BE(payload.length, 0);
  payload.copy(frame, 4);
  return frame;
}

const utf8Decoder = new TextDecoder('utf-8', { fatal: true });

export class FrameDecoder {
  private buffer: Buffer = Buffer.alloc(0);

  get bufferedBytes(): number {
    return this.buffer.length;
  }

  reset(): void {
    this.buffer = Buffer.alloc(0);
  }

  push(chunk: Buffer): Envelope[] {
    if (chunk.length === 0) {
      return [];
    }
    this.buffer = this.buffer.length === 0 ? Buffer.from(chunk) : Buffer.concat([this.buffer, chunk]);
    const frames: Envelope[] = [];

    while (this.buffer.length >= 4) {
      const length = this.buffer.readUInt32BE(0);
      if (length === 0) {
        throw new ProtocolFrameError('非法帧长度 0');
      }
      if (length > MAX_FRAME_SIZE) {
        throw new ProtocolFrameError(`帧长度 ${length} 超过上限 ${MAX_FRAME_SIZE}`);
      }
      if (this.buffer.length < 4 + length) {
        break;
      }
      const payload = this.buffer.subarray(4, 4 + length);
      this.buffer = this.buffer.subarray(4 + length);

      let text: string;
      try {
        text = utf8Decoder.decode(payload);
      } catch {
        throw new ProtocolFrameError('帧内容不是合法 UTF-8');
      }

      let parsed: unknown;
      try {
        parsed = JSON.parse(text);
      } catch {
        throw new ProtocolFrameError('帧内容不是合法 JSON');
      }

      if (!isValidEnvelope(parsed)) {
        throw new ProtocolFrameError('帧缺少合法信封字段');
      }
      frames.push(parsed);
    }

    return frames;
  }
}
