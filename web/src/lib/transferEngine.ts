import { createSHA256 } from 'hash-wasm';
import {
  DRIVE_CONSTANTS,
  DriveFrame,
  decodeDriveFrame,
  encodeDriveFrame,
  selectChunkSize,
} from './driveWireCodec';
import { FLOW_CONTROL, SlidingWindowController } from './slidingWindow';
import { bytesToBase64Export, base64ToBytes } from './crypto';
import { IceServerSpec, TransferPath } from '../types/trustdrop';

export { FLOW_CONTROL, SlidingWindowController };

export interface DriveFrameTransport {
  selectedPath: TransferPath;
  sendFrame(frame: DriveFrame): Promise<boolean>;
  receiveFrame(timeoutMs?: number): Promise<DriveFrame | null>;
  setChunkAckHandler?(handler: ((chunkIndex: number) => void) | null): void;
  setCloseHandler?(handler: (() => void) | null): void;
}

export type SendSignalingFn = (
  type: string,
  targetDeviceId: string,
  transferId: string,
  payload?: Record<string, unknown>,
) => boolean;

export interface TransferProgressCallbacks {
  onProgress: (transferredBytes: number, totalBytes: number, path: TransferPath) => void;
  onStateChange: (state: 'TRANSFERRING' | 'PAUSED' | 'VERIFYING') => void;
  onLog?: (msg: string) => void;
}

export class WebRtcSession {
  private pc: RTCPeerConnection;
  private dc: RTCDataChannel | null = null;
  private remoteDescSet = false;
  private pendingIce: RTCIceCandidateInit[] = [];
  private closed = false;
  private frameQueue: DriveFrame[] = [];
  private frameWaiters: Array<(f: DriveFrame | null) => void> = [];
  private openResolve: ((ok: boolean) => void) | null = null;
  private openPromise: Promise<boolean>;
  private writableResolve: (() => void) | null = null;
  private chunkAckHandler: ((chunkIndex: number) => void) | null = null;
  private closeHandler: (() => void) | null = null;
  public selectedPath: TransferPath = 'WEBRTC_P2P';

  constructor(
    private transferId: string,
    private targetDeviceId: string,
    iceServers: IceServerSpec[],
    allowTurnFallback: boolean,
    private sendSignaling: SendSignalingFn,
  ) {
    const filteredIce = allowTurnFallback
      ? iceServers
      : iceServers.map((s) => ({
          ...s,
          urls: s.urls.filter((u) => !u.startsWith('turn:') && !u.startsWith('turns:')),
        })).filter((s) => s.urls.length > 0);

    this.pc = new RTCPeerConnection({
      iceServers: filteredIce.length > 0 ? filteredIce : [{ urls: ['stun:stun.l.google.com:19302'] }],
    });

    this.openPromise = new Promise((resolve) => {
      this.openResolve = resolve;
    });

    this.pc.onicecandidate = (ev) => {
      if (!ev.candidate || this.closed) return;
      this.sendSignaling('rtc:ice-candidate', this.targetDeviceId, this.transferId, {
        candidate: ev.candidate.candidate,
        sdpMid: ev.candidate.sdpMid ?? '',
        sdpMLineIndex: ev.candidate.sdpMLineIndex ?? 0,
      });
    };

    this.pc.oniceconnectionstatechange = async () => {
      const st = this.pc.iceConnectionState;
      if (st === 'connected' || st === 'completed') {
        try {
          const stats = await this.pc.getStats();
          stats.forEach((report) => {
            if (report.type === 'candidate-pair' && report.state === 'succeeded') {
              const local = stats.get(report.localCandidateId);
              const remote = stats.get(report.remoteCandidateId);
              if (local?.candidateType === 'relay' || remote?.candidateType === 'relay') {
                this.selectedPath = 'TURN_RELAY';
              }
            }
          });
        } catch {
          // Ignore stats errors
        }
      } else if (st === 'failed' || st === 'closed') {
        this.openResolve?.(false);
        this.openResolve = null;
      }
    };

    this.pc.ondatachannel = (ev) => {
      if (!this.closed) {
        this.attachDataChannel(ev.channel);
      }
    };
  }

