import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import { ConfigError, loadAppConfig } from '../src/config.js';

function withTempDir<T>(fn: (dir: string) => T): T {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'sim-config-test-'));
  try {
    return fn(dir);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}

const BASE_CONFIG = {
  devices: [
    {
      id: 'sensor-1',
      name: '环境传感器-材料堆场',
      type: 'ENV_SENSOR',
      pointId: 'point-1',
      secret: 'sensor-secret-value',
    },
    {
      id: 'sprinkler-1',
      name: '喷淋器-材料堆场',
      type: 'SPRINKLER',
      pointId: 'point-1',
      secret: 'sprinkler-secret-value',
    },
  ],
  cameras: [
    {
      id: 'camera-1',
      name: '摄像头-主入口',
      pointId: 'point-2',
      streamKey: 'camera-stream-key',
    },
  ],
};

test('loadAppConfig 读取默认值并解析配置文件', () => {
  withTempDir((dir) => {
    fs.writeFileSync(path.join(dir, 'runtime-config.json'), JSON.stringify(BASE_CONFIG));
    const config = loadAppConfig({}, dir);
    assert.equal(config.configPath, path.join(dir, 'runtime-config.json'));
    assert.equal(config.tcpHost, 'platform-server');
    assert.equal(config.tcpPort, 9099);
    assert.equal(config.rtmpBaseUrl, 'rtmp://rtmp:1935/live');
    assert.equal(config.testVideo, '/media/no-helmet-demo.mp4');
    assert.equal(config.controlPort, 4100);
    assert.equal(config.logLevel, 'info');
    assert.equal(config.ffmpegPath, 'ffmpeg');
    assert.equal(config.devices.length, 2);
    assert.equal(config.cameras.length, 1);
  });
});

test('loadAppConfig 应用环境变量与配置中的 TCP 目标', () => {
  withTempDir((dir) => {
    const configFile = path.join(dir, 'custom.json');
    fs.writeFileSync(
      configFile,
      JSON.stringify({ tcpHost: 'config-host', tcpPort: 10000, ...BASE_CONFIG }),
    );
    const config = loadAppConfig(
      {
        SIM_CONFIG: 'custom.json',
        TCP_HOST: 'env-host',
        TCP_PORT: '12345',
        RTMP_BASE_URL: 'rtmp://media:1935/live///',
        TEST_VIDEO: '/tmp/test.mp4',
        CONTROL_PORT: '0',
        LOG_LEVEL: 'DEBUG',
        FFMPEG_PATH: '/usr/bin/ffmpeg',
      },
      dir,
    );
    assert.equal(config.tcpHost, 'env-host');
    assert.equal(config.tcpPort, 12345);
    assert.equal(config.rtmpBaseUrl, 'rtmp://media:1935/live');
    assert.equal(config.testVideo, '/tmp/test.mp4');
    assert.equal(config.controlPort, 0);
    assert.equal(config.logLevel, 'debug');
    assert.equal(config.ffmpegPath, '/usr/bin/ffmpeg');

    const fromConfig = loadAppConfig({ SIM_CONFIG: 'custom.json' }, dir);
    assert.equal(fromConfig.tcpHost, 'config-host');
    assert.equal(fromConfig.tcpPort, 10000);
  });
});

test('loadAppConfig 对缺失或非法配置抛出清晰错误且不回显密钥', () => {
  withTempDir((dir) => {
    assert.throws(() => loadAppConfig({ SIM_CONFIG: 'missing.json' }, dir), ConfigError);

    fs.writeFileSync(path.join(dir, 'bad.json'), '{not-json');
    assert.throws(() => loadAppConfig({ SIM_CONFIG: 'bad.json' }, dir), ConfigError);

    fs.writeFileSync(
      path.join(dir, 'bad-device.json'),
      JSON.stringify({
        devices: [{ id: 'd1', name: 'x', type: 'BAD_TYPE', pointId: 'p1', secret: 'do-not-echo-me' }],
        cameras: [],
      }),
    );
    assert.throws(
      () => loadAppConfig({ SIM_CONFIG: 'bad-device.json' }, dir),
      (error: unknown) => {
        assert.ok(error instanceof ConfigError);
        assert.equal(error.message.includes('do-not-echo-me'), false);
        return true;
      },
    );

    fs.writeFileSync(
      path.join(dir, 'duplicate.json'),
      JSON.stringify({ ...BASE_CONFIG, cameras: [{ ...BASE_CONFIG.cameras[0], id: 'sensor-1' }] }),
    );
    assert.throws(() => loadAppConfig({ SIM_CONFIG: 'duplicate.json' }, dir), ConfigError);

    fs.writeFileSync(path.join(dir, 'port.json'), JSON.stringify(BASE_CONFIG));
    assert.throws(
      () => loadAppConfig({ SIM_CONFIG: 'port.json', TCP_PORT: 'abc' }, dir),
      ConfigError,
    );
    assert.throws(
      () => loadAppConfig({ SIM_CONFIG: 'port.json', TCP_PORT: '70000' }, dir),
      ConfigError,
    );
    assert.throws(
      () => loadAppConfig({ SIM_CONFIG: 'port.json', LOG_LEVEL: 'verbose' }, dir),
      ConfigError,
    );
  });
});
