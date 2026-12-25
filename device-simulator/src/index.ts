import fs from 'node:fs';
import { loadAppConfig } from './config.js';
import { startControlServer } from './control-server.js';
import { Logger } from './logger.js';
import { redactSecretsInText } from './redact.js';
import { Simulator } from './simulator.js';

async function main(): Promise<void> {
  let config;
  try {
    config = loadAppConfig();
  } catch (error) {
    const reason = error instanceof Error ? error.message : String(error);
    console.error(`[simulator] 配置加载失败: ${reason}`);
    process.exit(1);
  }

  const logger = new Logger(config.logLevel);
  logger.info(
    `加载配置 ${config.configPath}: ${config.devices.length} 台 TCP 设备, ${config.cameras.length} 路摄像头`,
  );
  logger.info(
    `TCP 目标 ${config.tcpHost}:${config.tcpPort}, RTMP ${redactSecretsInText(config.rtmpBaseUrl)}, 控制端口 ${config.controlPort}`,
  );
  if (config.cameras.length > 0 && !fs.existsSync(config.testVideo)) {
    logger.warn(`测试视频不存在: ${config.testVideo}, ffmpeg 将失败并按退避自动重试`);
  }

  const simulator = new Simulator(config, logger);
  let controlServer;
  try {
    controlServer = await startControlServer(simulator, logger, config.controlPort, '0.0.0.0');
  } catch (error) {
    const reason = error instanceof Error ? error.message : String(error);
    logger.error(`控制服务启动失败 (端口 ${config.controlPort}): ${reason}`);
    process.exit(1);
  }

  logger.info(`控制服务已监听 http://0.0.0.0:${controlServer.port}`);
  simulator.start();

  let shuttingDown = false;
  const shutdown = (signal: string): void => {
    if (shuttingDown) {
      return;
    }
    shuttingDown = true;
    logger.info(`收到 ${signal}, 开始退出`);
    simulator.stop();
    const forceExit = setTimeout(() => {
      logger.warn('退出超时, 强制结束进程');
      process.exit(0);
    }, 3000);
    forceExit.unref();
    controlServer
      .close()
      .then(() => {
        process.exit(0);
      })
      .catch(() => {
        process.exit(0);
      });
  };

  process.on('SIGTERM', () => shutdown('SIGTERM'));
  process.on('SIGINT', () => shutdown('SIGINT'));
}

main().catch((error: unknown) => {
  const reason = error instanceof Error ? error.message : String(error);
  console.error(`[simulator] 启动失败: ${reason}`);
  process.exit(1);
});