  private attachDataChannel(dc: RTCDataChannel) {
    this.dc = dc;
    dc.binaryType = 'arraybuffer';
    dc.bufferedAmountLowThreshold = DRIVE_CONSTANTS.DEFAULT_HIGH_WATER_BYTES / 2;

    dc.onbufferedamountlow = () => {
      this.writableResolve?.();
      this.writableResolve = null;
    };

    dc.onopen = () => {
      this.openResolve?.(true);
      this.openResolve = null;
    };

    dc.onclose = () => {
      this.openResolve?.(false);
      this.openResolve = null;
      this.writableResolve?.();
      this.writableResolve = null;
      this.closeHandler?.();
      this.pushFrame(null);
    };

    dc.onmessage = async (ev) => {
      let bytes: Uint8Array;
      if (ev.data instanceof ArrayBuffer) {
        bytes = new Uint8Array(ev.data);
      } else if (ev.data instanceof Blob) {
        bytes = new Uint8Array(await ev.data.arrayBuffer());
      } else {
        return;
      }
      const frame = decodeDriveFrame(bytes);
      if (frame) this.pushFrame(frame);
    };

    if (dc.readyState === 'open') {
      this.openResolve?.(true);
      this.openResolve = null;
    }
  }

  setChunkAckHandler(handler: ((chunkIndex: number) => void) | null) {
    this.chunkAckHandler = handler;
  }

  setCloseHandler(handler: (() => void) | null) {
    this.closeHandler = handler;
  }

  private pushFrame(frame: DriveFrame | null) {
    if (frame && frame.kind === 'chunk_ack' && frame.transferId === this.transferId && this.chunkAckHandler) {
      this.chunkAckHandler(frame.chunkIndex);
      return;
    }
    const waiter = this.frameWaiters.shift();
    if (waiter) {
      waiter(frame);
    } else if (frame !== null) {
      this.frameQueue.push(frame);
    }
  }

  async startOffer(timeoutMs = 11_000): Promise<boolean> {
    const dc = this.pc.createDataChannel('altersend-drive', { ordered: true });
    this.attachDataChannel(dc);
    const offer = await this.pc.createOffer();
    await this.pc.setLocalDescription(offer);
    this.sendSignaling('rtc:sdp-offer', this.targetDeviceId, this.transferId, {
      sdp: offer.sdp || '',
      type: 'offer',
    });
    return Promise.race([
      this.openPromise,
      new Promise<boolean>((r) => setTimeout(() => r(false), timeoutMs)),
    ]);
  }

  async handleRemoteOffer(sdp: string): Promise<void> {
    await this.pc.setRemoteDescription({ type: 'offer', sdp });
    this.remoteDescSet = true;
    await this.drainIce();
    const answer = await this.pc.createAnswer();
    await this.pc.setLocalDescription(answer);
    this.sendSignaling('rtc:sdp-answer', this.targetDeviceId, this.transferId, {
      sdp: answer.sdp || '',
      type: 'answer',
    });
  }

  async handleRemoteAnswer(sdp: string): Promise<void> {
    await this.pc.setRemoteDescription({ type: 'answer', sdp });
    this.remoteDescSet = true;
    await this.drainIce();
  }

  async addRemoteIce(candidate: RTCIceCandidateInit): Promise<void> {
    if (this.closed || !candidate.candidate) return;
    if (this.remoteDescSet) {
      await this.pc.addIceCandidate(candidate).catch(() => {});
    } else {
      this.pendingIce.push(candidate);
    }
  }

  private async drainIce() {
    const items = this.pendingIce.splice(0);
    for (const c of items) {
      await this.pc.addIceCandidate(c).catch(() => {});
    }
  }

  awaitOpen(timeoutMs = 12_000): Promise<boolean> {
    return Promise.race([
      this.openPromise,
      new Promise<boolean>((r) => setTimeout(() => r(false), timeoutMs)),
    ]);
  }

