import { spawn, type ChildProcess } from 'node:child_process';
import { CAMERA_RESTART_BACKOFF_MS, jitteredBackoffMs } from './backoff.js';
import type { CameraConfig } from './config.js';
import type { Logger } from './logger.js';
import { redactSecretsInText } from './redact.js';
import type { CameraStatus } from './status.js';

export type SpawnProcess = (
  command: string,
  args: readonly string[],
  options: { stdio: ['ignore', 'ignore', 'pipe'] },
) => ChildProcess;

export interface CameraPusherOptions {
  rtmpBaseUrl: string;
  testVideo: string;
  ffmpegPath?: string;
  logger: Logger;
  restartDelaysMs?: readonly number[];
  stableRunMs?: number;
  fallbackEncoder?: boolean;
  random?: () => number;
  spawnFn?: SpawnProcess;
}

type EncoderMode = 'copy' | 'x264';

const defaultSpawn: SpawnProcess = (command, args, options) => spawn(command, args, options);

export class CameraPusher {
  readonly id: string;
  readonly name: string;
  readonly pointId: string;

  private readonly streamKey: string;
  private readonly rtmpBaseUrl: string;
  private readonly testVideo: string;
  private readonly ffmpegPath: string;
  private readonly logger: Logger;
  private readonly restartDelaysMs: readonly number[];
  private readonly stableRunMs: number;
  private readonly fallbackEncoder: boolean;
  private readonly random: () => number;
  private readonly spawnFn: SpawnProcess;

  private desiredRunning = false;
  private child: ChildProcess | null = null;
  private childStartedAt = 0;
  private pushingState = false;
  private restartTimer: NodeJS.Timeout | null = null;
  private restartCount = 0;
  private lastExitCodeValue: number | null = null;
  private restartAttempt = 0;
  private encoderMode: EncoderMode = 'copy';
  private x264Usable = true;
  private stderrTail = '';

  constructor(camera: CameraConfig, options: CameraPusherOptions) {
    this.id = camera.id;
    this.name = camera.name;
    this.pointId = camera.pointId;
    this.streamKey = camera.streamKey;
    this.rtmpBaseUrl = options.rtmpBaseUrl.replace(/\/+$/, '');
    this.testVideo = options.testVideo;
    this.ffmpegPath = options.ffmpegPath ?? 'ffmpeg';
    this.logger = options.logger.child(`camera:${camera.id}`);
    this.restartDelaysMs = options.restartDelaysMs ?? CAMERA_RESTART_BACKOFF_MS;
    this.stableRunMs = options.stableRunMs ?? 10000;
    this.fallbackEncoder = options.fallbackEncoder ?? true;
    this.random = options.random ?? Math.random;
    this.spawnFn = options.spawnFn ?? defaultSpawn;
  }

  get pushing(): boolean {
    return this.pushingState;
  }

  get restarts(): number {
    return this.restartCount;
  }

  get lastExitCode(): number | null {
    return this.lastExitCodeValue;
  }

  getStatus(): CameraStatus {
    return {
      id: this.id,
      name: this.name,
      pushing: this.pushingState,
      restarts: this.restartCount,
      lastExitCode: this.lastExitCodeValue,
    };
  }

  setEnabled(enabled: boolean): void {
    if (enabled) {
      this.start();
    } else {
      this.stop();
    }
  }

  start(): void {
    if (this.child) {
      this.desiredRunning = true;
      return;
    }
    this.desiredRunning = true;
    this.attemptReset();
    this.clearRestartTimer();
    this.launch(false);
  }

  stop(): void {
    this.desiredRunning = false;
    this.clearRestartTimer();
    const proc = this.child;
    this.child = null;
    this.pushingState = false;
    if (proc) {
      this.logger.info('停止摄像头推流');
      this.terminateChild(proc);
    }
  }

  private attemptReset(): void {
    this.restartAttempt = 0;
  }

