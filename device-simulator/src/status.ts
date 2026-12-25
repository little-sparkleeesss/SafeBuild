import type { ActuatorState, Pm10Mode } from './types.js';

export interface DeviceStatus {
  id: string;
  name: string;
  type: 'ENV_SENSOR' | 'SPRINKLER';
  pointId: string;
  connected: boolean;
  authenticated: boolean;
  lastAckAt: number | null;
  lastAckCode: number | null;
  retries: number;
  reconnects: number;
  pendingRequestId: string | null;
  simulateDown: boolean;
  scenario: { pm10Mode: Pm10Mode } | null;
  actuator: { state: ActuatorState; stopAt: number | null } | null;
}

export interface CameraStatus {
  id: string;
  name: string;
  pushing: boolean;
  restarts: number;
  lastExitCode: number | null;
}

export interface SimulatorStatus {
  devices: DeviceStatus[];
  cameras: CameraStatus[];
}