  async sendFrame(frame: DriveFrame): Promise<boolean> {
    if (this.closed || !this.dc || this.dc.readyState !== 'open') return false;
    if (this.dc.bufferedAmount > DRIVE_CONSTANTS.DEFAULT_HIGH_WATER_BYTES) {
      await Promise.race([
        new Promise<void>((res) => {
          this.writableResolve = res;
        }),
        new Promise<void>((res) => setTimeout(res, 5000)),
      ]);
    }
    if (this.closed || !this.dc || this.dc.readyState !== 'open') return false;
    const raw = encodeDriveFrame(frame);
    const copy = new ArrayBuffer(raw.byteLength);
    new Uint8Array(copy).set(raw);
    this.dc.send(copy);
    return true;
  }

  receiveFrame(timeoutMs = DRIVE_CONSTANTS.PEER_SILENCE_TIMEOUT_MS): Promise<DriveFrame | null> {
    if (this.frameQueue.length > 0) {
      return Promise.resolve(this.frameQueue.shift() || null);
    }
    if (this.closed) return Promise.resolve(null);
    return new Promise((resolve) => {
      const timer = setTimeout(() => {
        const idx = this.frameWaiters.indexOf(wrapped);
        if (idx >= 0) this.frameWaiters.splice(idx, 1);
        resolve(null);
      }, timeoutMs);
      const wrapped = (f: DriveFrame | null) => {
        clearTimeout(timer);
        resolve(f);
      };
      this.frameWaiters.push(wrapped);
    });
  }

  close() {
    if (this.closed) return;
    this.closed = true;
    this.closeHandler?.();
    try {
      this.dc?.close();
    } catch {
      // ignore
    }
    try {
      this.pc.close();
    } catch {
      // ignore
    }
    while (this.frameWaiters.length) {
      const w = this.frameWaiters.shift();
      w?.(null);
    }
  }
}

