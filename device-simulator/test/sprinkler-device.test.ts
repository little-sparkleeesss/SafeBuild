import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { DeviceConfig } from '../src/config.js';
import {
  PROTOCOL_VERSION,
  type Envelope,
  type StatePayload,
  type CommandAckPayload,
} from '../src/protocol.js';
import { SprinklerDevice } from '../src/sprinkler-device.js';
import { MockTcpServer, delay, silentLogger, waitFor } from './helpers.js';

const SPRINKLER_CONFIG: DeviceConfig = {
  id: 'sprinkler-1',
  name: '喷淋器-材料堆场',
  type: 'SPRINKLER',
  pointId: 'point-1',
  secret: 'sprinkler-test-secret',
};

function stateOf(frame: Envelope): StatePayload {
  assert.equal(frame.type, 'STATE');
  return frame.data as StatePayload;
}

function commandAckOf(frame: Envelope): CommandAckPayload {
  assert.equal(frame.type, 'COMMAND_ACK');
  return frame.data as CommandAckPayload;
}

function sendCommand(
  server: MockTcpServer,
  requestId: string,
  data: Record<string, unknown>,
): void {
  const socket = server.latestSocket;
  assert.ok(socket, 'mock 服务端应存在活动连接');
  server.sendTo(socket, {
    version: PROTOCOL_VERSION,
    type: 'COMMAND',
    requestId,
    data,
  });
}

interface Recorded {
  states: Envelope[];
  commandAcks: Envelope[];
  authFrames: Envelope[];
}

function createRecordingHandler(recorded: Recorded) {
  return (
    frame: Envelope,
    ctx: {
      ack: (requestId: string, code?: number, message?: string) => void;
      pong: (requestId: string) => void;
    },
  ): void => {
    if (frame.type === 'AUTH') {
      recorded.authFrames.push(frame);
      ctx.ack(frame.requestId, 0);
    } else if (frame.type === 'STATE') {
      recorded.states.push(frame);
      ctx.ack(frame.requestId, 0);
    } else if (frame.type === 'COMMAND_ACK') {
      recorded.commandAcks.push(frame);
      ctx.ack(frame.requestId, 0);
    } else if (frame.type === 'PING') {
      ctx.pong(frame.requestId);
    }
  };
}

