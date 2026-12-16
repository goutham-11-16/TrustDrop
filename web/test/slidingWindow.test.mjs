import assert from 'node:assert/strict';
import test from 'node:test';
import { createSHA256 } from 'hash-wasm';
import { decodeDriveFrame, encodeDriveFrame } from '../src/lib/driveWireCodec.ts';
import {
  FLOW_CONTROL,
  SlidingWindowController,
  receiveFileOverWebRtc,
  sendFileOverWebRtc,
  sendFileOverWsRelay,
} from '../src/lib/transferEngine.ts';

function createMemoryWirePair(transferId, onWireFrame) {
  const mkSide = () => ({
    selectedPath: 'WEBRTC_P2P',
    queue: [],
    waiters: [],
    chunkAckHandler: null,
    closeHandler: null,
    peer: null,
    setChunkAckHandler(fn) {
      this.chunkAckHandler = fn;
    },
    setCloseHandler(fn) {
      this.closeHandler = fn;
    },
    push(frame) {
      if (frame && frame.kind === 'chunk_ack' && frame.transferId === transferId && this.chunkAckHandler) {
        this.chunkAckHandler(frame.chunkIndex);
        return;
      }
      const w = this.waiters.shift();
      if (w) {
        w(frame);
      } else if (frame !== null) {
        this.queue.push(frame);
      }
    },
    async sendFrame(frame) {
      const encoded = encodeDriveFrame(frame);
      const decoded = decodeDriveFrame(encoded);
      assert.ok(decoded, `Frame ${frame.kind} must decode cleanly`);
      onWireFrame?.(decoded);
      queueMicrotask(() => this.peer.push(decoded));
      return true;
    },
    receiveFrame(timeoutMs = 5000) {
      if (this.queue.length > 0) {
        return Promise.resolve(this.queue.shift());
      }
      return new Promise((resolve) => {
        const t = setTimeout(() => {
          const idx = this.waiters.indexOf(wrapped);
          if (idx >= 0) this.waiters.splice(idx, 1);
          resolve(null);
        }, timeoutMs);
        const wrapped = (f) => {
          clearTimeout(t);
          resolve(f);
        };
        this.waiters.push(wrapped);
      });
    },
  });

  const a = mkSide();
  const b = mkSide();
  a.peer = b;
  b.peer = a;
  return [a, b];
}

test('SlidingWindowController enforces 1 MiB / chunk cap once peer ACKs arrive', async () => {
  const totalChunks = 16;
  const chunkBytes = 128 * 1024; // 128 KB chunks -> 8 chunks = 1 MiB
  const win = new SlidingWindowController({
    totalBytes: totalChunks * chunkBytes,
    totalChunks,
  });

  // Before first ACK (legacy mode), canSend never stalls and reportedBytes uses sentBytes
  assert.equal(win.hasPeerAck, false);
  assert.equal(win.canSend(chunkBytes), true);

  for (let i = 0; i < 4; i++) {
    win.onSliceSent(chunkBytes);
    win.onChunkSent(i, chunkBytes);
  }
  assert.equal(win.reportedBytes, 4 * chunkBytes);

  // First ACK engages sliding window and synchronizes reportedBytes to ACKed bytes
  win.onAck(1); // ACKs chunks 0 and 1 -> 256 KB acked, chunks 2 and 3 still in flight (256 KB)
  assert.equal(win.hasPeerAck, true);
  assert.equal(win.ackedBytes, 2 * chunkBytes);
  assert.equal(win.reportedBytes, 2 * chunkBytes);
  assert.equal(win.inFlightBytes, 2 * chunkBytes);

  // Fill remaining 768 KB up to 1 MiB total in flight (chunks 2..9 = 8 chunks = 1 MiB)
  for (let i = 4; i < 10; i++) {
    assert.equal(win.canSend(chunkBytes), true);
    win.onSliceSent(chunkBytes);
    win.onChunkSent(i, chunkBytes);
  }
  assert.equal(win.inFlightBytes, FLOW_CONTROL.MAX_IN_FLIGHT_BYTES);
  assert.equal(win.canSend(chunkBytes), false);

  // waitForSendSlot blocks until an ACK frees window capacity
  let unblocked = false;
  const waiter = win.waitForSendSlot(chunkBytes).then((ok) => {
    unblocked = true;
    return ok;
  });
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(unblocked, false);

  win.onAck(5); // frees 4 chunks (512 KB)
  assert.equal(await waiter, true);
  assert.equal(unblocked, true);
  assert.equal(win.reportedBytes, 6 * chunkBytes);
});

test('SlidingWindowController enforces MAX_IN_FLIGHT_CHUNKS and permits oversized single chunks', async () => {
  const winChunks = new SlidingWindowController({
    totalBytes: 20 * 1024,
    totalChunks: 20,
  });
  winChunks.onAck(-1); // engage flow control immediately
  for (let i = 0; i < FLOW_CONTROL.MAX_IN_FLIGHT_CHUNKS; i++) {
    assert.equal(winChunks.canSend(1024), true);
    winChunks.onChunkSent(i, 1024);
  }
  assert.equal(winChunks.inFlightChunks, FLOW_CONTROL.MAX_IN_FLIGHT_CHUNKS);
  assert.equal(winChunks.canSend(1024), false);

  // Oversized 4 MiB chunk when window is empty never deadlocks
  const bigWin = new SlidingWindowController({
    totalBytes: 8 * 1024 * 1024,
    totalChunks: 2,
  });
  bigWin.onAck(-1);
  assert.equal(bigWin.canSend(4 * 1024 * 1024), true);
  bigWin.onChunkSent(0, 4 * 1024 * 1024);
  assert.equal(bigWin.canSend(4 * 1024 * 1024), false);

  let abortedResult = true;
  const abortedWait = bigWin.waitForSendSlot(4 * 1024 * 1024).then((v) => {
    abortedResult = v;
  });
  bigWin.abort('Cancelled');
  await abortedWait;
  assert.equal(abortedResult, false);
});

