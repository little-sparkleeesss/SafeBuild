package com.safety.platform.netty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeviceFrameDecoderTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private ByteBuf frame(String json) {
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        ByteBuf buf = Unpooled.buffer();
        buf.writeInt(payload.length);
        buf.writeBytes(payload);
        return buf;
    }

    @Test
    void decodesSingleFrame() {
        EmbeddedChannel channel = new EmbeddedChannel(new DeviceFrameDecoder(mapper));
        channel.writeInbound(frame("{\"version\":1,\"type\":\"PING\",\"requestId\":\"r1\"}"));
        JsonNode node = channel.readInbound();
        assertNotNull(node);
        assertEquals("PING", node.get("type").asText());
    }

    @Test
    void decodesFrameSplitAcrossMultipleWrites() {
        EmbeddedChannel channel = new EmbeddedChannel(new DeviceFrameDecoder(mapper));
        ByteBuf full = frame("{\"version\":1,\"type\":\"AUTH\",\"requestId\":\"r2\",\"data\":{\"deviceId\":\"d\"}}");
        ByteBuf part1 = full.readBytes(2);
        ByteBuf part2 = full.readBytes(5);
        ByteBuf part3 = full.readBytes(full.readableBytes());
        channel.writeInbound(part1);
        assertNull(channel.readInbound());
        channel.writeInbound(part2);
        assertNull(channel.readInbound());
        channel.writeInbound(part3);
        JsonNode node = channel.readInbound();
        assertNotNull(node);
        assertEquals("AUTH", node.get("type").asText());
    }

    @Test
    void decodesStickyFramesInOrder() {
        EmbeddedChannel channel = new EmbeddedChannel(new DeviceFrameDecoder(mapper));
        ByteBuf a = frame("{\"version\":1,\"type\":\"PING\",\"requestId\":\"a\"}");
        ByteBuf b = frame("{\"version\":1,\"type\":\"STATE\",\"requestId\":\"b\",\"data\":{\"state\":\"IDLE\"}}");
        ByteBuf combined = Unpooled.wrappedBuffer(a, b);
        channel.writeInbound(combined);
        JsonNode first = channel.readInbound();
        JsonNode second = channel.readInbound();
        assertEquals("a", first.get("requestId").asText());
        assertEquals("b", second.get("requestId").asText());
        assertNull(channel.readInbound());
    }

    @Test
    void rejectsZeroLengthAndOversizeFramesByClosing() {
        EmbeddedChannel zero = new EmbeddedChannel(new DeviceFrameDecoder(mapper));
        ByteBuf zeroBuf = Unpooled.buffer();
        zeroBuf.writeInt(0);
        zero.writeInbound(zeroBuf);
        assertFalse(zero.isActive());

        EmbeddedChannel big = new EmbeddedChannel(new DeviceFrameDecoder(mapper));
        ByteBuf bigBuf = Unpooled.buffer();
        bigBuf.writeInt(DeviceFrameDecoder.MAX_FRAME_BYTES + 1);
        big.writeInbound(bigBuf);
        assertFalse(big.isActive());
    }

    @Test
    void rejectsMalformedJsonAndNonObject() {
        EmbeddedChannel badJson = new EmbeddedChannel(new DeviceFrameDecoder(mapper));
        badJson.writeInbound(frame("{not-json"));
        assertFalse(badJson.isActive());

        EmbeddedChannel array = new EmbeddedChannel(new DeviceFrameDecoder(mapper));
        array.writeInbound(frame("[1,2,3]"));
        assertFalse(array.isActive());
    }

    @Test
    void rejectsInvalidUtf8() {
        EmbeddedChannel channel = new EmbeddedChannel(new DeviceFrameDecoder(mapper));
        byte[] invalid = new byte[]{'{', (byte) 0xC3, (byte) 0x28, '}'};
        ByteBuf buf = Unpooled.buffer();
        buf.writeInt(invalid.length);
        buf.writeBytes(invalid);
        channel.writeInbound(buf);
        assertFalse(channel.isActive());
    }

    @Test
    void encoderWritesLengthPrefixAndJson() throws Exception {
        EmbeddedChannel channel = new EmbeddedChannel(new DeviceFrameEncoder(mapper));
        channel.writeOutbound(new Envelope(1, "PONG", "req-1", null));
        ByteBuf out = channel.readOutbound();
        int length = out.readInt();
        byte[] payload = new byte[length];
        out.readBytes(payload);
        JsonNode node = mapper.readTree(payload);
        assertEquals("PONG", node.get("type").asText());
        assertEquals("req-1", node.get("requestId").asText());
        assertEquals(1, node.get("version").asInt());
        assertTrue(out.readableBytes() == 0);
    }
}