export async function sendFileOverWebRtc(opts: {
  session: DriveFrameTransport;
  transferId: string;
  file: File | Blob & { name?: string };
  sha256Expected: string;
  isPaused: () => boolean;
  isCancelled: () => boolean;
  callbacks: TransferProgressCallbacks;
}): Promise<{ ok: boolean; cancelled?: boolean; sha256Verified: boolean; path: TransferPath; error?: string }> {
  const { session, transferId, file, sha256Expected, isPaused, isCancelled, callbacks } = opts;
  const fileName = 'name' in file && typeof file.name === 'string' && file.name ? file.name : 'file';
  const chunkSize = selectChunkSize(file.size);
  const totalChunks = file.size > 0 ? Math.ceil(file.size / chunkSize) : 0;

  const started = await session.sendFrame({
    kind: 'start',
    transferId,
    fileName,
    fileSize: file.size,
    chunkSize,
    sha256Expected,
  });
  if (!started) return { ok: false, sha256Verified: false, path: session.selectedPath, error: 'Failed to send start header' };

  const needFrame = await session.receiveFrame(15_000);
  if (!needFrame) return { ok: false, sha256Verified: false, path: session.selectedPath, error: 'Receiver did not acknowledge start' };
  if (needFrame.kind === 'cancel') return { ok: false, cancelled: true, sha256Verified: false, path: session.selectedPath, error: needFrame.reason };

  const completedBitmap = needFrame.kind === 'need' ? needFrame.completedBitmap : new Uint8Array(0);
  const isChunkDone = (idx: number) => {
    const byteIdx = Math.floor(idx / 8);
    if (byteIdx >= completedBitmap.length) return false;
    return (completedBitmap[byteIdx] & (1 << (idx % 8))) !== 0;
  };

  let initialDoneBytes = 0;
  for (let i = 0; i < totalChunks; i++) {
    if (isChunkDone(i)) {
      const start = i * chunkSize;
      initialDoneBytes += Math.min(chunkSize, file.size - start);
    }
  }

  const win = new SlidingWindowController({
    totalBytes: file.size,
    totalChunks,
    initialCompletedBytes: initialDoneBytes,
  });

  let lastProgressEmitMs = 0;
  const emitProgress = (force = false) => {
    const reported = win.reportedBytes;
    const now = Date.now();
    if (force || now - lastProgressEmitMs >= 80 || reported >= file.size) {
      lastProgressEmitMs = now;
      callbacks.onProgress(reported, file.size, session.selectedPath);
    }
  };

  session.setChunkAckHandler?.((chunkIndex) => {
    win.onAck(chunkIndex);
    emitProgress(win.ackedBytes >= file.size);
  });
  session.setCloseHandler?.(() => {
    win.abort('Connection lost during transfer');
  });

  emitProgress(true);

  let lastPausedSent = false;
  try {
    for (let i = 0; i < totalChunks; i++) {
      if (isChunkDone(i)) continue;
      while (isPaused() && !isCancelled()) {
        if (!lastPausedSent) {
          lastPausedSent = true;
          callbacks.onStateChange('PAUSED');
          await session.sendFrame({ kind: 'pause', transferId, paused: true });
        }
        await new Promise((r) => setTimeout(r, 250));
      }
      if (lastPausedSent && !isCancelled()) {
        lastPausedSent = false;
        callbacks.onStateChange('TRANSFERRING');
        await session.sendFrame({ kind: 'pause', transferId, paused: false });
      }
      if (isCancelled()) {
        await session.sendFrame({ kind: 'cancel', transferId, reason: 'Cancelled by sender' });
        return { ok: false, cancelled: true, sha256Verified: false, path: session.selectedPath };
      }

      const chunkStart = i * chunkSize;
      const chunkEnd = Math.min(chunkStart + chunkSize, file.size);
      const chunkLen = chunkEnd - chunkStart;

      // Enforce 1 MiB / max un-ACKed chunk sliding window once peer has engaged flow control
      if (!win.canSend(chunkLen)) {
        const cancelWatcher = setInterval(() => {
          if (isCancelled()) win.abort('Cancelled by sender');
        }, 150);
        let slotOk = false;
        try {
          slotOk = await win.waitForSendSlot(chunkLen);
        } finally {
          clearInterval(cancelWatcher);
        }
        if (!slotOk) {
          if (isCancelled()) {
            await session.sendFrame({ kind: 'cancel', transferId, reason: 'Cancelled by sender' });
            return { ok: false, cancelled: true, sha256Verified: false, path: session.selectedPath };
          }
          return { ok: false, sha256Verified: false, path: session.selectedPath, error: 'Connection lost during transfer' };
        }
      }

      const chunkBytes = new Uint8Array(await file.slice(chunkStart, chunkEnd).arrayBuffer());

      const maxSlice = DRIVE_CONSTANTS.WEBRTC_MAX_SLICE_BYTES;
      for (let sub = 0; sub < chunkBytes.length; sub += maxSlice) {
        if (isCancelled()) {
          await session.sendFrame({ kind: 'cancel', transferId, reason: 'Cancelled by sender' });
          return { ok: false, cancelled: true, sha256Verified: false, path: session.selectedPath };
        }
        const slice = chunkBytes.subarray(sub, Math.min(sub + maxSlice, chunkBytes.length));
        const ok = await session.sendFrame({
          kind: 'chunk',
          transferId,
          index: i,
          subOffset: sub,
          chunkTotalLength: chunkBytes.length,
          data: slice,
        });
        if (!ok) {
          return { ok: false, sha256Verified: false, path: session.selectedPath, error: 'Connection lost during transfer' };
        }
        win.onSliceSent(slice.length);
        if (!win.hasPeerAck) emitProgress();
      }
      win.onChunkSent(i, chunkBytes.length);
      if (!win.hasPeerAck) emitProgress();
    }

    emitProgress(true);
    callbacks.onStateChange('VERIFYING');
    await session.sendFrame({ kind: 'complete', transferId });

    const deadline = Date.now() + 30_000;
    while (Date.now() < deadline) {
      if (isCancelled()) {
        return { ok: false, cancelled: true, sha256Verified: false, path: session.selectedPath };
      }
      const frame = await session.receiveFrame(Math.min(10_000, Math.max(100, deadline - Date.now())));
      if (!frame) continue;
      if (frame.kind === 'chunk_ack') {
        win.onAck(frame.chunkIndex);
        emitProgress(true);
        continue;
      }
      if (frame.kind === 'cancel') {
        return { ok: false, cancelled: true, sha256Verified: false, path: session.selectedPath, error: frame.reason };
      }
      if (frame.kind === 'ack') {
        callbacks.onProgress(file.size, file.size, session.selectedPath);
        return { ok: true, sha256Verified: frame.sha256Verified, path: session.selectedPath };
      }
    }
    return { ok: false, sha256Verified: false, path: session.selectedPath, error: 'Timed out waiting for receiver verification' };
  } finally {
    session.setChunkAckHandler?.(null);
    session.setCloseHandler?.(null);
  }
}

