import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { redactSecretsInText } from './redact.js';

type DeviceType = 'ENV_SENSOR' | 'SPRINKLER' | 'CAMERA';

interface PointSpec {
  name: string;
  x: number;
  y: number;
  z: number;
}

interface DeviceSpec {
  name: string;
  type: DeviceType;
  pointId: string;
}

interface MonitoringPointDto {
  id: string;
  name: string;
}

interface DeviceDto {
  id: string;
  name: string;
  type: string;
  pointId: string;
  enabled?: boolean;
}

interface OutputDevice {
  id: string;
  name: string;
  type: 'ENV_SENSOR' | 'SPRINKLER';
  pointId: string;
  secret: string;
}

interface OutputCamera {
  id: string;
  name: string;
  pointId: string;
  streamKey: string;
}

interface OutputConfig {
  tcpHost: string;
  tcpPort: number;
  devices: OutputDevice[];
  cameras: OutputCamera[];
}

export interface ProvisionSummary {
  outputPath: string;
  points: { created: number; existing: number };
  devices: { created: number; reset: number };
  cameras: { created: number; reset: number };
}

export interface RunProvisionOptions {
  env?: Record<string, string | undefined>;
  cwd?: string;
  log?: (message: string) => void;
}

class ProvisionError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'ProvisionError';
  }
}

const POINT_SPECS: readonly PointSpec[] = [
  { name: '材料堆场', x: 0, y: 0, z: 0 },
  { name: '主入口', x: 12, y: 0, z: 6 },
  { name: '脚手架作业区', x: -8, y: 0, z: 10 },
];

const DEFAULT_API_BASE = 'http://localhost:8080/api/v1';
const DEFAULT_OUTPUT = 'runtime-config.json';

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function describeError(error: unknown): string {
  if (!(error instanceof Error)) {
    return String(error);
  }
  const cause = (error as Error & { cause?: unknown }).cause;
  if (cause instanceof Error && cause.message.length > 0 && cause.message !== error.message) {
    return `${error.message} (${cause.message})`;
  }
  if (isRecord(cause) && typeof cause.code === 'string') {
    return `${error.message} (${cause.code})`;
  }
  return error.message;
}

function safeMessage(value: string): string {
  const singleLine = redactSecretsInText(value).replace(/[\r\n]+/g, ' ').trim();
  return singleLine.length > 240 ? `${singleLine.slice(0, 240)}...` : singleLine;
}

function parseTcpPort(raw: string | undefined): number {
  if (raw === undefined || raw.trim() === '') {
    return 9099;
  }
  const text = raw.trim();
  if (!/^[0-9]+$/.test(text)) {
    throw new ProvisionError('TCP_PORT 必须为整数');
  }
  const value = Number(text);
  if (!Number.isSafeInteger(value) || value < 1 || value > 65535) {
    throw new ProvisionError('TCP_PORT 必须在 1-65535 之间');
  }
  return value;
}

function requireEnv(env: Record<string, string | undefined>, name: string): string {
  const value = env[name];
  if (value === undefined || value.length === 0) {
    throw new ProvisionError(`缺少环境变量 ${name}`);
  }
  return value;
}

class ApiClient {
  private token: string | null = null;

  constructor(private readonly baseUrl: string) {}

  setToken(token: string): void {
    this.token = token;
  }

  async login(username: string, password: string): Promise<void> {
    const data = await this.request('POST', '/auth/login', { username, password }, false);
    if (!isRecord(data) || typeof data.token !== 'string' || data.token.length === 0) {
      throw new ProvisionError('登录响应缺少 token');
    }
    this.token = data.token;
  }

  async getData<T>(path: string): Promise<T> {
    return (await this.request('GET', path)) as T;
  }

  async postData<T>(path: string, body?: unknown): Promise<T> {
    const requestOptions: { body?: unknown } = {};
    if (body !== undefined) {
      requestOptions.body = body;
    }
    return (await this.request('POST', path, requestOptions.body)) as T;
  }

