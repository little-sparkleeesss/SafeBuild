package com.safety.platform.netty;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToByteEncoder;

public class DeviceFrameEncoder extends MessageToByteEncoder<Envelope> {
    private final ObjectMapper objectMapper;

    public DeviceFrameEncoder(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    protected void encode(ChannelHandlerContext ctx, Envelope msg, ByteBuf out) throws Exception {
        byte[] payload = objectMapper.writeValueAsBytes(msg);
        out.writeInt(payload.length);
        out.writeBytes(payload);
    }
}
