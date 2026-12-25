import fs from 'node:fs';
import path from 'node:path';
import { isLogLevel, type LogLevel } from './logger.js';

export type DeviceType = 'ENV_SENSOR' | 'SPRINKLER';
export type CameraDeviceType = 'CAMERA';

export interface DeviceConfig {
  id: string;
  name: string;
  type: DeviceType;
  pointId: string;
  secret: string;
}

export interface CameraConfig {
  id: string;
  name: string;
  pointId: string;
  streamKey: string;
}

export interface AppConfig {
  configPath: string;
  tcpHost: string;
  tcpPort: number;
  rtmpBaseUrl: string;
  testVideo: string;
  controlPort: number;
  logLevel: LogLevel;
  ffmpegPath: string;
  devices: DeviceConfig[];
  cameras: CameraConfig[];
}

export class ConfigError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'ConfigError';
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function requireNonEmptyString(
  record: Record<string, unknown>,
  key: string,
  label: string,
  options: { sensitive?: boolean } = {},
): string {
  const value = record[key];
  if (typeof value !== 'string' || value.trim().length === 0) {
    throw new ConfigError(`${label}.${key} 必须为非空字符串`);
  }
  if (options.sensitive) {
    return value;
  }
  return value;
}

function optionalPort(
  record: Record<string, unknown>,
  key: string,
  label: string,
): number | undefined {
  if (!(key in record) || record[key] === undefined) {
    return undefined;
  }
  const value = record[key];
  if (typeof value !== 'number' || !Number.isInteger(value) || value < 1 || value > 65535) {
    throw new ConfigError(`${label}.${key} 必须为 1-65535 的整数`);
  }
  return value;
}

function parseEnvInteger(
  name: string,
  raw: string | undefined,
  fallback: number,
  min: number,
  max: number,
): number {
  if (raw === undefined || raw.trim() === '') {
    return fallback;
  }
  const text = raw.trim();
  if (!/^[0-9]+$/.test(text)) {
    throw new ConfigError(`${name} 必须为整数, 当前值不合法`);
  }
  const value = Number(text);
  if (!Number.isSafeInteger(value) || value < min || value > max) {
    throw new ConfigError(`${name} 必须在 ${min}-${max} 之间`);
  }
  return value;
}

function parseConfigFile(configPath: string): Record<string, unknown> {
  let text: string;
  try {
    text = fs.readFileSync(configPath, 'utf8');
  } catch (error) {
    const code = (error as NodeJS.ErrnoException).code;
    const reason = code === 'ENOENT' ? '文件不存在' : error instanceof Error ? error.message : String(error);
    throw new ConfigError(`无法读取模拟器配置 ${configPath}: ${reason}`);
  }

  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    throw new ConfigError(`模拟器配置不是合法 JSON: ${configPath}`);
  }
  if (!isRecord(parsed)) {
    throw new ConfigError(`模拟器配置根节点必须为 JSON 对象: ${configPath}`);
  }
  return parsed;
}

function parseDevices(root: Record<string, unknown>): DeviceConfig[] {
  const rawDevices = root.devices;
  if (!Array.isArray(rawDevices)) {
    throw new ConfigError('配置字段 devices 必须为数组');
  }
  const devices: DeviceConfig[] = [];
  rawDevices.forEach((item, index) => {
    const label = `devices[${index}]`;
    if (!isRecord(item)) {
      throw new ConfigError(`${label} 必须为对象`);
    }
    const type = item.type;
    if (type !== 'ENV_SENSOR' && type !== 'SPRINKLER') {
      throw new ConfigError(`${label}.type 必须为 ENV_SENSOR 或 SPRINKLER`);
    }
    devices.push({
      id: requireNonEmptyString(item, 'id', label),
      name: requireNonEmptyString(item, 'name', label),
      type,
      pointId: requireNonEmptyString(item, 'pointId', label),
      secret: requireNonEmptyString(item, 'secret', label, { sensitive: true }),
    });
  });
  return devices;
}

function parseCameras(root: Record<string, unknown>): CameraConfig[] {
  const rawCameras = root.cameras;
  if (!Array.isArray(rawCameras)) {
    throw new ConfigError('配置字段 cameras 必须为数组');
  }
  const cameras: CameraConfig[] = [];
  rawCameras.forEach((item, index) => {
    const label = `cameras[${index}]`;
    if (!isRecord(item)) {
      throw new ConfigError(`${label} 必须为对象`);
    }
    cameras.push({
      id: requireNonEmptyString(item, 'id', label),
      name: requireNonEmptyString(item, 'name', label),
      pointId: requireNonEmptyString(item, 'pointId', label),
      streamKey: requireNonEmptyString(item, 'streamKey', label, { sensitive: true }),
    });
  });
  return cameras;
}

function assertUniqueIds(devices: DeviceConfig[], cameras: CameraConfig[]): void {
  const seen = new Set<string>();
  for (const device of devices) {
    if (seen.has(device.id)) {
      throw new ConfigError(`配置中存在重复的设备 ID: ${device.id}`);
    }
    seen.add(device.id);
  }
  for (const camera of cameras) {
    if (seen.has(camera.id)) {
      throw new ConfigError(`配置中存在重复的设备/摄像头 ID: ${camera.id}`);
    }
    seen.add(camera.id);
  }
}

export function loadAppConfig(
  env: Record<string, string | undefined> = process.env,
  cwd: string = process.cwd(),
): AppConfig {
  const configPathText = env.SIM_CONFIG?.trim() || 'runtime-config.json';
  const configPath = path.resolve(cwd, configPathText);
  const root = parseConfigFile(configPath);

  let configTcpHost: string | undefined;
  if ('tcpHost' in root && root.tcpHost !== undefined) {
    if (typeof root.tcpHost !== 'string' || root.tcpHost.trim().length === 0) {
      throw new ConfigError('tcpHost 必须为非空字符串');
    }
    configTcpHost = root.tcpHost.trim();
  }
  const configTcpPort = optionalPort(root, 'tcpPort', '配置');

  const devices = parseDevices(root);
  const cameras = parseCameras(root);
  assertUniqueIds(devices, cameras);

  const tcpHost = env.TCP_HOST?.trim() || configTcpHost || 'platform-server';
  const tcpPort = parseEnvInteger('TCP_PORT', env.TCP_PORT, configTcpPort ?? 9099, 1, 65535);
  const controlPort = parseEnvInteger('CONTROL_PORT', env.CONTROL_PORT, 4100, 0, 65535);

  const rawRtmpBase = env.RTMP_BASE_URL?.trim() || 'rtmp://rtmp:1935/live';
  const rtmpBaseUrl = rawRtmpBase.replace(/\/+$/, '');
  if (rtmpBaseUrl.length === 0) {
    throw new ConfigError('RTMP_BASE_URL 必须为非空 URL');
  }

  const testVideo = env.TEST_VIDEO?.trim() || '/media/no-helmet-demo.mp4';
  const ffmpegPath = env.FFMPEG_PATH?.trim() || 'ffmpeg';

  const rawLogLevel = (env.LOG_LEVEL?.trim() || env.SIM_LOG_LEVEL?.trim() || 'info').toLowerCase();
  if (!isLogLevel(rawLogLevel)) {
    throw new ConfigError('LOG_LEVEL 必须为 debug, info, warn 或 error');
  }

  return {
    configPath,
    tcpHost,
    tcpPort,
    rtmpBaseUrl,
    testVideo,
    controlPort,
    logLevel: rawLogLevel,
    ffmpegPath,
    devices,
    cameras,
  };
}