export async function receiveFileOverWebRtc(opts: {
  session: DriveFrameTransport;
  transferId: string;
  fileName: string;
  expectedSize: number;
  sha256Expected: string;
  autoVerifySha256: boolean;
  isCancelled: () => boolean;
  callbacks: TransferProgressCallbacks;
}): Promise<{ ok: boolean; cancelled?: boolean; sha256Verified: boolean; sha256Hex: string; savedPath?: string; path: TransferPath; error?: string }> {
  const { session, transferId, fileName, expectedSize, sha256Expected, autoVerifySha256, isCancelled, callbacks } = opts;
  const startFrame = await session.receiveFrame(20_000);
  if (!startFrame || startFrame.kind !== 'start') {
    return { ok: false, sha256Verified: false, sha256Hex: '', path: session.selectedPath, error: 'Did not receive file header' };
  }

  const totalBytes = startFrame.fileSize ?? expectedSize;
  const chunkSize = startFrame.chunkSize || selectChunkSize(totalBytes);
  const totalChunks = totalBytes > 0 ? Math.ceil(totalBytes / chunkSize) : 0;
  const bitmapBytes = new Uint8Array(Math.ceil(totalChunks / 8));

  const memoryChunks: BlobPart[] = [];

  await session.sendFrame({ kind: 'need', transferId, completedBitmap: bitmapBytes });

  const hasher = await createSHA256();
  hasher.init();

  let receivedBytes = 0;
  let lastProgressEmitMs = 0;
  const emitProgress = (force = false) => {
    const now = Date.now();
    if (force || now - lastProgressEmitMs >= 80 || receivedBytes >= totalBytes) {
      lastProgressEmitMs = now;
      callbacks.onProgress(receivedBytes, totalBytes, session.selectedPath);
    }
  };
  let currentChunkIndex = -1;
  let currentChunkBuf: Uint8Array | null = null;
  let currentChunkFilled = 0;
  let chunksSinceAck = 0;
  let bytesSinceAck = 0;
  let completedChunks = 0;

  const flushChunk = async (chunkIndex: number, buf: Uint8Array) => {
    hasher.update(buf);
    memoryChunks.push(buf as unknown as BlobPart);
    chunksSinceAck += 1;
    bytesSinceAck += buf.length;
    completedChunks += 1;
    const isFinalChunk = totalChunks > 0 && (chunkIndex >= totalChunks - 1 || completedChunks >= totalChunks);
    if (
      chunksSinceAck >= FLOW_CONTROL.ACK_INTERVAL_CHUNKS ||
      bytesSinceAck >= FLOW_CONTROL.ACK_INTERVAL_BYTES ||
      isFinalChunk
    ) {
      chunksSinceAck = 0;
      bytesSinceAck = 0;
      await session.sendFrame({
        kind: 'chunk_ack',
        transferId,
        chunkIndex,
      });
    }
  };

  while (true) {
    if (isCancelled()) {
      await session.sendFrame({ kind: 'cancel', transferId, reason: 'Cancelled by receiver' });
      return { ok: false, cancelled: true, sha256Verified: false, sha256Hex: '', path: session.selectedPath };
    }

    const frame = await session.receiveFrame(DRIVE_CONSTANTS.PEER_SILENCE_TIMEOUT_MS);
    if (!frame) {
      return { ok: false, sha256Verified: false, sha256Hex: '', path: session.selectedPath, error: 'Peer timed out' };
    }

    if (frame.kind === 'pause') {
      callbacks.onStateChange(frame.paused ? 'PAUSED' : 'TRANSFERRING');
      continue;
    }
    if (frame.kind === 'cancel') {
      return { ok: false, cancelled: true, sha256Verified: false, sha256Hex: '', path: session.selectedPath, error: frame.reason };
    }
    if (frame.kind === 'chunk') {
      if (currentChunkIndex !== frame.index || !currentChunkBuf) {
        if (currentChunkBuf && currentChunkFilled > 0) {
          await flushChunk(currentChunkIndex, currentChunkBuf.subarray(0, currentChunkFilled));
        }
        currentChunkIndex = frame.index;
        currentChunkBuf = new Uint8Array(frame.chunkTotalLength);
        currentChunkFilled = 0;
      }
      currentChunkBuf.set(frame.data, frame.subOffset);
      currentChunkFilled = Math.max(currentChunkFilled, frame.subOffset + frame.data.length);
      receivedBytes += frame.data.length;
      emitProgress();
      if (currentChunkFilled >= frame.chunkTotalLength) {
        await flushChunk(frame.index, currentChunkBuf);
        currentChunkBuf = null;
        currentChunkFilled = 0;
      }
      continue;
    }
    if (frame.kind === 'complete') {
      if (currentChunkBuf && currentChunkFilled > 0) {
        await flushChunk(currentChunkIndex, currentChunkBuf.subarray(0, currentChunkFilled));
        currentChunkBuf = null;
      }
      break;
    }
  }

  emitProgress(true);
  callbacks.onStateChange('VERIFYING');
  const expectedClean = (startFrame.sha256Expected || sha256Expected || '').trim().toLowerCase();

  const sha256Hex = `sha256:${hasher.digest('hex')}`;
  const verified = !autoVerifySha256 || !expectedClean.startsWith('sha256:') || sha256Hex === expectedClean;

  if (typeof document !== 'undefined' && typeof URL?.createObjectURL === 'function') {
    const blob = new Blob(memoryChunks);
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = fileName;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 10_000);
  }

  await session.sendFrame({
    kind: 'ack',
    transferId,
    sha256Verified: verified,
    savedTo: `Downloads/${fileName}`,
  });

  return {
    ok: verified,
    sha256Verified: verified,
    sha256Hex,
    savedPath: `Downloads/${fileName}`,
    path: session.selectedPath,
    error: verified ? undefined : 'SHA-256 verification failed',
  };
}

