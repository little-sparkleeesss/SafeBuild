import assert from 'node:assert/strict';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import { runProvision } from '../src/provision.js';

interface MockPoint {
  id: string;
  name: string;
  x: number;
  y: number;
  z: number;
}

interface MockDevice {
  id: string;
  name: string;
  type: 'ENV_SENSOR' | 'SPRINKLER' | 'CAMERA';
  pointId: string;
  enabled: boolean;
  credential: string;
  generation: number;
}

interface MockApiState {
  points: MockPoint[];
  devices: MockDevice[];
  calls: Array<{ method: string; path: string; body: unknown }>;
  logins: number;
  resets: number;
}

interface MockApi {
  url: string;
  state: MockApiState;
  close: () => Promise<void>;
}

const VALID_USER = 'admin';
const VALID_PASSWORD = 'admin-test-password';
const TOKEN = 'jwt-mock-token-do-not-print';

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

async function readJsonBody(req: http.IncomingMessage): Promise<unknown> {
  let raw = '';
  for await (const chunk of req) {
    raw += Buffer.isBuffer(chunk) ? chunk.toString('utf8') : String(chunk);
  }
  if (raw.length === 0) {
    return undefined;
  }
  return JSON.parse(raw);
}

function writeEnvelope(
  res: http.ServerResponse,
  httpStatus: number,
  data: unknown,
  message: string = 'ok',
): void {
  const code = httpStatus >= 200 && httpStatus < 300 ? 0 : httpStatus;
  res.writeHead(httpStatus, { 'Content-Type': 'application/json; charset=utf-8' });
  res.end(JSON.stringify({ code, message, data, requestId: 'mock-request' }));
}

function deviceDto(device: MockDevice): Record<string, unknown> {
  return {
    id: device.id,
    name: device.name,
    type: device.type,
    pointId: device.pointId,
    enabled: device.enabled,
  };
}

async function startMockApi(): Promise<MockApi> {
  const state: MockApiState = {
    points: [],
    devices: [],
    calls: [],
    logins: 0,
    resets: 0,
  };
  let nextPoint = 1;
  let nextDevice = 1;

  const server = http.createServer((req, res) => {
    void (async () => {
      const method = req.method ?? 'GET';
      const url = new URL(req.url ?? '/', 'http://127.0.0.1');
      const pathname = url.pathname;
      let body: unknown;
      try {
        body = await readJsonBody(req);
      } catch {
        writeEnvelope(res, 400, null, '请求体不是合法 JSON');
        return;
      }
      state.calls.push({ method, path: `${pathname}${url.search}`, body });

      if (pathname === '/api/v1/auth/login' && method === 'POST') {
        state.logins += 1;
        if (
          isRecord(body) &&
          body.username === VALID_USER &&
          body.password === VALID_PASSWORD
        ) {
          writeEnvelope(res, 200, {
            token: TOKEN,
            expiresAt: Date.now() + 3600000,
            user: { id: 'user-1', username: VALID_USER, role: 'ADMIN' },
          });
        } else {
          writeEnvelope(res, 401, null, '用户名或密码错误');
        }
        return;
      }

      if (req.headers.authorization !== `Bearer ${TOKEN}`) {
        writeEnvelope(res, 401, null, '未认证');
        return;
      }

      if (pathname === '/api/v1/monitoring-points' && method === 'GET') {
        const page = Number(url.searchParams.get('page') ?? '1');
        const size = Number(url.searchParams.get('size') ?? '20');
        const start = (page - 1) * size;
        writeEnvelope(res, 200, {
          items: state.points.slice(start, start + size),
          total: state.points.length,
          page,
          size,
        });
        return;
      }

      if (pathname === '/api/v1/monitoring-points' && method === 'POST') {
        if (
          !isRecord(body) ||
          typeof body.name !== 'string' ||
          typeof body.x !== 'number' ||
          typeof body.y !== 'number' ||
          typeof body.z !== 'number'
        ) {
          writeEnvelope(res, 400, null, '监测点字段不合法');
          return;
        }
        if (state.points.some((point) => point.name === body.name)) {
          writeEnvelope(res, 409, null, '监测点名称已存在');
          return;
        }
        const point: MockPoint = {
          id: `point-${nextPoint}`,
          name: body.name,
          x: body.x,
          y: body.y,
          z: body.z,
        };
        nextPoint += 1;
        state.points.push(point);
        writeEnvelope(res, 200, point);
        return;
      }

      if (pathname === '/api/v1/devices' && method === 'GET') {
        const page = Number(url.searchParams.get('page') ?? '1');
        const size = Number(url.searchParams.get('size') ?? '20');
        const start = (page - 1) * size;
        writeEnvelope(res, 200, {
          items: state.devices.slice(start, start + size).map(deviceDto),
          total: state.devices.length,
          page,
          size,
        });
        return;
      }

      if (pathname === '/api/v1/devices' && method === 'POST') {
        if (
          !isRecord(body) ||
          typeof body.name !== 'string' ||
          typeof body.type !== 'string' ||
          typeof body.pointId !== 'string' ||
          !['ENV_SENSOR', 'SPRINKLER', 'CAMERA'].includes(body.type)
        ) {
          writeEnvelope(res, 400, null, '设备字段不合法');
          return;
        }
        if (!state.points.some((point) => point.id === body.pointId)) {
          writeEnvelope(res, 400, null, '监测点不存在');
          return;
        }
        const id = `device-${nextDevice}`;
        nextDevice += 1;
        const type = body.type as MockDevice['type'];
        const credential =
          type === 'CAMERA'
            ? `stream-key-${id}-gen1`
            : `device-secret-${id}-gen1`;
        const device: MockDevice = {
          id,
          name: body.name,
          type,
          pointId: body.pointId,
          enabled: true,
          credential,
          generation: 1,
        };
        state.devices.push(device);
        const responseData: Record<string, unknown> = { device: deviceDto(device) };
        responseData[type === 'CAMERA' ? 'streamKey' : 'secret'] = credential;
        writeEnvelope(res, 200, responseData);
        return;
      }

      const resetMatch = /^\/api\/v1\/devices\/([^/]+)\/credentials\/reset$/.exec(pathname);
      if (resetMatch && method === 'POST') {
        const deviceId = decodeURIComponent(resetMatch[1] ?? '');
        const device = state.devices.find((item) => item.id === deviceId);
        if (!device) {
          writeEnvelope(res, 404, null, '设备不存在');
          return;
        }
        state.resets += 1;
        device.generation += 1;
        device.credential =
          device.type === 'CAMERA'
            ? `stream-key-${device.id}-gen${device.generation}`
            : `device-secret-${device.id}-gen${device.generation}`;
        const responseData: Record<string, unknown> = { device: deviceDto(device) };
        responseData[device.type === 'CAMERA' ? 'streamKey' : 'secret'] = device.credential;
        writeEnvelope(res, 200, responseData);
        return;
      }

      writeEnvelope(res, 404, null, '接口不存在');
    })().catch((error: unknown) => {
      const message = error instanceof Error ? error.message : String(error);
      writeEnvelope(res, 500, null, `mock API 错误: ${message}`);
    });
  });

  await new Promise<void>((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', () => {
      server.removeListener('error', reject);
      resolve();
    });
  });
  const address = server.address();
  if (typeof address !== 'object' || address === null) {
    throw new Error('无法取得 mock API 端口');
  }
  return {
    url: `http://127.0.0.1:${address.port}`,
    state,
    close: () =>
      new Promise<void>((resolve) => {
        server.close(() => resolve());
        server.closeAllConnections();
      }),
  };
}

