package com.safety.platform.netty;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.netty.channel.Channel;
import io.netty.channel.ChannelId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

@Component
public class DeviceSessionRegistry {
    private static final Logger log = LoggerFactory.getLogger(DeviceSessionRegistry.class);
    private final Map<String, Channel> deviceChannels = new ConcurrentHashMap<>();
    private final Map<ChannelId, String> channelDevices = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper;

    public DeviceSessionRegistry(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * Bind a newly authenticated channel to a device. Any previous connection for the same device is closed.
     */
    public void register(String deviceId, Channel channel) {
        Channel previous = deviceChannels.put(deviceId, channel);
        channelDevices.put(channel.id(), deviceId);
        if (previous != null && previous != channel) {
            log.info("Closing previous connection for device {}", deviceId);
            previous.close();
        }
    }

    /**
     * Remove mapping if this channel is still the current one. Returns the deviceId or null.
     */
    public String removeIfCurrent(Channel channel) {
        String deviceId = channelDevices.remove(channel.id());
        if (deviceId == null) return null;
        boolean removed = deviceChannels.remove(deviceId, channel);
        return removed ? deviceId : null;
    }

    public boolean isActive(String deviceId) {
        Channel channel = deviceChannels.get(deviceId);
        return channel != null && channel.isActive();
    }

    public Channel get(String deviceId) {
        return deviceChannels.get(deviceId);
    }

    /**
     * Send an envelope to a device and wait briefly for the write to complete.
     * Returns false when there is no active connection or the write failed.
     */
    public boolean send(String deviceId, String type, String requestId, Object data) {
        Channel channel = deviceChannels.get(deviceId);
        if (channel == null || !channel.isActive()) {
            return false;
        }
        Envelope envelope = new Envelope(1, type, requestId, objectMapper.valueToTree(data));
        io.netty.channel.ChannelFuture future = channel.writeAndFlush(envelope);
        try {
            return future.await(1000, java.util.concurrent.TimeUnit.MILLISECONDS) && future.isSuccess();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public int activeCount() {
        return (int) deviceChannels.values().stream().filter(Channel::isActive).count();
    }

    /**
     * Force-close the current connection for device and drop the mapping.
     */
    public void closeConnection(String deviceId) {
        Channel channel = deviceChannels.remove(deviceId);
        if (channel != null) {
            channelDevices.remove(channel.id());
            channel.close();
        }
    }

    public void closeAll() {
        for (String deviceId : deviceChannels.keySet()) {
            closeConnection(deviceId);
        }
    }

    /**
     * Used by ChannelInactive to remove reverse mapping even when not the current channel.
     */
    public void forgetChannel(Channel channel) {
        channelDevices.remove(channel.id());
    }
}
