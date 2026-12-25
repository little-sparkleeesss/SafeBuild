import net from 'node:net';
import type { Logger } from '../src/logger.js';
import {
  FrameDecoder,
  PROTOCOL_VERSION,
  encodeFrame,
  type AckData,
  type Envelope,
} from '../src/protocol.js';

export interface MockServerContext {
  socket: net.Socket;
  connectionIndex: number;
  send: (envelope: Envelope) => void;
  ack: (requestId: string, code?: number, message?: string, data?: unknown) => void;
  pong: (requestId: string) => void;
}

export interface MockConnection {
  socket: net.Socket;
  frames: Envelope[];
}

export type FrameHandler = (frame: Envelope, ctx: MockServerContext) => void;

export class MockTcpServer {
  port = 0;
  readonly connections: MockConnection[] = [];
  private server: net.Server | null = null;
  private readonly sockets = new Set<net.Socket>();

  constructor(private readonly handler: FrameHandler) {}

  get allFrames(): Envelope[] {
    return this.connections.flatMap((connection) => connection.frames);
  }

  get latestSocket(): net.Socket | undefined {
    const latest = this.connections[this.connections.length - 1];
    return latest?.socket;
  }

  async start(): Promise<void> {
    const server = net.createServer((socket) => {
      this.handleConnection(socket);
    });
    this.server = server;
    await new Promise<void>((resolve, reject) => {
      server.once('error', reject);
      server.listen(0, '127.0.0.1', () => {
        server.removeListener('error', reject);
        resolve();
      });
    });
    const address = server.address();
    if (typeof address !== 'object' || address === null) {
      throw new Error('无法取得 mock TCP 端口');
    }
    this.port = address.port;
  }

  async stop(): Promise<void> {
    for (const socket of this.sockets) {
      socket.destroy();
    }
    this.sockets.clear();
    const server = this.server;
    this.server = null;
    if (!server) {
      return;
    }
    await new Promise<void>((resolve) => {
      server.close(() => resolve());
    });
  }

  sendTo(socket: net.Socket, envelope: Envelope): void {
    if (!socket.destroyed && socket.writable) {
      socket.write(encodeFrame(envelope));
    }
  }

  ackTo(
    socket: net.Socket,
    requestId: string,
    code: number = 0,
    message: string = 'ok',
    data?: unknown,
  ): void {
    const payload: AckData = { code, message };
    if (data !== undefined) {
      payload.data = data;
    }
    this.sendTo(socket, {
      version: PROTOCOL_VERSION,
      type: 'ACK',
      requestId,
      data: payload,
    });
  }

  private handleConnection(socket: net.Socket): void {
    this.sockets.add(socket);
    const connectionIndex = this.connections.length;
    const connection: MockConnection = { socket, frames: [] };
    this.connections.push(connection);
    const decoder = new FrameDecoder();

    socket.on('data', (chunk: Buffer) => {
      let frames: Envelope[];
      try {
        frames = decoder.push(chunk);
      } catch {
        socket.destroy();
        return;
      }
      for (const frame of frames) {
        connection.frames.push(frame);
        this.handler(frame, {
          socket,
          connectionIndex,
          send: (envelope) => this.sendTo(socket, envelope),
          ack: (requestId, code = 0, message = 'ok', data) => {
            this.ackTo(socket, requestId, code, message, data);
          },
          pong: (requestId) => {
            this.sendTo(socket, {
              version: PROTOCOL_VERSION,
              type: 'PONG',
              requestId,
              data: {},
            });
          },
        });
      }
    });
    socket.on('error', () => undefined);
    socket.on('close', () => {
      this.sockets.delete(socket);
    });
  }
}

export function delay(ms: number): Promise<void> {
  return new Promise((resolve) => {
    setTimeout(resolve, ms);
  });
}

export async function waitFor(
  predicate: () => boolean,
  description: string,
  timeoutMs: number = 3000,
): Promise<void> {
  const started = Date.now();
  while (!predicate()) {
    if (Date.now() - started > timeoutMs) {
      throw new Error(`等待超时: ${description}`);
    }
    await delay(10);
  }
}

export function silentLogger(): Logger {
  const noop = (): void => undefined;
  const logger = {
    level: 'error',
    child(): Logger {
      return logger;
    },
    debug: noop,
    info: noop,
    warn: noop,
    error: noop,
  } as unknown as Logger;
  return logger;
}

export function capturingLogger(lines: string[]): Logger {
  const logger = {
    level: 'debug',
    child(): Logger {
      return logger;
    },
    debug(message: string): void {
      lines.push(`DEBUG ${message}`);
    },
    info(message: string): void {
      lines.push(`INFO ${message}`);
    },
    warn(message: string): void {
      lines.push(`WARN ${message}`);
    },
    error(message: string): void {
      lines.push(`ERROR ${message}`);
    },
  } as unknown as Logger;
  return logger;
}