  private launch(isRestart: boolean): void {
    if (!this.desiredRunning || this.child) {
      return;
    }
    const publishUrl = this.buildPublishUrl();
    const args = this.buildArgs(publishUrl);
    let proc: ChildProcess;
    try {
      proc = this.spawnFn(this.ffmpegPath, args, { stdio: ['ignore', 'ignore', 'pipe'] });
    } catch (error) {
      const reason = error instanceof Error ? error.message : String(error);
      this.logger.error(`启动 ffmpeg 失败: ${reason}`);
      this.pushingState = false;
      this.scheduleRestart();
      return;
    }

    this.child = proc;
    this.childStartedAt = Date.now();
    this.pushingState = true;
    this.stderrTail = '';
    if (isRestart) {
      this.restartCount += 1;
    }
    const encoderLabel = this.encoderMode === 'copy' ? 'copy' : 'libx264';
    this.logger.info(
      `启动 ffmpeg 推流 (${isRestart ? '自动重启' : '初始启动'}, encoder=${encoderLabel})`,
    );

    proc.stderr?.on('data', (chunk: Buffer | string) => {
      if (this.child !== proc) {
        return;
      }
      const text = typeof chunk === 'string' ? chunk : chunk.toString('utf8');
      this.stderrTail = `${this.stderrTail}${text}`.slice(-4000);
    });

    let ended = false;
    const handleEnd = (
      code: number | null,
      signal: NodeJS.Signals | null,
      error?: Error,
    ): void => {
      if (ended) {
        return;
      }
      ended = true;
      this.handleProcessEnd(proc, code, signal, error);
    };

    proc.once('error', (error: Error) => {
      handleEnd(null, null, error);
    });
    proc.once('exit', (code: number | null, signal: NodeJS.Signals | null) => {
      handleEnd(code, signal);
    });
  }

  private handleProcessEnd(
    proc: ChildProcess,
    code: number | null,
    signal: NodeJS.Signals | null,
    error?: Error,
  ): void {
    if (this.child !== proc) {
      return;
    }
    this.child = null;
    this.pushingState = false;
    this.lastExitCodeValue = code;
    const ranMs = Math.max(0, Date.now() - this.childStartedAt);

    if (error) {
      this.logger.warn(`ffmpeg 启动失败: ${redactSecretsInText(error.message)}`);
    } else {
      const tail = this.sanitizedStderrTail();
      this.logger.warn(
        `ffmpeg 已退出 code=${code === null ? '-' : code} signal=${signal ?? '-'} 运行 ${ranMs}ms${tail ? `, stderr: ${tail}` : ''}`,
      );
    }

    if (!this.desiredRunning) {
      return;
    }

    const stderrText = this.stderrTail.toLowerCase();
    if (
      this.encoderMode === 'x264' &&
      (stderrText.includes('unknown encoder') ||
        stderrText.includes('encoder not found') ||
        stderrText.includes('error selecting an encoder'))
    ) {
      this.x264Usable = false;
      this.encoderMode = 'copy';
      this.logger.warn('当前 ffmpeg 不支持 libx264, 恢复 copy 编码重试');
    } else if (
      this.encoderMode === 'copy' &&
      this.fallbackEncoder &&
      this.x264Usable &&
      code !== 0 &&
      ranMs < this.stableRunMs
    ) {
      this.encoderMode = 'x264';
      this.logger.warn('copy 编码推流启动失败, 后续使用 libx264 兜底参数');
    }

    if (ranMs >= this.stableRunMs) {
      this.restartAttempt = 0;
    }
    this.scheduleRestart();
  }

  private scheduleRestart(): void {
    if (!this.desiredRunning || this.child || this.restartTimer) {
      return;
    }
    const delay = jitteredBackoffMs(this.restartDelaysMs, this.restartAttempt, this.random);
    this.restartAttempt += 1;
    this.logger.info(`将在 ${delay}ms 后重启 ffmpeg 推流`);
    this.restartTimer = setTimeout(() => {
      this.restartTimer = null;
      if (this.desiredRunning && !this.child) {
        this.launch(true);
      }
    }, delay);
  }

  private buildArgs(publishUrl: string): string[] {
    const args = [
      '-hide_banner',
      '-loglevel',
      'warning',
      '-re',
      '-stream_loop',
      '-1',
      '-i',
      this.testVideo,
      '-an',
    ];
    if (this.encoderMode === 'copy') {
      args.push('-c:v', 'copy');
    } else {
      args.push(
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
      );
    }
    args.push('-f', 'flv', publishUrl);
    return args;
  }

  private buildPublishUrl(): string {
    return `${this.rtmpBaseUrl}/${this.id}?key=${this.streamKey}`;
  }

  private sanitizedStderrTail(): string {
    const line = this.stderrTail
      .split(/\r?\n/)
      .map((item) => item.trim())
      .filter((item) => item.length > 0)
      .slice(-1)[0];
    if (!line) {
      return '';
    }
    const redacted = redactSecretsInText(line);
    return redacted.length > 300 ? `${redacted.slice(0, 300)}...` : redacted;
  }

  private terminateChild(proc: ChildProcess): void {
    try {
      proc.kill('SIGTERM');
    } catch {
      return;
    }
    const killTimer = setTimeout(() => {
      try {
        if (proc.exitCode === null && proc.signalCode === null) {
          proc.kill('SIGKILL');
        }
      } catch {
        // 进程已退出
      }
    }, 2000);
    killTimer.unref();
  }

  private clearRestartTimer(): void {
    if (this.restartTimer) {
      clearTimeout(this.restartTimer);
      this.restartTimer = null;
    }
  }
}
