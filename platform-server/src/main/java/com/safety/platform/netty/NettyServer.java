package com.safety.platform.netty;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.safety.platform.command.CommandDispatcher;
import com.safety.platform.config.AppProperties;
import com.safety.platform.device.DeviceService;
import com.safety.platform.telemetry.IngestionService;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.concurrent.DefaultEventExecutorGroup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class NettyServer implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(NettyServer.class);
    private final AppProperties properties;
    private final DeviceService deviceService;
    private final DeviceSessionRegistry sessionRegistry;
    private final IngestionService ingestionService;
    private final CommandDispatcher commandDispatcher;
    private final ObjectMapper objectMapper;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private EventLoopGroup bossGroup;
    private EventLoopGroup workerGroup;
    private DefaultEventExecutorGroup businessGroup;
    private Channel serverChannel;

    public NettyServer(AppProperties properties, DeviceService deviceService,
                       DeviceSessionRegistry sessionRegistry, IngestionService ingestionService,
                       CommandDispatcher commandDispatcher, ObjectMapper objectMapper) {
        this.properties = properties;
        this.deviceService = deviceService;
        this.sessionRegistry = sessionRegistry;
        this.ingestionService = ingestionService;
        this.commandDispatcher = commandDispatcher;
        this.objectMapper = objectMapper;
    }

    @Override
    public void start() {
        if (!properties.getNetty().isEnabled() || !running.compareAndSet(false, true)) return;
        bossGroup = new NioEventLoopGroup(1);
        workerGroup = new NioEventLoopGroup();
        businessGroup = new DefaultEventExecutorGroup(8);
        int idleSeconds = properties.getNetty().getIdleTimeoutSeconds();
        try {
            ServerBootstrap bootstrap = new ServerBootstrap();
            bootstrap.group(bossGroup, workerGroup)
                    .channel(NioServerSocketChannel.class)
                    .option(ChannelOption.SO_BACKLOG, 128)
                    .childOption(ChannelOption.SO_KEEPALIVE, true)
                    .childOption(ChannelOption.TCP_NODELAY, true)
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel ch) {
                            ch.pipeline().addLast(new IdleStateHandler(idleSeconds, 0, 0, TimeUnit.SECONDS));
                            ch.pipeline().addLast(new DeviceFrameDecoder(objectMapper));
                            ch.pipeline().addLast(new DeviceFrameEncoder(objectMapper));
                            ch.pipeline().addLast(businessGroup, new DeviceChannelHandler(properties, deviceService,
                                    sessionRegistry, ingestionService, commandDispatcher, objectMapper));
                        }
                    });
            serverChannel = bootstrap.bind(properties.getNetty().getPort()).sync().channel();
            log.info("Device TCP server listening on port {}", properties.getNetty().getPort());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            running.set(false);
            shutdownGroups();
        } catch (Exception ex) {
            running.set(false);
            shutdownGroups();
            throw new IllegalStateException("Failed to start TCP server on port " + properties.getNetty().getPort(), ex);
        }
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) return;
        if (serverChannel != null) serverChannel.close().syncUninterruptibly();
        shutdownGroups();
    }

    private void shutdownGroups() {
        if (bossGroup != null) bossGroup.shutdownGracefully();
        if (workerGroup != null) workerGroup.shutdownGracefully();
        if (businessGroup != null) businessGroup.shutdownGracefully();
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }
}
