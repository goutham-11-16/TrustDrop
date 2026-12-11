import { createSHA256 } from 'hash-wasm';
import {
  DRIVE_CONSTANTS,
  DriveFrame,
  decodeDriveFrame,
  encodeDriveFrame,
  selectChunkSize,
} from './driveWireCodec';
import { bytesToBase64Export, base64ToBytes } from './crypto';
import { IceServerSpec, TransferPath } from '../types/trustdrop';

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

  private pushFrame(frame: DriveFrame | null) {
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
  session: WebRtcSession;
  transferId: string;
  file: File;
  sha256Expected: string;
  isPaused: () => boolean;
  isCancelled: () => boolean;
  callbacks: TransferProgressCallbacks;
}): Promise<{ ok: boolean; cancelled?: boolean; sha256Verified: boolean; path: TransferPath; error?: string }> {
  const { session, transferId, file, sha256Expected, isPaused, isCancelled, callbacks } = opts;
  const chunkSize = selectChunkSize(file.size);
  const totalChunks = file.size > 0 ? Math.ceil(file.size / chunkSize) : 0;

  const started = await session.sendFrame({
    kind: 'start',
    transferId,
    fileName: file.name,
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

  let sentBytes = 0;
  for (let i = 0; i < totalChunks; i++) {
    if (isChunkDone(i)) {
      const start = i * chunkSize;
      sentBytes += Math.min(chunkSize, file.size - start);
    }
  }
  callbacks.onProgress(sentBytes, file.size, session.selectedPath);

  let lastPausedSent = false;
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
      sentBytes += slice.length;
      callbacks.onProgress(sentBytes, file.size, session.selectedPath);
    }
  }

  callbacks.onStateChange('VERIFYING');
  await session.sendFrame({ kind: 'complete', transferId });

  const ack = await session.receiveFrame(30_000);
  if (!ack) {
    return { ok: false, sha256Verified: false, path: session.selectedPath, error: 'Timed out waiting for receiver verification' };
  }
  if (ack.kind === 'cancel') {
    return { ok: false, cancelled: true, sha256Verified: false, path: session.selectedPath, error: ack.reason };
  }
  if (ack.kind === 'ack') {
    return { ok: true, sha256Verified: ack.sha256Verified, path: session.selectedPath };
  }
  return { ok: false, sha256Verified: false, path: session.selectedPath, error: 'Unexpected completion frame' };
}

