import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { AppConfig } from '../src/config.js';
import { startControlServer, type RunningControlServer } from '../src/control-server.js';
import { Simulator } from '../src/simulator.js';
import { MockTcpServer, delay, silentLogger, waitFor } from './helpers.js';

test('控制服务暴露健康检查, 状态, 场景, 连接, 摄像头推流与 HTML 页面', async (t) => {
  const mockServer = new MockTcpServer((frame, ctx) => {
    if (frame.type === 'AUTH') {
      ctx.ack(frame.requestId, 0);
    } else if (frame.type === 'PING') {
      ctx.pong(frame.requestId);
    } else {
      ctx.ack(frame.requestId, 0);
    }
  });
  await mockServer.start();

  const config: AppConfig = {
    configPath: '/tmp/test-config.json',
    tcpHost: '127.0.0.1',
    tcpPort: mockServer.port,
    rtmpBaseUrl: 'rtmp://127.0.0.1:1935/live',
    testVideo: '/dev/null',
    controlPort: 0,
    logLevel: 'error',
    ffmpegPath: 'true',
    devices: [
      {
        id: 'ctl-sensor-1',
        name: '环境传感器-材料堆场',
        type: 'ENV_SENSOR',
        pointId: 'point-1',
        secret: 'ctl-sensor-secret',
      },
      {
        id: 'ctl-sprinkler-1',
        name: '喷淋器-材料堆场',
        type: 'SPRINKLER',
        pointId: 'point-1',
        secret: 'ctl-sprinkler-secret',
      },
    ],
    cameras: [
      {
        id: 'ctl-camera-1',
        name: '摄像头-主入口',
        pointId: 'point-2',
        streamKey: 'ctl-camera-key',
      },
    ],
  };

  const simulator = new Simulator(config, silentLogger());
  let controlServer: RunningControlServer | null = null;
  t.after(async () => {
    simulator.stop();
    if (controlServer) {
      await controlServer.close();
    }
    await mockServer.stop();
  });
  controlServer = await startControlServer(simulator, silentLogger(), 0, '127.0.0.1');
  const baseUrl = `http://127.0.0.1:${controlServer.port}`;

  for (const device of simulator.devices) {
    device.start();
  }
  await waitFor(
    () => simulator.devices.every((device) => device.authenticated),
    'TCP 设备认证完成',
  );

  const getJson = async (apiPath: string): Promise<{ status: number; body: unknown }> => {
    const response = await fetch(`${baseUrl}${apiPath}`);
    const body: unknown = await response.json();
    return { status: response.status, body };
  };
  const postJson = async (
    apiPath: string,
    payload: unknown,
  ): Promise<{ status: number; body: Record<string, unknown> }> => {
    const response = await fetch(`${baseUrl}${apiPath}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    });
    const body = (await response.json()) as Record<string, unknown>;
    return { status: response.status, body };
  };

  const health = await getJson('/health');
  assert.equal(health.status, 200);
  assert.deepEqual(health.body, { status: 'UP' });

  const statusResponse = await getJson('/control/status');
  assert.equal(statusResponse.status, 200);
  const statusBody = statusResponse.body as {
    devices: Array<Record<string, unknown>>;
    cameras: Array<Record<string, unknown>>;
  };
  assert.equal(statusBody.devices.length, 2);
  assert.equal(statusBody.cameras.length, 1);
  const sensorStatus = statusBody.devices.find((item) => item.id === 'ctl-sensor-1');
  assert.ok(sensorStatus);
  assert.equal(sensorStatus.type, 'ENV_SENSOR');
  assert.equal(sensorStatus.pointId, 'point-1');
  assert.equal(sensorStatus.connected, true);
  assert.equal(sensorStatus.authenticated, true);
  assert.equal(sensorStatus.lastAckCode, 0);
  assert.equal(typeof sensorStatus.lastAckAt, 'number');
  assert.equal(sensorStatus.retries, 0);
  assert.equal(sensorStatus.reconnects, 0);
  assert.equal(sensorStatus.simulateDown, false);
  assert.deepEqual(sensorStatus.scenario, { pm10Mode: 'NORMAL' });
  assert.equal(sensorStatus.actuator, null);
  const sprinklerStatus = statusBody.devices.find((item) => item.id === 'ctl-sprinkler-1');
  assert.ok(sprinklerStatus);
  assert.equal(sprinklerStatus.type, 'SPRINKLER');
  assert.equal(sprinklerStatus.scenario, null);
  assert.deepEqual(sprinklerStatus.actuator, { state: 'IDLE', stopAt: null });
  assert.deepEqual(statusBody.cameras[0], {
    id: 'ctl-camera-1',
    name: '摄像头-主入口',
    pushing: false,
    restarts: 0,
    lastExitCode: null,
  });

  const scenarioOk = await postJson('/control/devices/ctl-sensor-1/scenario', {
    pm10Mode: 'EXCEEDED',
  });
  assert.equal(scenarioOk.status, 200);
  assert.equal((scenarioOk.body as { ok: boolean }).ok, true);
  assert.deepEqual(simulator.getDevice('ctl-sensor-1')?.getStatus().scenario, {
    pm10Mode: 'EXCEEDED',
  });

  assert.equal(
    (await postJson('/control/devices/ctl-sensor-1/scenario', { pm10Mode: 'BAD' })).status,
    400,
  );
  assert.equal(
    (await postJson('/control/devices/ctl-sprinkler-1/scenario', { pm10Mode: 'NORMAL' }))
      .status,
    400,
  );
  assert.equal(
    (await postJson('/control/devices/missing/scenario', { pm10Mode: 'NORMAL' })).status,
    404,
  );
  const invalidJsonResponse = await fetch(`${baseUrl}/control/devices/ctl-sensor-1/scenario`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: '{broken-json',
  });
  assert.equal(invalidJsonResponse.status, 400);
  const invalidJsonBody = (await invalidJsonResponse.json()) as { error: string };
  assert.equal(invalidJsonBody.error, 'INVALID_JSON');

  const disconnectResponse = await postJson('/control/devices/ctl-sensor-1/connection', {
    connected: false,
  });
  assert.equal(disconnectResponse.status, 200);
  await waitFor(
    () => {
      const sensor = simulator.getDevice('ctl-sensor-1');
      return sensor !== undefined && sensor.simulateDown && !sensor.connected;
    },
    '模拟断网生效',
  );
  const connectionCountAfterDown = mockServer.connections.length;
  await delay(120);
  assert.equal(mockServer.connections.length, connectionCountAfterDown, '断网期间不重连');

  const reconnectResponse = await postJson('/control/devices/ctl-sensor-1/connection', {
    connected: true,
  });
  assert.equal(reconnectResponse.status, 200);
  await waitFor(
    () => {
      const sensor = simulator.getDevice('ctl-sensor-1');
      return sensor !== undefined && sensor.authenticated && !sensor.simulateDown;
    },
    '恢复连接立即重连',
  );
  assert.equal(simulator.getDevice('ctl-sensor-1')?.reconnects, 1);
  assert.equal(
    (await postJson('/control/devices/ctl-sensor-1/connection', { connected: 'no' })).status,
    400,
  );
  assert.equal(
    (await postJson('/control/devices/missing/connection', { connected: true })).status,
    404,
  );

  assert.equal(
    (await postJson('/control/cameras/missing/push', { enabled: true })).status,
    404,
  );
  assert.equal(
    (await postJson('/control/cameras/ctl-camera-1/push', { enabled: 'yes' })).status,
    400,
  );
  const pushOn = await postJson('/control/cameras/ctl-camera-1/push', { enabled: true });
  assert.equal(pushOn.status, 200);
  const pushOff = await postJson('/control/cameras/ctl-camera-1/push', { enabled: false });
  assert.equal(pushOff.status, 200);
  assert.equal(simulator.getCamera('ctl-camera-1')?.pushing, false);

  const pageResponse = await fetch(`${baseUrl}/`);
  assert.equal(pageResponse.status, 200);
  assert.match(pageResponse.headers.get('content-type') ?? '', /text\/html/);
  const pageHtml = await pageResponse.text();
  assert.ok(pageHtml.includes('设备模拟器控制台'));
  assert.ok(pageHtml.includes("fetch('/control/status'"));
  assert.ok(pageHtml.includes('注入超限'));
  assert.equal(pageHtml.includes('<script src='), false);
  assert.equal(pageHtml.includes('href="http'), false);

  const notFound = await fetch(`${baseUrl}/unknown-route`);
  assert.equal(notFound.status, 404);
  const notFoundBody = (await notFound.json()) as { error: string };
  assert.equal(notFoundBody.error, 'NOT_FOUND');
});
