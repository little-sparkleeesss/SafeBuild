export type LogLevel = 'debug' | 'info' | 'warn' | 'error';

const LEVEL_WEIGHT: Record<LogLevel, number> = {
  debug: 10,
  info: 20,
  warn: 30,
  error: 40,
};

function formatTimestamp(date: Date): string {
  return date.toISOString();
}

export class Logger {
  private readonly threshold: number;

  constructor(
    readonly level: LogLevel,
    private readonly prefix: string = 'simulator',
  ) {
    this.threshold = LEVEL_WEIGHT[level];
  }

  child(prefix: string): Logger {
    const child = new Logger(this.level, `${this.prefix}][${prefix}`);
    return child;
  }

  debug(message: string): void {
    this.write('debug', message);
  }

  info(message: string): void {
    this.write('info', message);
  }

  warn(message: string): void {
    this.write('warn', message);
  }

  error(message: string): void {
    this.write('error', message);
  }

  private write(level: LogLevel, message: string): void {
    if (LEVEL_WEIGHT[level] < this.threshold) {
      return;
    }
    const line = `[${formatTimestamp(new Date())}] [${level.toUpperCase()}] [${this.prefix}] ${message}`;
    if (level === 'error' || level === 'warn') {
      console.error(line);
    } else {
      console.log(line);
    }
  }
}

export function isLogLevel(value: string): value is LogLevel {
  return value === 'debug' || value === 'info' || value === 'warn' || value === 'error';
}