export async function receiveFileOverWebRtc(opts: {
  session: WebRtcSession;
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

  let writableStream: FileSystemWritableFileStream | null = null;
  const memoryChunks: BlobPart[] = [];

  if ('showSaveFilePicker' in window) {
    try {
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
      const handle = await (window as any).showSaveFilePicker({ suggestedName: fileName });
      writableStream = await handle.createWritable();
    } catch {
      writableStream = null;
    }
  }

  await session.sendFrame({ kind: 'need', transferId, completedBitmap: bitmapBytes });

  const hasher = await createSHA256();
  hasher.init();

  let receivedBytes = 0;
  let currentChunkIndex = -1;
  let currentChunkBuf: Uint8Array | null = null;
  let currentChunkFilled = 0;

  const flushChunk = async (buf: Uint8Array) => {
    hasher.update(buf);
    if (writableStream) {
      await writableStream.write(buf as unknown as BufferSource);
    } else {
      memoryChunks.push(buf as unknown as BlobPart);
    }
  };

  while (true) {
    if (isCancelled()) {
      await session.sendFrame({ kind: 'cancel', transferId, reason: 'Cancelled by receiver' });
      await writableStream?.abort().catch(() => {});
      return { ok: false, cancelled: true, sha256Verified: false, sha256Hex: '', path: session.selectedPath };
    }

    const frame = await session.receiveFrame(DRIVE_CONSTANTS.PEER_SILENCE_TIMEOUT_MS);
    if (!frame) {
      await writableStream?.abort().catch(() => {});
      return { ok: false, sha256Verified: false, sha256Hex: '', path: session.selectedPath, error: 'Peer timed out' };
    }

    if (frame.kind === 'pause') {
      callbacks.onStateChange(frame.paused ? 'PAUSED' : 'TRANSFERRING');
      continue;
    }
    if (frame.kind === 'cancel') {
      await writableStream?.abort().catch(() => {});
      return { ok: false, cancelled: true, sha256Verified: false, sha256Hex: '', path: session.selectedPath, error: frame.reason };
    }
    if (frame.kind === 'chunk') {
      if (currentChunkIndex !== frame.index || !currentChunkBuf) {
        if (currentChunkBuf && currentChunkFilled > 0) {
          await flushChunk(currentChunkBuf.subarray(0, currentChunkFilled));
        }
        currentChunkIndex = frame.index;
        currentChunkBuf = new Uint8Array(frame.chunkTotalLength);
        currentChunkFilled = 0;
      }
      currentChunkBuf.set(frame.data, frame.subOffset);
      currentChunkFilled = Math.max(currentChunkFilled, frame.subOffset + frame.data.length);
      receivedBytes += frame.data.length;
      callbacks.onProgress(receivedBytes, totalBytes, session.selectedPath);
      if (currentChunkFilled >= frame.chunkTotalLength) {
        await flushChunk(currentChunkBuf);
        currentChunkBuf = null;
        currentChunkFilled = 0;
      }
      continue;
    }
    if (frame.kind === 'complete') {
      if (currentChunkBuf && currentChunkFilled > 0) {
        await flushChunk(currentChunkBuf.subarray(0, currentChunkFilled));
        currentChunkBuf = null;
      }
      break;
    }
  }

  callbacks.onStateChange('VERIFYING');
  const expectedClean = (startFrame.sha256Expected || sha256Expected || '').trim().toLowerCase();

  const sha256Hex = `sha256:${hasher.digest('hex')}`;
  const verified = !autoVerifySha256 || !expectedClean.startsWith('sha256:') || sha256Hex === expectedClean;

  if (writableStream) {
    await writableStream.close();
  } else {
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
    savedTo: writableStream ? 'Saved file' : `Downloads/${fileName}`,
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
  file: File;
  sendSignaling: SendSignalingFn;
  waitForAck: (transferId: string, timeoutMs: number) => Promise<boolean>;
  isPaused: () => boolean;
  isCancelled: () => boolean;
  callbacks: TransferProgressCallbacks;
}): Promise<{ ok: boolean; cancelled?: boolean; error?: string }> {
  const { transferId, targetDeviceId, file, sendSignaling, waitForAck, isPaused, isCancelled, callbacks } = opts;
  const chunkBytesSize = 64 * 1024; // <= 115,000 chars base64
  const totalChunks = Math.max(1, Math.ceil(file.size / chunkBytesSize));
  let sent = 0;

  for (let i = 0; i < totalChunks; i++) {
    while (isPaused() && !isCancelled()) {
      callbacks.onStateChange('PAUSED');
      await new Promise((r) => setTimeout(r, 250));
    }
    if (isCancelled()) {
      sendSignaling('transfer:cancel', targetDeviceId, transferId, { reason: 'Cancelled by sender' });
      return { ok: false, cancelled: true };
    }
    callbacks.onStateChange('TRANSFERRING');
    const start = i * chunkBytesSize;
    const end = Math.min(start + chunkBytesSize, file.size);
    const buf = new Uint8Array(await file.slice(start, end).arrayBuffer());
    const dataB64 = bytesToBase64Export(buf);
    const ok = sendSignaling('transfer:chunk', targetDeviceId, transferId, {
      index: i,
      totalChunks,
      dataB64,
    });
    if (!ok) return { ok: false, error: 'WebSocket disconnected during relay transfer' };
    sent += buf.length;
    callbacks.onProgress(sent, file.size, 'TURN_RELAY');
    if (i % 4 === 3 || i === totalChunks - 1) {
      await waitForAck(transferId, 10_000).catch(() => false);
    }
  }
  return { ok: true };
}

export { base64ToBytes };
