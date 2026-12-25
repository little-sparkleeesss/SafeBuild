import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { DeviceConfig } from '../src/config.js';
import type { Envelope, TelemetryPayload } from '../src/protocol.js';
import { SensorDevice } from '../src/sensor-device.js';
import { MockTcpServer, delay, silentLogger, waitFor } from './helpers.js';

const SENSOR_CONFIG: DeviceConfig = {
  id: 'sensor-1',
  name: '环境传感器-材料堆场',
  type: 'ENV_SENSOR',
  pointId: 'point-1',
  secret: 'sensor-test-secret',
};

function telemetryData(frame: Envelope): TelemetryPayload {
  assert.equal(frame.type, 'TELEMETRY');
  return frame.data as TelemetryPayload;
}

test('传感器认证, 2001 同 requestId 重试, ACK 前不生成新样本, 心跳正常', async (t) => {
  const authFrames: Envelope[] = [];
  const telemetry: Envelope[] = [];
  const pings: Envelope[] = [];
  const server = new MockTcpServer((frame, ctx) => {
    if (frame.type === 'AUTH') {
      authFrames.push(frame);
      const data = frame.data as { deviceId?: string; secret?: string };
      if (data.deviceId === SENSOR_CONFIG.id && data.secret === SENSOR_CONFIG.secret) {
        ctx.ack(frame.requestId, 0);
      } else {
        ctx.ack(frame.requestId, 1002, 'unauthenticated');
      }
      return;
    }
    if (frame.type === 'PING') {
      pings.push(frame);
      ctx.pong(frame.requestId);
      return;
    }
    if (frame.type === 'TELEMETRY') {
      telemetry.push(frame);
      if (telemetry.length === 1) {
        ctx.ack(frame.requestId, 2001, 'temporarily unavailable');
      } else if (telemetry.length === 2) {
        // 暂不确认重试帧, 用于验证无新样本生成
      } else if (telemetry.length === 3) {
        ctx.ack(frame.requestId, 0, 'ok');
      }
    }
  });
  await server.start();

  const device = new SensorDevice(SENSOR_CONFIG, {
    host: '127.0.0.1',
    port: server.port,
    logger: silentLogger(),
    sampleIntervalMs: 30,
    telemetryAckTimeoutMs: 400,
    telemetryRetryDelaysMs: [40, 60],
    heartbeatIntervalMs: 40,
    heartbeatTimeoutMs: 120,
    reconnectDelaysMs: [20],
    random: () => 0,
    sampleRandom: () => 0.5,
  });
  t.after(async () => {
    device.stop();
    await server.stop();
  });

  device.start();
  await waitFor(() => device.authenticated, '传感器认证成功');
  await waitFor(() => telemetry.length >= 2, '收到 2001 重试帧');
  assert.equal(authFrames.length, 1);
  assert.equal(authFrames[0]?.requestId.length, 36);
  assert.deepEqual(authFrames[0]?.data, {
    deviceId: SENSOR_CONFIG.id,
    secret: SENSOR_CONFIG.secret,
  });

  const first = telemetry[0]!;
  const retry = telemetry[1]!;
  assert.equal(retry.requestId, first.requestId);
  assert.deepEqual(retry.data, first.data);
  const firstData = telemetryData(first);
  assert.equal(firstData.seq, 1);
  assert.ok(firstData.ts > 0);
  assert.ok(firstData.metrics.pm10 >= 60 && firstData.metrics.pm10 <= 100);
  assert.ok(firstData.metrics.noise >= 55 && firstData.metrics.noise <= 70);
  assert.ok(firstData.metrics.temperature >= 20 && firstData.metrics.temperature <= 28);
  assert.ok(firstData.metrics.humidity >= 40 && firstData.metrics.humidity <= 70);
  assert.ok(firstData.metrics.windSpeed >= 0 && firstData.metrics.windSpeed <= 6);

  // 保持未确认, 跨过多个采样周期与心跳周期也不应生成新样本
  await delay(170);
  assert.equal(telemetry.length, 2);
  assert.equal(device.retries, 1);
  assert.equal(device.getStatus().pendingRequestId, first.requestId);
  assert.ok(pings.length >= 2, `应发送心跳 PING, 实际 ${pings.length}`);
  assert.equal(server.connections.length, 1);

  const socket = server.latestSocket;
  assert.ok(socket);
  server.ackTo(socket, retry.requestId, 0, 'ok');
  await waitFor(() => telemetry.length >= 3, 'ACK 成功后生成下一条遥测');
  const third = telemetry[2]!;
  assert.notEqual(third.requestId, first.requestId);
  const thirdData = telemetryData(third);
  assert.equal(thirdData.seq, 2);
  assert.equal(thirdData.metrics.pm10, 80);

  server.ackTo(socket, third.requestId, 0, 'ok');
  await waitFor(
    () => device.pendingRequestId !== third.requestId,
    '第三条遥测 ACK 已被处理',
  );
  const statusBeforeStop = device.getStatus();
  assert.equal(statusBeforeStop.connected, true);
  assert.equal(statusBeforeStop.authenticated, true);
  assert.equal(statusBeforeStop.lastAckCode, 0);
  assert.ok(statusBeforeStop.lastAckAt !== null);
  assert.equal(statusBeforeStop.retries, 1);
  assert.equal(statusBeforeStop.reconnects, 0);
  assert.deepEqual(statusBeforeStop.scenario, { pm10Mode: 'NORMAL' });
  assert.equal(statusBeforeStop.actuator, null);
  device.stop();
  assert.equal(device.connected, false);
});

