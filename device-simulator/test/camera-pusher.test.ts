import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import type { ChildProcess } from 'node:child_process';
import { test } from 'node:test';
import { CameraPusher, type SpawnProcess } from '../src/camera-pusher.js';
import type { CameraConfig } from '../src/config.js';
import { capturingLogger, delay, waitFor } from './helpers.js';

const CAMERA_CONFIG: CameraConfig = {
  id: 'camera-1',
  name: '摄像头-主入口',
  pointId: 'point-2',
  streamKey: 'stream-key-cam-1',
};

class FakeChild extends EventEmitter {
  readonly stderr = new EventEmitter();
  exitCode: number | null = null;
  signalCode: NodeJS.Signals | null = null;
  readonly killCalls: Array<NodeJS.Signals | undefined> = [];

  kill(signal?: NodeJS.Signals): boolean {
    this.killCalls.push(signal);
    this.signalCode = signal ?? 'SIGTERM';
    return true;
  }

  emitExit(code: number | null, signal: NodeJS.Signals | null = null): void {
    this.exitCode = code;
    this.signalCode = signal;
    this.emit('exit', code, signal);
  }

  emitError(error: Error): void {
    this.emit('error', error);
  }

  emitStderr(text: string): void {
    this.stderr.emit('data', Buffer.from(text, 'utf8'));
  }
}

interface SpawnRecord {
  command: string;
  args: string[];
  child: FakeChild;
}

function createFakeSpawn(records: SpawnRecord[]): SpawnProcess {
  return (command, args, options) => {
    assert.deepEqual(options.stdio, ['ignore', 'ignore', 'pipe']);
    const child = new FakeChild();
    records.push({ command, args: [...args], child });
    return child as unknown as ChildProcess;
  };
}

test('摄像头推流参数, 退出兜底切换 libx264, 自动重启, 停止与恢复', async (t) => {
  const records: SpawnRecord[] = [];
  const lines: string[] = [];
  const camera = new CameraPusher(CAMERA_CONFIG, {
    rtmpBaseUrl: 'rtmp://rtmp:1935/live/',
    testVideo: '/media/no-helmet-demo.mp4',
    ffmpegPath: '/usr/bin/fake-ffmpeg',
    logger: capturingLogger(lines),
    restartDelaysMs: [15, 20],
    stableRunMs: 1000,
    random: () => 0,
    spawnFn: createFakeSpawn(records),
  });
  t.after(() => {
    camera.stop();
  });

  camera.start();
  assert.equal(records.length, 1);
  assert.equal(records[0]!.command, '/usr/bin/fake-ffmpeg');
  assert.deepEqual(records[0]!.args, [
    '-hide_banner',
    '-loglevel',
    'warning',
    '-re',
    '-stream_loop',
    '-1',
    '-i',
    '/media/no-helmet-demo.mp4',
    '-an',
    '-c:v',
    'copy',
    '-f',
    'flv',
    'rtmp://rtmp:1935/live/camera-1?key=stream-key-cam-1',
  ]);
  assert.deepEqual(camera.getStatus(), {
    id: 'camera-1',
    name: '摄像头-主入口',
    pushing: true,
    restarts: 0,
    lastExitCode: null,
  });

  const firstChild = records[0]!.child;
  firstChild.emitStderr(
    'rtmp://rtmp:1935/live/camera-1?key=stream-key-cam-1: Connection refused\n',
  );
  firstChild.emitExit(1, null);
  await waitFor(() => records.length >= 2, '退出后自动重启');

  const second = records[1]!;
  assert.equal(second.args.includes('copy'), false);
  const codecIndex = second.args.indexOf('-c:v');
  assert.ok(codecIndex >= 0);
  assert.deepEqual(second.args.slice(codecIndex, codecIndex + 10), [
    '-c:v',
    'libx264',
    '-preset',
    'ultrafast',
    '-tune',
    'zerolatency',
    '-pix_fmt',
    'yuv420p',
    '-g',
    '25',
  ]);
  assert.equal(second.args.at(-1), 'rtmp://rtmp:1935/live/camera-1?key=stream-key-cam-1');
  assert.equal(second.args.at(-2), 'flv');
  assert.equal(camera.restarts, 1);
  assert.equal(camera.lastExitCode, 1);
  assert.equal(camera.pushing, true);

  const logText = lines.join('\n');
  assert.equal(logText.includes('stream-key-cam-1'), false, '日志不得泄露 streamKey');
  assert.match(logText, /key=\*\*\*/);

  camera.setEnabled(false);
  assert.equal(camera.pushing, false);
  assert.deepEqual(second.child.killCalls, ['SIGTERM']);
  await delay(60);
  assert.equal(records.length, 2, '停止后不应继续自动重启');

  camera.start();
  assert.equal(records.length, 3);
  assert.equal(camera.pushing, true);
  assert.equal(camera.restarts, 1);
  assert.equal(records[2]!.args.includes('libx264'), true);
  camera.stop();
  assert.equal(camera.pushing, false);
  assert.deepEqual(records[2]!.child.killCalls, ['SIGTERM']);
});

