import assert from 'node:assert/strict';
import test from 'node:test';
import { decodeDriveFrame, encodeDriveFrame } from '../src/lib/driveWireCodec.ts';

test('DriveWireCodec round-trips all 8 frame types cleanly', () => {
  const frames = [
    {
      kind: 'start',
      transferId: 'tx_1',
      fileName: 'photo.png',
      fileSize: 1234567,
      chunkSize: 262144,
      sha256Expected: 'sha256:abcdef0123456789',
    },
    {
      kind: 'need',
      transferId: 'tx_1',
      completedBitmap: new Uint8Array([0x0f, 0x80]),
    },
    {
      kind: 'chunk',
      transferId: 'tx_1',
      index: 3,
      subOffset: 32768,
      chunkTotalLength: 262144,
      data: new Uint8Array([1, 2, 3, 4, 5]),
    },
    { kind: 'complete', transferId: 'tx_1' },
    { kind: 'ack', transferId: 'tx_1', sha256Verified: true, savedTo: 'Downloads/photo.png' },
    { kind: 'cancel', transferId: 'tx_1', reason: 'User cancelled' },
    { kind: 'pause', transferId: 'tx_1', paused: true },
    { kind: 'chunk_ack', transferId: 'tx_1', chunkIndex: 7 },
  ];

  for (const frame of frames) {
    const encoded = encodeDriveFrame(frame);
    const decoded = decodeDriveFrame(encoded);
    assert.deepEqual(decoded, frame);
  }
});