test('传感器 ACK 超时后沿用原 requestId 重试', async (t) => {
  const telemetry: Envelope[] = [];
  const server = new MockTcpServer((frame, ctx) => {
    if (frame.type === 'AUTH') {
      ctx.ack(frame.requestId, 0);
    } else if (frame.type === 'TELEMETRY') {
      telemetry.push(frame);
      if (telemetry.length === 2) {
        ctx.ack(frame.requestId, 0, 'ok');
      }
    }
  });
  await server.start();

  const device = new SensorDevice(SENSOR_CONFIG, {
    host: '127.0.0.1',
    port: server.port,
    logger: silentLogger(),
    sampleIntervalMs: 1000,
    telemetryAckTimeoutMs: 50,
    telemetryRetryDelaysMs: [30, 60],
    heartbeatIntervalMs: 0,
    reconnectDelaysMs: [20],
    random: () => 0,
  });
  t.after(async () => {
    device.stop();
    await server.stop();
  });

  device.start();
  await waitFor(() => telemetry.length >= 2, '超时后收到重试遥测');
  const first = telemetry[0]!;
  const retry = telemetry[1]!;
  assert.equal(retry.requestId, first.requestId);
  assert.deepEqual(retry.data, first.data);
  assert.equal(telemetryData(first).seq, 1);
  assert.equal(device.retries, 1);
  await waitFor(() => device.pendingRequestId === null, '重试帧 ACK 成功后清空待确认');
  assert.equal(telemetry.length, 2);
  assert.equal(device.lastAckCode, 0);
  assert.equal(telemetryData(retry).seq, 1);
});

test('传感器业务错误不重试并继续新样本, 场景切换为 EXCEEDED 后 PM10 超限', async (t) => {
  const telemetry: Envelope[] = [];
  const server = new MockTcpServer((frame, ctx) => {
    if (frame.type === 'AUTH') {
      ctx.ack(frame.requestId, 0);
    } else if (frame.type === 'TELEMETRY') {
      telemetry.push(frame);
      if (telemetry.length === 1) {
        ctx.ack(frame.requestId, 1001, 'invalid message');
      } else {
        ctx.ack(frame.requestId, 0, 'ok');
      }
    }
  });
  await server.start();

  const device = new SensorDevice(SENSOR_CONFIG, {
    host: '127.0.0.1',
    port: server.port,
    logger: silentLogger(),
    sampleIntervalMs: 80,
    telemetryAckTimeoutMs: 500,
    telemetryRetryDelaysMs: [20],
    heartbeatIntervalMs: 0,
    reconnectDelaysMs: [20],
    random: () => 0,
  });
  t.after(async () => {
    device.stop();
    await server.stop();
  });

  device.start();
  await waitFor(() => telemetry.length >= 1, '收到第一条遥测');
  const first = telemetryData(telemetry[0]!);
  assert.equal(first.seq, 1);
  assert.ok(first.metrics.pm10 >= 60 && first.metrics.pm10 <= 100);

  device.setScenario('EXCEEDED');
  assert.deepEqual(device.getStatus().scenario, { pm10Mode: 'EXCEEDED' });
  await waitFor(() => telemetry.length >= 2, '业务错误后生成新样本');
  const second = telemetry[1]!;
  const secondData = telemetryData(second);
  assert.notEqual(second.requestId, telemetry[0]!.requestId);
  assert.equal(secondData.seq, 2);
  assert.ok(secondData.metrics.pm10 >= 160 && secondData.metrics.pm10 <= 200);
  assert.ok(secondData.metrics.noise >= 55 && secondData.metrics.noise <= 70);
  assert.equal(device.retries, 0);
});

