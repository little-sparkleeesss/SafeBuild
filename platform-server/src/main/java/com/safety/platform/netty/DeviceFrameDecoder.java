package com.safety.platform.netty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Length-prefixed frame decoder: 4-byte big-endian length + UTF-8 JSON payload.
 * Invalid length, oversized frames, malformed JSON or invalid UTF-8 close the connection.
 */
public class DeviceFrameDecoder extends ByteToMessageDecoder {
    public static final int MAX_FRAME_BYTES = 64 * 1024;
    private static final Logger log = LoggerFactory.getLogger(DeviceFrameDecoder.class);
    private final ObjectMapper objectMapper;

    public DeviceFrameDecoder(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        while (in.readableBytes() >= 4) {
            in.markReaderIndex();
            int length = in.readInt();
            if (length <= 0 || length > MAX_FRAME_BYTES) {
                log.warn("Invalid frame length {}, closing connection", length);
                in.clear();
                ctx.close();
                return;
            }
            if (in.readableBytes() < length) {
                in.resetReaderIndex();
                return;
            }
            byte[] bytes = new byte[length];
            in.readBytes(bytes);
            try {
                String json = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes)).toString();
                JsonNode node = objectMapper.readTree(json);
                if (node == null || !node.isObject()) {
                    throw new IllegalArgumentException("frame is not a JSON object");
                }
                out.add(node);
            } catch (CharacterCodingException ex) {
                log.warn("Invalid UTF-8 frame, closing connection");
                in.clear();
                ctx.close();
                return;
            } catch (Exception ex) {
                log.warn("Malformed JSON frame, closing connection: {}", ex.getMessage());
                in.clear();
                ctx.close();
                return;
            }
        }
    }
}
