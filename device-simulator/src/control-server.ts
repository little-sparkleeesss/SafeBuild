import http from 'node:http';
import express, { type NextFunction, type Request, type Response } from 'express';
import type { Logger } from './logger.js';
import type { Simulator } from './simulator.js';
import { renderControlPage } from './ui.js';

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function sendError(res: Response, status: number, error: string, message: string): void {
  res.status(status).json({ error, message });
}

export function createControlApp(simulator: Simulator, logger: Logger): express.Express {
  const app = express();
  app.disable('x-powered-by');
  app.use(express.json({ limit: '16kb' }));

  app.get('/health', (_req: Request, res: Response) => {
    res.status(200).json({ status: 'UP' });
  });

  app.get('/control/status', (_req: Request, res: Response) => {
    res.status(200).json(simulator.getStatus());
  });

  app.post('/control/devices/:id/scenario', (req: Request, res: Response) => {
    const deviceId = String(req.params.id ?? '');
    const device = simulator.getDevice(deviceId);
    if (!device) {
      sendError(res, 404, 'DEVICE_NOT_FOUND', '设备不存在');
      return;
    }
    if (!isPlainObject(req.body)) {
      sendError(res, 400, 'INVALID_BODY', '请求体必须为 JSON 对象');
      return;
    }
    const mode = req.body.pm10Mode;
    if (mode !== 'NORMAL' && mode !== 'EXCEEDED') {
      sendError(res, 400, 'INVALID_SCENARIO', 'pm10Mode 必须为 NORMAL 或 EXCEEDED');
      return;
    }
    const result = simulator.setScenario(deviceId, mode);
    if (result === 'NOT_FOUND') {
      sendError(res, 404, 'DEVICE_NOT_FOUND', '设备不存在');
      return;
    }
    if (result === 'NOT_SENSOR') {
      sendError(res, 400, 'NOT_ENV_SENSOR', '仅环境传感器支持 PM10 场景切换');
      return;
    }
    logger.info(`控制接口: 设备 ${deviceId} PM10 场景切换为 ${mode}`);
    res.status(200).json({ ok: true, deviceId, scenario: { pm10Mode: mode } });
  });

  app.post('/control/devices/:id/connection', (req: Request, res: Response) => {
    const deviceId = String(req.params.id ?? '');
    if (!simulator.getDevice(deviceId)) {
      sendError(res, 404, 'DEVICE_NOT_FOUND', '设备不存在');
      return;
    }
    if (!isPlainObject(req.body) || typeof req.body.connected !== 'boolean') {
      sendError(res, 400, 'INVALID_BODY', 'connected 必须为布尔值');
      return;
    }
    const connected = req.body.connected;
    const found = simulator.setConnection(deviceId, connected);
    if (!found) {
      sendError(res, 404, 'DEVICE_NOT_FOUND', '设备不存在');
      return;
    }
    logger.info(`控制接口: 设备 ${deviceId} ${connected ? '恢复连接' : '模拟断网'}`);
    res.status(200).json({ ok: true, deviceId, connected });
  });

  app.post('/control/cameras/:id/push', (req: Request, res: Response) => {
    const cameraId = String(req.params.id ?? '');
    if (!simulator.getCamera(cameraId)) {
      sendError(res, 404, 'CAMERA_NOT_FOUND', '摄像头不存在');
      return;
    }
    if (!isPlainObject(req.body) || typeof req.body.enabled !== 'boolean') {
      sendError(res, 400, 'INVALID_BODY', 'enabled 必须为布尔值');
      return;
    }
    const enabled = req.body.enabled;
    const found = simulator.setCameraPush(cameraId, enabled);
    if (!found) {
      sendError(res, 404, 'CAMERA_NOT_FOUND', '摄像头不存在');
      return;
    }
    logger.info(`控制接口: 摄像头 ${cameraId} ${enabled ? '开始推流' : '停止推流'}`);
    res.status(200).json({ ok: true, cameraId, enabled });
  });

  app.get('/', (_req: Request, res: Response) => {
    res.status(200).type('html').send(renderControlPage());
  });

  app.use((_req: Request, res: Response) => {
    sendError(res, 404, 'NOT_FOUND', '接口不存在');
  });

  app.use((error: unknown, _req: Request, res: Response, _next: NextFunction) => {
    const details = isPlainObject(error) ? error : {};
    const type = typeof details.type === 'string' ? details.type : '';
    if (type === 'entity.parse.failed') {
      sendError(res, 400, 'INVALID_JSON', '请求体不是合法 JSON');
      return;
    }
    if (type === 'entity.too.large') {
      sendError(res, 413, 'PAYLOAD_TOO_LARGE', '请求体过大');
      return;
    }
    const message = error instanceof Error ? error.message : String(error);
    logger.error(`控制接口异常: ${message}`);
    sendError(res, 500, 'INTERNAL_ERROR', '服务器内部错误');
  });

  return app;
}

export interface RunningControlServer {
  app: express.Express;
  server: http.Server;
  port: number;
  close(): Promise<void>;
}

export function startControlServer(
  simulator: Simulator,
  logger: Logger,
  port: number,
  host: string = '0.0.0.0',
): Promise<RunningControlServer> {
  const app = createControlApp(simulator, logger);
  const server = http.createServer(app);
  return new Promise<RunningControlServer>((resolve, reject) => {
    const onError = (error: NodeJS.ErrnoException): void => {
      server.removeListener('listening', onListening);
      reject(error);
    };
    const onListening = (): void => {
      server.removeListener('error', onError);
      const address = server.address();
      const boundPort = typeof address === 'object' && address !== null ? address.port : port;
      resolve({
        app,
        server,
        port: boundPort,
        close: () =>
          new Promise<void>((closeResolve) => {
            server.close(() => {
              closeResolve();
            });
            server.closeAllConnections();
          }),
      });
    };
    server.once('error', onError);
    server.once('listening', onListening);
    server.listen(port, host);
  });
}
