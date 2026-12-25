import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  FrameDecoder,
  MAX_FRAME_SIZE,
  PROTOCOL_VERSION,
  ProtocolFrameError,
  encodeFrame,
  isValidEnvelope,
  parseAckData,
  type Envelope,
} from '../src/protocol.js';

function sampleEnvelope(overrides: Partial<Envelope> = {}): Envelope {
  return {
    version: PROTOCOL_VERSION,
    type: 'TELEMETRY',
    requestId: 'req-1',
    data: { seq: 1, ts: 1700000000000, metrics: { pm10: 80 } },
    ...overrides,
  };
}

test('encodeFrame 写入 4 字节大端长度与 UTF-8 JSON', () => {
  const envelope = sampleEnvelope();
  const frame = encodeFrame(envelope);
  const expectedJson = Buffer.from(JSON.stringify(envelope), 'utf8');
  assert.equal(frame.readUInt32BE(0), expectedJson.length);
  assert.deepEqual(frame.subarray(4), expectedJson);
  assert.deepEqual(JSON.parse(frame.subarray(4).toString('utf8')), envelope);
});

test('encodeFrame 拒绝超过 64 KiB 的帧', () => {
  const envelope = sampleEnvelope({
    data: { payload: 'x'.repeat(MAX_FRAME_SIZE) },
  });
  assert.throws(() => encodeFrame(envelope), ProtocolFrameError);
});

test('FrameDecoder 逐字节重组半包帧', () => {
  const envelope = sampleEnvelope({ requestId: 'req-split' });
  const frame = encodeFrame(envelope);
  const decoder = new FrameDecoder();
  for (let index = 0; index < frame.length - 1; index += 1) {
    assert.deepEqual(decoder.push(frame.subarray(index, index + 1)), []);
  }
  const decoded = decoder.push(frame.subarray(frame.length - 1));
  assert.deepEqual(decoded, [envelope]);
  assert.equal(decoder.bufferedBytes, 0);
});

test('FrameDecoder 拆分粘连帧并保留不完整尾帧', () => {
  const first = sampleEnvelope({ requestId: 'req-1' });
  const second = sampleEnvelope({ requestId: 'req-2', type: 'PONG', data: {} });
  const third = sampleEnvelope({ requestId: 'req-3', type: 'ACK', data: { code: 0, message: 'ok' } });
  const frame3 = encodeFrame(third);
  const combined = Buffer.concat([encodeFrame(first), encodeFrame(second), frame3.subarray(0, 5)]);

  const decoder = new FrameDecoder();
  const firstBatch = decoder.push(combined);
  assert.deepEqual(firstBatch, [first, second]);
  assert.equal(decoder.bufferedBytes, 5);
  const secondBatch = decoder.push(frame3.subarray(5));
  assert.deepEqual(secondBatch, [third]);
  assert.equal(decoder.bufferedBytes, 0);
});

test('FrameDecoder 拒绝 0 长度与超长帧', () => {
  const zero = Buffer.alloc(4);
  assert.throws(() => new FrameDecoder().push(zero), ProtocolFrameError);

  const huge = Buffer.alloc(4);
  huge.writeUInt32BE(MAX_FRAME_SIZE + 1, 0);
  assert.throws(() => new FrameDecoder().push(huge), ProtocolFrameError);
});

test('FrameDecoder 拒绝非法 UTF-8, 非法 JSON 与缺失信封字段', () => {
  const invalidUtf8 = Buffer.from([0, 0, 0, 2, 0xff, 0xfe]);
  assert.throws(() => new FrameDecoder().push(invalidUtf8), ProtocolFrameError);

  const badJsonPayload = Buffer.from('{bad', 'utf8');
  const badJsonFrame = Buffer.alloc(4 + badJsonPayload.length);
  badJsonFrame.writeUInt32BE(badJsonPayload.length, 0);
  badJsonPayload.copy(badJsonFrame, 4);
  assert.throws(() => new FrameDecoder().push(badJsonFrame), ProtocolFrameError);

  const noData = Buffer.from(JSON.stringify({ version: 1, type: 'ACK', requestId: 'x' }), 'utf8');
  const noDataFrame = Buffer.alloc(4 + noData.length);
  noDataFrame.writeUInt32BE(noData.length, 0);
  noData.copy(noDataFrame, 4);
  assert.throws(() => new FrameDecoder().push(noDataFrame), ProtocolFrameError);
});

test('isValidEnvelope 与 parseAckData 校验基本字段', () => {
  assert.equal(isValidEnvelope(sampleEnvelope()), true);
  assert.equal(isValidEnvelope({ version: 1, type: 'ACK', requestId: 'x' }), false);
  assert.equal(isValidEnvelope({ version: 1, type: 'ACK', requestId: 'x', data: null }), false);

  assert.deepEqual(parseAckData({ code: 0, message: 'ok' }), { code: 0, message: 'ok' });
  assert.deepEqual(
    parseAckData({ code: 2001, message: 'busy', data: { retry: true } }),
    { code: 2001, message: 'busy', data: { retry: true } },
  );
  assert.equal(parseAckData({ code: '0', message: 'ok' }), null);
  assert.equal(parseAckData({ code: 0, message: 123 }), null);
  assert.equal(parseAckData(null), null);
});
