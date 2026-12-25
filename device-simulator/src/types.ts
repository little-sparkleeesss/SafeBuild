export type Pm10Mode = 'NORMAL' | 'EXCEEDED';
export type ActuatorState = 'IDLE' | 'SPRAYING';

export interface ScenarioState {
  pm10Mode: Pm10Mode;
}

export interface ActuatorSnapshot {
  state: ActuatorState;
  stopAt: number | null;
}