export async function sendFileOverWsRelay(opts: {
  transferId: string;
  targetDeviceId: string;
  file: File | (Blob & { name?: string });
  sendSignaling: SendSignalingFn;
  registerAckHandler: (
    transferId: string,
    onAck: (chunkIndex: number, totalBytesAcked?: number) => void,
  ) => () => void;
  getBufferedAmount?: () => number;
  encryptChunk?: (plain: Uint8Array) => Promise<{ cipherB64: string; ivB64: string; e2eeAlg: string } | null>;
  isPaused: () => boolean;
  isCancelled: () => boolean;
  callbacks: TransferProgressCallbacks;
}): Promise<{ ok: boolean; cancelled?: boolean; error?: string }> {
  const {
    transferId,
    targetDeviceId,
    file,
    sendSignaling,
    registerAckHandler,
    getBufferedAmount,
    encryptChunk,
    isPaused,
    isCancelled,
    callbacks,
  } = opts;
  const fileName = 'name' in file && typeof file.name === 'string' && file.name ? file.name : 'file';
  const chunkBytesSize = 64 * 1024; // <= 88 KiB base64 JSON frame
  const totalChunks = Math.max(1, Math.ceil(file.size / chunkBytesSize));
  const win = new SlidingWindowController({ totalBytes: file.size, totalChunks });

  let lastUiUpdateMs = 0;
  const emitProgress = (force = false) => {
    const reported = win.reportedBytes;
    const now = Date.now();
    if (force || now - lastUiUpdateMs >= 80 || reported >= file.size) {
      lastUiUpdateMs = now;
      callbacks.onProgress(reported, file.size, 'TURN_RELAY');
    }
  };

  let drainResolve: (() => void) | null = null;
  const unregister = registerAckHandler(transferId, (chunkIndex, totalBytesAcked) => {
    win.onAck(chunkIndex, totalBytesAcked);
    emitProgress(win.ackedBytes >= file.size);
    if (win.inFlightChunks === 0 && drainResolve) {
      drainResolve();
      drainResolve = null;
    }
  });

  try {
    for (let i = 0; i < totalChunks; i++) {
      while (isPaused() && !isCancelled()) {
        callbacks.onStateChange('PAUSED');
        await new Promise((r) => setTimeout(r, 250));
      }
      if (isCancelled()) {
        sendSignaling('transfer:cancel', targetDeviceId, transferId, { reason: 'Cancelled by sender' });
        return { ok: false, cancelled: true };
      }

      const start = i * chunkBytesSize;
      const end = Math.min(start + chunkBytesSize, file.size);
      const chunkLen = end - start;

      // Enforce sliding window once peer ACKs arrive; legacy peer falls back to WS buffer check
      if (!win.canSend(chunkLen)) {
        const cancelWatcher = setInterval(() => {
          if (isCancelled()) win.abort('Cancelled by sender');
        }, 150);
        let slotOk = false;
        try {
          slotOk = await win.waitForSendSlot(chunkLen);
        } finally {
          clearInterval(cancelWatcher);
        }
        if (!slotOk) {
          sendSignaling('transfer:cancel', targetDeviceId, transferId, { reason: 'Cancelled by sender' });
          return { ok: false, cancelled: true };
        }
      } else if (!win.hasPeerAck && getBufferedAmount) {
        let waits = 0;
        while (getBufferedAmount() > 256 * 1024 && waits < 200 && !isCancelled()) {
          await new Promise((r) => setTimeout(r, 25));
          waits += 1;
        }
      }

      callbacks.onStateChange('TRANSFERRING');
      const buf = new Uint8Array(await file.slice(start, end).arrayBuffer());
      const encrypted = encryptChunk ? await encryptChunk(buf).catch(() => null) : null;
      const chunkPayload = encrypted
        ? {
            index: i,
            offset: start,
            totalChunks,
            cipherB64: encrypted.cipherB64,
            ivB64: encrypted.ivB64,
            e2eeAlg: encrypted.e2eeAlg,
            fileName,
            fileSizeBytes: file.size,
          }
        : {
            index: i,
            offset: start,
            totalChunks,
            dataB64: bytesToBase64Export(buf),
            fileName,
            fileSizeBytes: file.size,
          };
      const ok = sendSignaling('transfer:chunk', targetDeviceId, transferId, chunkPayload);
      if (!ok) return { ok: false, error: 'WebSocket disconnected during relay transfer' };

      win.onSliceSent(buf.length);
      win.onChunkSent(i, buf.length);
      if (!win.hasPeerAck) {
        emitProgress();
      }
    }

    // If peer supports chunk ACKs, briefly await the final chunk ACK so progress hits 100% cleanly
    if (win.hasPeerAck && win.inFlightChunks > 0) {
      await Promise.race([
        new Promise<void>((resolve) => {
          drainResolve = resolve;
        }),
        new Promise<void>((resolve) => setTimeout(resolve, 10_000)),
      ]);
      drainResolve = null;
    }

    emitProgress(true);
    return { ok: true };
  } finally {
    unregister();
  }
}

export { base64ToBytes };