test('模拟断网暂停重连, 恢复后重新认证并沿用原 requestId 重发未确认遥测', async (t) => {
  const telemetry: Envelope[] = [];
  const authFrames: Envelope[] = [];
  const server = new MockTcpServer((frame, ctx) => {
    if (frame.type === 'AUTH') {
      authFrames.push(frame);
      ctx.ack(frame.requestId, 0);
    } else if (frame.type === 'TELEMETRY') {
      telemetry.push(frame);
    }
  });
  await server.start();

  const device = new SensorDevice(SENSOR_CONFIG, {
    host: '127.0.0.1',
    port: server.port,
    logger: silentLogger(),
    sampleIntervalMs: 1000,
    telemetryAckTimeoutMs: 5000,
    telemetryRetryDelaysMs: [30],
    heartbeatIntervalMs: 0,
    reconnectDelaysMs: [25],
    random: () => 0,
  });
  t.after(async () => {
    device.stop();
    await server.stop();
  });

  device.start();
  await waitFor(() => device.authenticated && telemetry.length === 1, '首次连接并发送遥测');
  const first = telemetry[0]!;
  const firstRequestId = first.requestId;

  device.setSimulatedConnection(false);
  await waitFor(
    () => device.simulateDown && !device.connected,
    '模拟断网状态生效',
  );
  assert.equal(device.pendingRequestId, firstRequestId);
  assert.equal(device.retries, 0);
  await delay(120);
  assert.equal(server.connections.length, 1, '模拟断网期间不应重连');
  assert.equal(device.reconnects, 0);

  device.setSimulatedConnection(true);
  await waitFor(
    () => server.connections.length === 2 && telemetry.length >= 2,
    '恢复后立即重连并重发遥测',
  );
  const second = telemetry[1]!;
  assert.equal(second.requestId, firstRequestId);
  assert.deepEqual(second.data, first.data);
  assert.equal(device.authenticated, true);
  assert.equal(device.reconnects, 1);
  assert.equal(device.retries, 1);
  assert.equal(authFrames.length, 2);

  const socket = server.latestSocket;
  assert.ok(socket);
  server.ackTo(socket, firstRequestId, 0, 'ok');
  await waitFor(() => device.pendingRequestId === null, '重连重发后收到 ACK');
  assert.equal(device.getStatus().simulateDown, false);
  assert.equal(telemetryData(second).seq, 1);
});

test('服务端断开触发自动重连并重新认证', async (t) => {
  const authFrames: Envelope[] = [];
  let droppedOnce = false;
  const server = new MockTcpServer((frame, ctx) => {
    if (frame.type === 'AUTH') {
      authFrames.push(frame);
      ctx.ack(frame.requestId, 0);
    } else if (frame.type === 'TELEMETRY' && !droppedOnce) {
      droppedOnce = true;
      ctx.ack(frame.requestId, 0, 'ok');
      ctx.socket.destroy();
    }
  });
  await server.start();

  const device = new SensorDevice(SENSOR_CONFIG, {
    host: '127.0.0.1',
    port: server.port,
    logger: silentLogger(),
    sampleIntervalMs: 1000,
    telemetryAckTimeoutMs: 500,
    heartbeatIntervalMs: 0,
    reconnectDelaysMs: [20],
    random: () => 0,
  });
  t.after(async () => {
    device.stop();
    await server.stop();
  });

  device.start();
  await waitFor(
    () => server.connections.length >= 2 && device.reconnects >= 1 && device.authenticated,
    '服务端断开后自动重连并认证',
    2000,
  );
  assert.equal(authFrames.length, 2);
  assert.equal(device.retries, 0);
  assert.equal(device.reconnects, 1);
});