test('喷淋器认证后上报 STATE IDLE, SPRAY_ON 接受, 重复命令不重置计时并自动停止', async (t) => {
  const recorded: Recorded = { states: [], commandAcks: [], authFrames: [] };
  const server = new MockTcpServer(createRecordingHandler(recorded));
  await server.start();

  const device = new SprinklerDevice(SPRINKLER_CONFIG, {
    host: '127.0.0.1',
    port: server.port,
    logger: silentLogger(),
    stateIntervalMs: 5000,
    minDurationSec: 0.05,
    maxDurationSec: 30,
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
    () => device.authenticated && recorded.states.length >= 1,
    '认证后立即收到 STATE 上报',
  );
  assert.deepEqual(stateOf(recorded.states[0]!), { state: 'IDLE' });
  assert.deepEqual(device.getStatus().actuator, { state: 'IDLE', stopAt: null });
  assert.equal(device.getStatus().scenario, null);

  sendCommand(server, 'cmd-on-1', { action: 'SPRAY_ON', durationSec: 0.2 });
  await waitFor(
    () => recorded.commandAcks.length >= 1 && recorded.states.length >= 2,
    'SPRAY_ON 收到 COMMAND_ACK 与 STATE',
  );
  assert.equal(recorded.commandAcks[0]!.requestId, 'cmd-on-1');
  assert.deepEqual(commandAckOf(recorded.commandAcks[0]!), {
    accepted: true,
    state: 'SPRAYING',
  });
  assert.deepEqual(stateOf(recorded.states[1]!), { state: 'SPRAYING' });
  const allClientFrames = server.allFrames.map((frame) => frame.type);
  const ackIndex = allClientFrames.lastIndexOf('COMMAND_ACK');
  const stateIndex = allClientFrames.lastIndexOf('STATE');
  assert.ok(ackIndex >= 0 && stateIndex > ackIndex, '应先回 COMMAND_ACK 再上报 STATE');
  const sprayStatus = device.getStatus();
  assert.equal(sprayStatus.actuator?.state, 'SPRAYING');
  assert.ok(sprayStatus.actuator?.stopAt !== null);

  // 重复 requestId (且带不同时长) 只回执 DUPLICATE, 不重置计时, 不重复执行
  sendCommand(server, 'cmd-on-1', { action: 'SPRAY_ON', durationSec: 10 });
  await waitFor(() => recorded.commandAcks.length >= 2, '重复命令回执');
  assert.equal(recorded.commandAcks[1]!.requestId, 'cmd-on-1');
  assert.deepEqual(commandAckOf(recorded.commandAcks[1]!), {
    accepted: true,
    state: 'SPRAYING',
    reason: 'DUPLICATE',
  });
  assert.equal(recorded.states.length, 2);

  await waitFor(() => recorded.states.length >= 3, '按原定时长自动停止', 1500);
  assert.deepEqual(stateOf(recorded.states[2]!), { state: 'IDLE' });
  assert.deepEqual(device.getStatus().actuator, { state: 'IDLE', stopAt: null });

  sendCommand(server, 'cmd-off-1', { action: 'SPRAY_OFF' });
  await waitFor(
    () => recorded.commandAcks.length >= 3 && recorded.states.length >= 4,
    'SPRAY_OFF 回执与状态上报',
  );
  assert.deepEqual(commandAckOf(recorded.commandAcks[2]!), {
    accepted: true,
    state: 'IDLE',
  });
  assert.deepEqual(stateOf(recorded.states[3]!), { state: 'IDLE' });

  sendCommand(server, 'cmd-off-1', { action: 'SPRAY_OFF' });
  await waitFor(() => recorded.commandAcks.length >= 4, '重复 SPRAY_OFF 回执');
  assert.deepEqual(commandAckOf(recorded.commandAcks[3]!), {
    accepted: true,
    state: 'IDLE',
    reason: 'DUPLICATE',
  });
  assert.equal(recorded.states.length, 4);
});

test('新 SPRAY_ON 重置喷淋计时, 缺省时长 60 秒与上限 300 秒钳制生效', async (t) => {
  const recorded: Recorded = { states: [], commandAcks: [], authFrames: [] };
  const server = new MockTcpServer(createRecordingHandler(recorded));
  await server.start();

  const device = new SprinklerDevice(SPRINKLER_CONFIG, {
    host: '127.0.0.1',
    port: server.port,
    logger: silentLogger(),
    stateIntervalMs: 5000,
    minDurationSec: 0.05,
    maxDurationSec: 300,
    heartbeatIntervalMs: 0,
    reconnectDelaysMs: [20],
    random: () => 0,
  });
  t.after(async () => {
    device.stop();
    await server.stop();
  });

  device.start();
  await waitFor(() => device.authenticated && recorded.states.length >= 1, '初始 STATE');

  // 第一条命令 1.5 秒, 第二条新 requestId 0.2 秒应重置并更早停止
  sendCommand(server, 'cmd-reset-a', { action: 'SPRAY_ON', durationSec: 1.5 });
  await waitFor(() => recorded.states.length >= 2, '第一条 SPRAY_ON');
  const stopAt1 = device.getStatus().actuator?.stopAt;
  assert.ok(typeof stopAt1 === 'number');

  sendCommand(server, 'cmd-reset-b', { action: 'SPRAY_ON', durationSec: 0.2 });
  await waitFor(() => recorded.states.length >= 3, '第二条 SPRAY_ON 重置计时');
  const stopAt2 = device.getStatus().actuator?.stopAt;
  assert.ok(typeof stopAt2 === 'number');
  assert.ok(stopAt2 < stopAt1, '新 requestId 应重置 stopAt');
  const resetAt = Date.now();
  await waitFor(() => recorded.states.length >= 4, '按新时长自动停止', 900);
  const elapsed = Date.now() - resetAt;
  assert.ok(elapsed < 800, `应在新时长附近停止, 实际 ${elapsed}ms`);

  // 省略 durationSec 时默认 60 秒
  const beforeDefault = Date.now();
  sendCommand(server, 'cmd-default', { action: 'SPRAY_ON' });
  await waitFor(() => recorded.commandAcks.some((frame) => frame.requestId === 'cmd-default'), '缺省时长命令');
  const defaultStopAt = device.getStatus().actuator?.stopAt;
  assert.ok(typeof defaultStopAt === 'number');
  const defaultDelta = defaultStopAt - beforeDefault;
  assert.ok(defaultDelta >= 59000 && defaultDelta <= 61000, `默认时长应约 60 秒, 实际 ${defaultDelta}ms`);

  // 超大时长钳制到 300 秒
  const beforeMax = Date.now();
  sendCommand(server, 'cmd-max', { action: 'SPRAY_ON', durationSec: 99999 });
  await waitFor(() => recorded.commandAcks.some((frame) => frame.requestId === 'cmd-max'), '上限钳制命令');
  const maxStopAt = device.getStatus().actuator?.stopAt;
  assert.ok(typeof maxStopAt === 'number');
  const maxDelta = maxStopAt - beforeMax;
  assert.ok(maxDelta >= 299000 && maxDelta <= 301000, `时长上限应约 300 秒, 实际 ${maxDelta}ms`);

  sendCommand(server, 'cmd-stop', { action: 'SPRAY_OFF' });
  await waitFor(() => recorded.commandAcks.some((frame) => frame.requestId === 'cmd-stop'), '停止命令');
  assert.deepEqual(device.getStatus().actuator, { state: 'IDLE', stopAt: null });

  // 非法动作被拒绝且不执行
  sendCommand(server, 'cmd-invalid', { action: 'SPRAY_SIDEWAYS' });
  await waitFor(
    () => recorded.commandAcks.some((frame) => frame.requestId === 'cmd-invalid'),
    '非法动作回执',
  );
  const invalidAck = recorded.commandAcks.find((frame) => frame.requestId === 'cmd-invalid');
  assert.ok(invalidAck);
  assert.deepEqual(commandAckOf(invalidAck), {
    accepted: false,
    state: 'IDLE',
    reason: 'INVALID_COMMAND',
  });
});

test('断网期间定时器仍自动停止, 重连立即上报 STATE IDLE 且去重表保留', async (t) => {
  const recorded: Recorded = { states: [], commandAcks: [], authFrames: [] };
  const server = new MockTcpServer(createRecordingHandler(recorded));
  await server.start();

  const device = new SprinklerDevice(SPRINKLER_CONFIG, {
    host: '127.0.0.1',
    port: server.port,
    logger: silentLogger(),
    stateIntervalMs: 5000,
    minDurationSec: 0.05,
    maxDurationSec: 30,
    heartbeatIntervalMs: 0,
    reconnectDelaysMs: [20],
    random: () => 0,
  });
  t.after(async () => {
    device.stop();
    await server.stop();
  });

  device.start();
  await waitFor(() => device.authenticated && recorded.states.length >= 1, '首次认证');

  sendCommand(server, 'cmd-offline', { action: 'SPRAY_ON', durationSec: 0.15 });
  await waitFor(
    () => recorded.commandAcks.length >= 1 && recorded.states.length >= 2,
    '开始喷淋',
  );
  assert.equal(device.getStatus().actuator?.state, 'SPRAYING');

  device.setSimulatedConnection(false);
  await waitFor(() => device.simulateDown && !device.connected, '断网生效');
  await delay(300);
  assert.equal(server.connections.length, 1, '断网期间不重连');
  assert.deepEqual(device.getStatus().actuator, { state: 'IDLE', stopAt: null });

  device.setSimulatedConnection(true);
  await waitFor(
    () => server.connections.length === 2 && device.authenticated && recorded.states.length >= 3,
    '恢复连接后立即上报当前状态',
  );
  assert.deepEqual(stateOf(recorded.states[2]!), { state: 'IDLE' });
  assert.equal(device.reconnects, 1);
  assert.equal(recorded.authFrames.length, 2);

  // 重连后重复下发原命令 ID 仍只回执 DUPLICATE, 不重新开始喷淋
  sendCommand(server, 'cmd-offline', { action: 'SPRAY_ON', durationSec: 1 });
  await waitFor(() => recorded.commandAcks.length >= 2, '重连后重复命令回执');
  assert.deepEqual(commandAckOf(recorded.commandAcks[1]!), {
    accepted: true,
    state: 'IDLE',
    reason: 'DUPLICATE',
  });
  assert.equal(recorded.states.length, 3);
  assert.deepEqual(device.getStatus().actuator, { state: 'IDLE', stopAt: null });
});