test('摄像头停止会在等待重启期间取消定时器', async (t) => {
  const records: SpawnRecord[] = [];
  const lines: string[] = [];
  const camera = new CameraPusher(CAMERA_CONFIG, {
    rtmpBaseUrl: 'rtmp://rtmp:1935/live',
    testVideo: '/media/no-helmet-demo.mp4',
    logger: capturingLogger(lines),
    restartDelaysMs: [40],
    stableRunMs: 1000,
    random: () => 0,
    spawnFn: createFakeSpawn(records),
  });
  t.after(() => {
    camera.stop();
  });

  camera.start();
  records[0]!.child.emitExit(2, null);
  assert.equal(camera.pushing, false);
  assert.equal(camera.lastExitCode, 2);
  camera.stop();
  await delay(80);
  assert.equal(records.length, 1);
  assert.equal(camera.restarts, 0);
});

test('摄像头 spawn error 事件进入重启退避并保持状态可观测', async (t) => {
  const records: SpawnRecord[] = [];
  const lines: string[] = [];
  const camera = new CameraPusher(CAMERA_CONFIG, {
    rtmpBaseUrl: 'rtmp://rtmp:1935/live',
    testVideo: '/media/no-helmet-demo.mp4',
    logger: capturingLogger(lines),
    restartDelaysMs: [15],
    stableRunMs: 1000,
    random: () => 0,
    spawnFn: createFakeSpawn(records),
  });
  t.after(() => {
    camera.stop();
  });

  camera.start();
  records[0]!.child.emitError(new Error('spawn fake-ffmpeg ENOENT'));
  assert.equal(camera.pushing, false);
  assert.equal(camera.lastExitCode, null);
  await waitFor(() => records.length >= 2, 'spawn error 后自动重启');
  assert.equal(camera.restarts, 1);
  assert.equal(camera.pushing, true);
  assert.ok(lines.some((line) => line.includes('ffmpeg 启动失败')));
});

test('libx264 不可用时恢复 copy 编码并继续重试', async (t) => {
  const records: SpawnRecord[] = [];
  const lines: string[] = [];
  const camera = new CameraPusher(CAMERA_CONFIG, {
    rtmpBaseUrl: 'rtmp://rtmp:1935/live',
    testVideo: '/media/no-helmet-demo.mp4',
    logger: capturingLogger(lines),
    restartDelaysMs: [10, 10, 10],
    stableRunMs: 1000,
    random: () => 0,
    spawnFn: createFakeSpawn(records),
  });
  t.after(() => {
    camera.stop();
  });

  camera.start();
  records[0]!.child.emitExit(251, null);
  await waitFor(() => records.length >= 2, 'copy 失败后尝试 libx264');
  assert.equal(records[1]!.args.includes('libx264'), true);

  records[1]!.child.emitStderr("Unknown encoder 'libx264'\n[vost#0:0] Error selecting an encoder\n");
  records[1]!.child.emitExit(8, null);
  await waitFor(() => records.length >= 3, 'libx264 不可用后回到 copy');
  assert.equal(records[2]!.args.includes('copy'), true);
  assert.equal(records[2]!.args.includes('libx264'), false);

  records[2]!.child.emitExit(251, null);
  await waitFor(() => records.length >= 4, '后续失败不再切换到不可用的 libx264');
  assert.equal(records[3]!.args.includes('copy'), true);
  assert.equal(records[3]!.args.includes('libx264'), false);
  assert.ok(lines.some((line) => line.includes('不支持 libx264')));
});