function withTempDir<T>(fn: (dir: string) => Promise<T>): Promise<T> {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'provision-test-'));
  return fn(dir).finally(() => {
    fs.rmSync(dir, { recursive: true, force: true });
  });
}

function assertNoSecrets(text: string, secrets: string[]): void {
  for (const secret of secrets) {
    assert.equal(text.includes(secret), false, `日志不应包含敏感值 ${secret}`);
  }
}

test('provision 首次创建监测点/设备/摄像头并写入 0600 配置, 再次运行重置凭据', async (t) => {
  const api = await startMockApi();
  t.after(async () => {
    await api.close();
  });

  await withTempDir(async (dir) => {
    const env = {
      API_BASE_URL: `${api.url}/api/v1`,
      ADMIN_USERNAME: VALID_USER,
      ADMIN_PASSWORD: VALID_PASSWORD,
      SIM_CONFIG: 'nested/runtime-config.json',
      TCP_HOST: 'sim-tcp-host',
      TCP_PORT: '9876',
    };
    const logs1: string[] = [];
    const summary1 = await runProvision({
      env,
      cwd: dir,
      log: (message) => logs1.push(message),
    });
    const outputPath = path.join(dir, 'nested', 'runtime-config.json');
    assert.equal(summary1.outputPath, outputPath);
    assert.deepEqual(summary1.points, { created: 3, existing: 0 });
    assert.deepEqual(summary1.devices, { created: 6, reset: 0 });
    assert.deepEqual(summary1.cameras, { created: 1, reset: 0 });

    const fileStat = fs.statSync(outputPath);
    assert.equal(fileStat.mode & 0o777, 0o600);
    const config1 = JSON.parse(fs.readFileSync(outputPath, 'utf8')) as {
      tcpHost: string;
      tcpPort: number;
      devices: Array<{
        id: string;
        name: string;
        type: string;
        pointId: string;
        secret: string;
      }>;
      cameras: Array<{ id: string; name: string; pointId: string; streamKey: string }>;
    };
    assert.equal(config1.tcpHost, 'sim-tcp-host');
    assert.equal(config1.tcpPort, 9876);
    assert.equal(config1.devices.length, 6);
    assert.deepEqual(
      config1.devices.map((device) => device.name),
      [
        '环境传感器-材料堆场',
        '喷淋器-材料堆场',
        '环境传感器-主入口',
        '喷淋器-主入口',
        '环境传感器-脚手架作业区',
        '喷淋器-脚手架作业区',
      ],
    );
    assert.deepEqual(
      config1.devices.map((device) => device.type),
      ['ENV_SENSOR', 'SPRINKLER', 'ENV_SENSOR', 'SPRINKLER', 'ENV_SENSOR', 'SPRINKLER'],
    );
    assert.equal(config1.cameras.length, 1);
    assert.equal(config1.cameras[0]!.name, '摄像头-主入口');

    const pointByName = new Map(api.state.points.map((point) => [point.name, point]));
    assert.deepEqual(
      api.state.points.map((point) => [point.name, point.x, point.y, point.z]),
      [
        ['材料堆场', 0, 0, 0],
        ['主入口', 12, 0, 6],
        ['脚手架作业区', -8, 0, 10],
      ],
    );
    const mainPoint = pointByName.get('主入口');
    assert.ok(mainPoint);
    assert.equal(config1.cameras[0]!.pointId, mainPoint.id);
    for (const device of config1.devices) {
      const mockDevice = api.state.devices.find((item) => item.id === device.id);
      assert.ok(mockDevice);
      assert.equal(device.secret, mockDevice.credential);
      assert.equal(device.name, mockDevice.name);
      assert.equal(device.type, mockDevice.type);
    }
    assert.equal(config1.cameras[0]!.streamKey, api.state.devices.find((d) => d.type === 'CAMERA')?.credential);
    assert.equal(api.state.logins, 1);
    assert.equal(api.state.resets, 0);
    const createPointCalls = api.state.calls.filter(
      (call) => call.method === 'POST' && call.path === '/api/v1/monitoring-points',
    );
    const createDeviceCalls = api.state.calls.filter(
      (call) => call.method === 'POST' && call.path === '/api/v1/devices',
    );
    assert.equal(createPointCalls.length, 3);
    assert.equal(createDeviceCalls.length, 7);

    const secrets1 = [
      VALID_PASSWORD,
      TOKEN,
      ...config1.devices.map((device) => device.secret),
      ...config1.cameras.map((camera) => camera.streamKey),
    ];
    assertNoSecrets(logs1.join('\n'), secrets1);

    const logs2: string[] = [];
    const summary2 = await runProvision({
      env,
      cwd: dir,
      log: (message) => logs2.push(message),
    });
    assert.deepEqual(summary2.points, { created: 0, existing: 3 });
    assert.deepEqual(summary2.devices, { created: 0, reset: 6 });
    assert.deepEqual(summary2.cameras, { created: 0, reset: 1 });
    assert.equal(api.state.logins, 2);
    assert.equal(api.state.resets, 7);
    assert.equal(fs.statSync(outputPath).mode & 0o777, 0o600);

    const config2 = JSON.parse(fs.readFileSync(outputPath, 'utf8')) as typeof config1;
    assert.equal(config2.devices.length, 6);
    const secrets2 = [
      VALID_PASSWORD,
      TOKEN,
      ...config2.devices.map((device) => device.secret),
      ...config2.cameras.map((camera) => camera.streamKey),
    ];
    assertNoSecrets(logs2.join('\n'), secrets2);
    for (const device of config2.devices) {
      const mockDevice = api.state.devices.find((item) => item.id === device.id);
      assert.ok(mockDevice);
      assert.equal(device.secret, mockDevice.credential);
      assert.notEqual(device.secret, config1.devices.find((item) => item.id === device.id)?.secret);
    }
    assert.notEqual(config2.cameras[0]!.streamKey, config1.cameras[0]!.streamKey);
  });
});

test('provision 缺少环境变量或 API 认证失败时报错且不回显口令', async (t) => {
  const api = await startMockApi();
  t.after(async () => {
    await api.close();
  });

  await withTempDir(async (dir) => {
    await assert.rejects(
      runProvision({ env: {}, cwd: dir, log: () => undefined }),
      (error: unknown) => error instanceof Error && error.message.includes('ADMIN_USERNAME'),
    );

    const wrongPassword = 'wrong-admin-password';
    await assert.rejects(
      runProvision({
        env: {
          API_BASE_URL: `${api.url}/api/v1`,
          ADMIN_USERNAME: VALID_USER,
          ADMIN_PASSWORD: wrongPassword,
          SIM_CONFIG: 'runtime-config.json',
        },
        cwd: dir,
        log: () => undefined,
      }),
      (error: unknown) => {
        assert.ok(error instanceof Error);
        assert.match(error.message, /HTTP 401/);
        assert.equal(error.message.includes(wrongPassword), false);
        return true;
      },
    );
    assert.equal(fs.existsSync(path.join(dir, 'runtime-config.json')), false);
  });
});