  private async request(
    method: 'GET' | 'POST',
    apiPath: string,
    body?: unknown,
    withAuth: boolean = true,
  ): Promise<unknown> {
    const url = `${this.baseUrl}${apiPath}`;
    const headers: Record<string, string> = { Accept: 'application/json' };
    if (body !== undefined) {
      headers['Content-Type'] = 'application/json';
    }
    if (withAuth) {
      if (!this.token) {
        throw new ProvisionError('尚未登录, 无法调用受保护接口');
      }
      headers.Authorization = `Bearer ${this.token}`;
    }

    let response: Response;
    try {
      const init: RequestInit = {
        method,
        headers,
        signal: AbortSignal.timeout(15000),
      };
      if (body !== undefined) {
        init.body = JSON.stringify(body);
      }
      response = await fetch(url, init);
    } catch (error) {
      throw new ProvisionError(`请求 ${method} ${apiPath} 失败: ${safeMessage(describeError(error))}`);
    }

    let responseText: string;
    try {
      responseText = await response.text();
    } catch {
      throw new ProvisionError(`读取 ${method} ${apiPath} 响应失败`);
    }

    let payload: unknown = null;
    if (responseText.length > 0) {
      try {
        payload = JSON.parse(responseText);
      } catch {
        throw new ProvisionError(`API ${method} ${apiPath} 返回了非 JSON 响应 (HTTP ${response.status})`);
      }
    }

    if (!response.ok) {
      const message = isRecord(payload) && typeof payload.message === 'string' ? payload.message : response.statusText;
      throw new ProvisionError(
        `API ${method} ${apiPath} 返回 HTTP ${response.status}: ${safeMessage(message)}`,
      );
    }
    if (!isRecord(payload) || typeof payload.code !== 'number') {
      throw new ProvisionError(`API ${method} ${apiPath} 响应缺少统一信封`);
    }
    if (payload.code !== 0) {
      const message = typeof payload.message === 'string' ? payload.message : '未知错误';
      throw new ProvisionError(
        `API ${method} ${apiPath} 返回 business code=${payload.code}: ${safeMessage(message)}`,
      );
    }
    return payload.data;
  }
}

async function listAll<T>(client: ApiClient, apiPath: string): Promise<T[]> {
  const items: T[] = [];
  const pageSize = 100;
  for (let page = 1; page <= 1000; page += 1) {
    const separator = apiPath.includes('?') ? '&' : '?';
    const data = await client.getData<unknown>(`${apiPath}${separator}page=${page}&size=${pageSize}`);
    if (!isRecord(data) || !Array.isArray(data.items)) {
      throw new ProvisionError(`接口 ${apiPath} 响应缺少 items 数组`);
    }
    for (const item of data.items) {
      items.push(item as T);
    }
    const total = typeof data.total === 'number' ? data.total : items.length;
    if (data.items.length === 0 || items.length >= total) {
      break;
    }
  }
  return items;
}

function requireDtoId(value: unknown, context: string): MonitoringPointDto | DeviceDto {
  if (!isRecord(value) || typeof value.id !== 'string' || value.id.length === 0) {
    throw new ProvisionError(`${context} 响应缺少 id`);
  }
  return value as unknown as MonitoringPointDto | DeviceDto;
}

function extractCredential(
  data: unknown,
  credentialKey: 'secret' | 'streamKey',
  context: string,
  fallbackId?: string,
): { id: string; credential: string } {
  if (!isRecord(data)) {
    throw new ProvisionError(`${context} 响应格式不正确`);
  }
  const devicePart = isRecord(data.device) ? data.device : data;
  const id =
    typeof devicePart.id === 'string' && devicePart.id.length > 0 ? devicePart.id : fallbackId;
  const credential = data[credentialKey];
  if (!id) {
    throw new ProvisionError(`${context} 响应缺少设备 id`);
  }
  if (typeof credential !== 'string' || credential.length === 0) {
    throw new ProvisionError(`${context} 响应缺少 ${credentialKey}`);
  }
  return { id, credential };
}

async function writeConfigFile(outputPath: string, config: OutputConfig): Promise<void> {
  const directory = path.dirname(outputPath);
  await fs.promises.mkdir(directory, { recursive: true });
  const tempPath = path.join(
    directory,
    `.${path.basename(outputPath)}.${process.pid}.${Date.now()}.tmp`,
  );
  try {
    await fs.promises.writeFile(tempPath, `${JSON.stringify(config, null, 2)}\n`, {
      encoding: 'utf8',
      mode: 0o600,
    });
    await fs.promises.chmod(tempPath, 0o600);
    await fs.promises.rename(tempPath, outputPath);
    await fs.promises.chmod(outputPath, 0o600);
  } catch (error) {
    await fs.promises.rm(tempPath, { force: true }).catch(() => undefined);
    const reason = error instanceof Error ? error.message : String(error);
    throw new ProvisionError(`写入模拟器配置失败 ${outputPath}: ${reason}`);
  }
}