test('WebRTC sender & receiver exchange periodic chunk_ack frames and keep progress synchronized', async () => {
  // 1.4 MiB file -> 64 KB chunks when < 1 MB? Use 1.4 MiB so selectChunkSize picks 256 KB (6 chunks)
  const size = 1400 * 1024;
  const bytes = new Uint8Array(size);
  for (let i = 0; i < bytes.length; i++) bytes[i] = (i * 31) & 0xff;
  const blob = new Blob([bytes]);

  const hasher = await createSHA256();
  hasher.init();
  hasher.update(bytes);
  const sha256Expected = `sha256:${hasher.digest('hex')}`;

  const chunkAckIndices = [];
  const [senderSess, receiverSess] = createMemoryWirePair('tx_webrtc_1', (f) => {
    if (f.kind === 'chunk_ack') chunkAckIndices.push(f.chunkIndex);
  });

  const senderProgress = [];
  const receiverProgress = [];

  const [sendRes, recvRes] = await Promise.all([
    sendFileOverWebRtc({
      session: senderSess,
      transferId: 'tx_webrtc_1',
      file: Object.assign(blob, { name: 'big.bin' }),
      sha256Expected,
      isPaused: () => false,
      isCancelled: () => false,
      callbacks: {
        onProgress: (tx) => senderProgress.push(tx),
        onStateChange: () => {},
      },
    }),
    receiveFileOverWebRtc({
      session: receiverSess,
      transferId: 'tx_webrtc_1',
      fileName: 'big.bin',
      expectedSize: size,
      sha256Expected,
      autoVerifySha256: true,
      isCancelled: () => false,
      callbacks: {
        onProgress: (rx) => receiverProgress.push(rx),
        onStateChange: () => {},
      },
    }),
  ]);

  assert.equal(sendRes.ok, true);
  assert.equal(sendRes.sha256Verified, true);
  assert.equal(recvRes.ok, true);
  assert.equal(recvRes.sha256Verified, true);
  // 6 chunks of 256 KB (final ~120 KB): each chunk >= 256 KB triggers immediate ACK -> chunks 0..5 acked
  assert.ok(chunkAckIndices.length >= 2, `Expected multiple chunk_ack frames, got ${chunkAckIndices}`);
  assert.equal(chunkAckIndices[chunkAckIndices.length - 1], 5);
  assert.equal(senderProgress[senderProgress.length - 1], size);
  assert.equal(receiverProgress[receiverProgress.length - 1], size);
});

test('WS relay sender gates on transfer:chunk-ack sliding window and falls back cleanly for legacy peers', async () => {
  // 1) ACKing peer (1.25 MiB -> 20 x 64 KB chunks)
  const size = 20 * 64 * 1024;
  const payload = new Uint8Array(size).fill(7);
  const blob = Object.assign(new Blob([payload]), { name: 'relay.bin' });

  let ackCb = null;
  let sentChunks = [];
  const ackedProgress = [];

  const sendPromise = sendFileOverWsRelay({
    transferId: 'tx_ws_1',
    targetDeviceId: 'dev_rx',
    file: blob,
    registerAckHandler: (_id, onAck) => {
      ackCb = onAck;
      return () => {
        ackCb = null;
      };
    },
    isPaused: () => false,
    isCancelled: () => false,
    sendSignaling: (type, _target, _txId, pl) => {
      if (type === 'transfer:chunk') {
        const idx = Number(pl.index);
        assert.equal(pl.offset, idx * 64 * 1024);
        sentChunks.push(idx);
        // Simulate receiver ACKing every 4 chunks & final chunk asynchronously
        if (idx % 4 === 3 || idx === 19) {
          setTimeout(() => {
            ackCb?.(idx, Math.min(size, (idx + 1) * 64 * 1024));
          }, 2);
        }
      }
      return true;
    },
    callbacks: {
      onProgress: (tx) => ackedProgress.push(tx),
      onStateChange: () => {},
    },
  });

  const wsRes = await sendPromise;
  assert.equal(wsRes.ok, true);
  assert.equal(sentChunks.length, 20);
  assert.equal(ackedProgress[ackedProgress.length - 1], size);

  // 2) Legacy non-ACKing peer never stalls
  const smallBlob = Object.assign(new Blob([new Uint8Array(3 * 64 * 1024)]), { name: 'legacy.bin' });
  const legacyProgress = [];
  const legacyRes = await sendFileOverWsRelay({
    transferId: 'tx_ws_legacy',
    targetDeviceId: 'dev_old',
    file: smallBlob,
    registerAckHandler: () => () => {},
    isPaused: () => false,
    isCancelled: () => false,
    sendSignaling: () => true,
    callbacks: {
      onProgress: (tx) => legacyProgress.push(tx),
      onStateChange: () => {},
    },
  });
  assert.equal(legacyRes.ok, true);
  assert.equal(legacyProgress[legacyProgress.length - 1], 3 * 64 * 1024);
});
