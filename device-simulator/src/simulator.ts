import { CameraPusher } from './camera-pusher.js';
import type { AppConfig } from './config.js';
import type { Logger } from './logger.js';
import { SensorDevice } from './sensor-device.js';
import { SprinklerDevice } from './sprinkler-device.js';
import type { SimulatorStatus } from './status.js';
import { DeviceClient } from './tcp-device.js';
import type { Pm10Mode } from './types.js';

export type ScenarioResult = 'OK' | 'NOT_FOUND' | 'NOT_SENSOR';

export class Simulator {
  readonly devices: DeviceClient[] = [];
  readonly cameras: CameraPusher[] = [];

  private readonly devicesById = new Map<string, DeviceClient>();
  private readonly camerasById = new Map<string, CameraPusher>();

  constructor(
    config: AppConfig,
    private readonly logger: Logger,
  ) {
    for (const deviceConfig of config.devices) {
      const baseOptions = {
        host: config.tcpHost,
        port: config.tcpPort,
        logger,
      };
      const device: DeviceClient =
        deviceConfig.type === 'ENV_SENSOR'
          ? new SensorDevice(deviceConfig, baseOptions)
          : new SprinklerDevice(deviceConfig, baseOptions);
      this.devices.push(device);
      this.devicesById.set(device.id, device);
    }

    for (const cameraConfig of config.cameras) {
      const camera = new CameraPusher(cameraConfig, {
        rtmpBaseUrl: config.rtmpBaseUrl,
        testVideo: config.testVideo,
        ffmpegPath: config.ffmpegPath,
        logger,
      });
      this.cameras.push(camera);
      this.camerasById.set(camera.id, camera);
    }
  }

  start(): void {
    for (const device of this.devices) {
      device.start();
    }
    for (const camera of this.cameras) {
      camera.start();
    }
    this.logger.info(`模拟器已启动: ${this.devices.length} 台 TCP 设备, ${this.cameras.length} 路摄像头`);
  }

  stop(): void {
    for (const device of this.devices) {
      device.stop();
    }
    for (const camera of this.cameras) {
      camera.stop();
    }
    this.logger.info('模拟器已停止');
  }

  getDevice(id: string): DeviceClient | undefined {
    return this.devicesById.get(id);
  }

  getCamera(id: string): CameraPusher | undefined {
    return this.camerasById.get(id);
  }

  getStatus(): SimulatorStatus {
    return {
      devices: this.devices.map((device) => device.getStatus()),
      cameras: this.cameras.map((camera) => camera.getStatus()),
    };
  }

  setScenario(deviceId: string, mode: Pm10Mode): ScenarioResult {
    const device = this.devicesById.get(deviceId);
    if (!device) {
      return 'NOT_FOUND';
    }
    if (!(device instanceof SensorDevice)) {
      return 'NOT_SENSOR';
    }
    device.setScenario(mode);
    return 'OK';
  }

  setConnection(deviceId: string, connected: boolean): boolean {
    const device = this.devicesById.get(deviceId);
    if (!device) {
      return false;
    }
    device.setSimulatedConnection(connected);
    return true;
  }

  setCameraPush(cameraId: string, enabled: boolean): boolean {
    const camera = this.camerasById.get(cameraId);
    if (!camera) {
      return false;
    }
    camera.setEnabled(enabled);
    return true;
  }
}