export async function runProvision(options: RunProvisionOptions = {}): Promise<ProvisionSummary> {
  const env = options.env ?? process.env;
  const cwd = options.cwd ?? process.cwd();
  const log = options.log ?? ((message: string) => console.log(`[provision] ${message}`));

  const apiBaseRaw = env.API_BASE_URL?.trim() || DEFAULT_API_BASE;
  let parsedBase: URL;
  try {
    parsedBase = new URL(apiBaseRaw);
  } catch {
    throw new ProvisionError('API_BASE_URL 不是合法 URL');
  }
  const baseUrl = parsedBase.toString().replace(/\/+$/, '');
  const username = requireEnv(env, 'ADMIN_USERNAME');
  const password = requireEnv(env, 'ADMIN_PASSWORD');
  const outputPath = path.resolve(cwd, env.SIM_CONFIG?.trim() || DEFAULT_OUTPUT);
  const tcpHost = env.TCP_HOST?.trim() || 'platform-server';
  const tcpPort = parseTcpPort(env.TCP_PORT);

  const client = new ApiClient(baseUrl);
  log(`登录后端 ${baseUrl} 并读取监测点/设备清单`);
  await client.login(username, password);

  const allPoints = await listAll<MonitoringPointDto>(client, '/monitoring-points');
  const allDevices = await listAll<DeviceDto>(client, '/devices');
  const pointsByName = new Map<string, MonitoringPointDto>();
  for (const point of allPoints) {
    if (isRecord(point) && typeof point.id === 'string' && typeof point.name === 'string') {
      pointsByName.set(point.name, point);
    }
  }

  const pointsSummary = { created: 0, existing: 0 };
  const pointsByNameResult = new Map<string, MonitoringPointDto>();
  for (const spec of POINT_SPECS) {
    let point = pointsByName.get(spec.name);
    if (point) {
      pointsSummary.existing += 1;
      log(`监测点已存在: ${spec.name} (${point.id})`);
    } else {
      const created = requireDtoId(
        await client.postData<unknown>('/monitoring-points', {
          name: spec.name,
          x: spec.x,
          y: spec.y,
          z: spec.z,
        }),
        `创建监测点 ${spec.name}`,
      );
      point = created as MonitoringPointDto;
      pointsSummary.created += 1;
      log(`创建监测点: ${spec.name} (${point.id})`);
    }
    pointsByNameResult.set(spec.name, point);
  }

  const deviceSpecs: DeviceSpec[] = [];
  for (const pointSpec of POINT_SPECS) {
    const point = pointsByNameResult.get(pointSpec.name);
    if (!point) {
      throw new ProvisionError(`内部错误: 缺少监测点 ${pointSpec.name}`);
    }
    deviceSpecs.push({
      name: `环境传感器-${pointSpec.name}`,
      type: 'ENV_SENSOR',
      pointId: point.id,
    });
    deviceSpecs.push({
      name: `喷淋器-${pointSpec.name}`,
      type: 'SPRINKLER',
      pointId: point.id,
    });
  }
  const mainPoint = pointsByNameResult.get('主入口');
  if (!mainPoint) {
    throw new ProvisionError('内部错误: 缺少主入口监测点');
  }
  const cameraSpecs: DeviceSpec[] = [
    { name: '摄像头-主入口', type: 'CAMERA', pointId: mainPoint.id },
  ];

  const existingDevices = allDevices.filter(
    (device): device is DeviceDto =>
      isRecord(device) &&
      typeof device.id === 'string' &&
      typeof device.name === 'string' &&
      typeof device.type === 'string' &&
      typeof device.pointId === 'string',
  );
  const findDevice = (spec: DeviceSpec): DeviceDto | undefined =>
    existingDevices.find(
      (device) =>
        device.name === spec.name && device.type === spec.type && device.pointId === spec.pointId,
    );

  const outputDevices: OutputDevice[] = [];
  const outputCameras: OutputCamera[] = [];
  const deviceCounts = { created: 0, reset: 0 };
  const cameraCounts = { created: 0, reset: 0 };

  for (const spec of deviceSpecs) {
    const existing = findDevice(spec);
    if (existing) {
      if (existing.enabled === false) {
        log(`提示: 设备 ${spec.name} 当前处于停用状态, 模拟器认证将被后端拒绝`);
      }
      const resetData = await client.postData<unknown>(
        `/devices/${encodeURIComponent(existing.id)}/credentials/reset`,
      );
      const { id, credential } = extractCredential(
        resetData,
        'secret',
        `重置设备 ${spec.name} 凭据`,
        existing.id,
      );
      outputDevices.push({
        id,
        name: spec.name,
        type: spec.type === 'SPRINKLER' ? 'SPRINKLER' : 'ENV_SENSOR',
        pointId: spec.pointId,
        secret: credential,
      });
      deviceCounts.reset += 1;
      log(`重置设备凭据: ${spec.name} (${id}), 新凭据仅写入配置文件`);
    } else {
      const createdData = await client.postData<unknown>('/devices', {
        name: spec.name,
        type: spec.type,
        pointId: spec.pointId,
      });
      const { id, credential } = extractCredential(
        createdData,
        'secret',
        `创建设备 ${spec.name}`,
      );
      const createdDevice = isRecord(createdData) && isRecord(createdData.device)
        ? createdData.device
        : createdData;
      if (isRecord(createdDevice) && createdDevice.enabled === false) {
        log(`提示: 新建设备 ${spec.name} 当前为停用状态`);
      }
      outputDevices.push({
        id,
        name: spec.name,
        type: spec.type === 'SPRINKLER' ? 'SPRINKLER' : 'ENV_SENSOR',
        pointId: spec.pointId,
        secret: credential,
      });
      deviceCounts.created += 1;
      log(`创建设备: ${spec.name} (${id}), 凭据仅写入配置文件`);
    }
  }

  for (const spec of cameraSpecs) {
    const existing = findDevice(spec);
    if (existing) {
      if (existing.enabled === false) {
        log(`提示: 摄像头 ${spec.name} 当前处于停用状态, 推流将被 RTMP 后端拒绝`);
      }
      const resetData = await client.postData<unknown>(
        `/devices/${encodeURIComponent(existing.id)}/credentials/reset`,
      );
      const { id, credential } = extractCredential(
        resetData,
        'streamKey',
        `重置摄像头 ${spec.name} 推流密钥`,
        existing.id,
      );
      outputCameras.push({
        id,
        name: spec.name,
        pointId: spec.pointId,
        streamKey: credential,
      });
      cameraCounts.reset += 1;
      log(`重置摄像头推流密钥: ${spec.name} (${id}), 密钥仅写入配置文件`);
    } else {
      const createdData = await client.postData<unknown>('/devices', {
        name: spec.name,
        type: spec.type,
        pointId: spec.pointId,
      });
      const { id, credential } = extractCredential(
        createdData,
        'streamKey',
        `创建摄像头 ${spec.name}`,
      );
      const createdDevice = isRecord(createdData) && isRecord(createdData.device)
        ? createdData.device
        : createdData;
      if (isRecord(createdDevice) && createdDevice.enabled === false) {
        log(`提示: 新建摄像头 ${spec.name} 当前为停用状态`);
      }
      outputCameras.push({
        id,
        name: spec.name,
        pointId: spec.pointId,
        streamKey: credential,
      });
      cameraCounts.created += 1;
      log(`创建摄像头: ${spec.name} (${id}), 推流密钥仅写入配置文件`);
    }
  }

  const outputConfig: OutputConfig = {
    tcpHost,
    tcpPort,
    devices: outputDevices,
    cameras: outputCameras,
  };
  await writeConfigFile(outputPath, outputConfig);

  const summary: ProvisionSummary = {
    outputPath,
    points: pointsSummary,
    devices: deviceCounts,
    cameras: cameraCounts,
  };
  log(
    `配置已写入 ${outputPath} (权限 600): 监测点 新建 ${pointsSummary.created} / 已有 ${pointsSummary.existing}, TCP 设备 新建 ${deviceCounts.created} / 重置凭据 ${deviceCounts.reset}, 摄像头 新建 ${cameraCounts.created} / 重置密钥 ${cameraCounts.reset}`,
  );
  return summary;
}

async function runCli(): Promise<void> {
  try {
    await runProvision();
  } catch (error) {
    const reason = error instanceof Error ? error.message : String(error);
    console.error(`[provision] 失败: ${safeMessage(reason)}`);
    process.exitCode = 1;
  }
}

const invokedPath = process.argv[1];
if (invokedPath && import.meta.url === pathToFileURL(path.resolve(invokedPath)).href) {
  void runCli();
}
