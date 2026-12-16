export const DRIVE_CONSTANTS = {
  PEER_SILENCE_TIMEOUT_MS: 60_000,
  DEFAULT_HIGH_WATER_BYTES: 4 * 1024 * 1024,
  WEBRTC_MAX_SLICE_BYTES: 32 * 1024,
  MAX_WIRE_FRAME_BYTES: 2 * 1024 * 1024,
};

export function selectChunkSize(fileSize: number): number {
  const KB = 1024;
  const MB = 1024 * KB;
  const GB = 1024 * MB;
  if (fileSize < 1 * MB) return 64 * KB;
  if (fileSize < 100 * MB) return 256 * KB;
  if (fileSize < 10 * GB) return 1 * MB;
  return 4 * MB;
}

export type DriveFrame =
  | {
      kind: 'start';
      transferId: string;
      fileName: string;
      fileSize: number;
      chunkSize: number;
      sha256Expected: string;
    }
  | {
      kind: 'need';
      transferId: string;
      completedBitmap: Uint8Array;
    }
  | {
      kind: 'chunk';
      transferId: string;
      index: number;
      subOffset: number;
      chunkTotalLength: number;
      data: Uint8Array;
    }
  | {
      kind: 'complete';
      transferId: string;
    }
  | {
      kind: 'ack';
      transferId: string;
      sha256Verified: boolean;
      savedTo: string;
    }
  | {
      kind: 'cancel';
      transferId: string;
      reason: string;
    }
  | {
      kind: 'pause';
      transferId: string;
      paused: boolean;
    }
  | {
      kind: 'chunk_ack';
      transferId: string;
      chunkIndex: number;
    };

const TYPE_START = 0x01;
const TYPE_NEED = 0x02;
const TYPE_CHUNK = 0x03;
const TYPE_COMPLETE = 0x04;
const TYPE_ACK = 0x05;
const TYPE_CANCEL = 0x06;
const TYPE_PAUSE = 0x07;
const TYPE_CHUNK_ACK = 0x08;

const encoder = new TextEncoder();
const decoder = new TextDecoder();

class ByteWriter {
  private buf: Uint8Array;
  private view: DataView;
  private pos = 0;

  constructor(initialSize = 512) {
    this.buf = new Uint8Array(initialSize);
    this.view = new DataView(this.buf.buffer);
  }

  private ensure(extra: number) {
    if (this.pos + extra <= this.buf.length) return;
    let nextLen = this.buf.length * 2;
    while (nextLen < this.pos + extra) nextLen *= 2;
    const next = new Uint8Array(nextLen);
    next.set(this.buf);
    this.buf = next;
    this.view = new DataView(this.buf.buffer);
  }

  writeByte(b: number) {
    this.ensure(1);
    this.view.setUint8(this.pos++, b & 0xff);
  }

  writeBoolean(val: boolean) {
    this.writeByte(val ? 1 : 0);
  }

  writeInt(val: number) {
    this.ensure(4);
    this.view.setInt32(this.pos, val, false);
    this.pos += 4;
  }

  writeLong(val: number) {
    this.ensure(8);
    this.view.setBigInt64(this.pos, BigInt(Math.trunc(val)), false);
    this.pos += 8;
  }

  writeBytes(bytes: Uint8Array) {
    this.ensure(bytes.length);
    this.buf.set(bytes, this.pos);
    this.pos += bytes.length;
  }

  writeStr(text: string) {
    const raw = encoder.encode(text);
    this.writeInt(raw.length);
    this.writeBytes(raw);
  }

  toUint8Array(): Uint8Array {
    return this.buf.slice(0, this.pos);
  }
}

class ByteReader {
  private view: DataView;
  private pos = 0;

  constructor(private bytes: Uint8Array) {
    this.view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  }

  readByte(): number {
    if (this.pos + 1 > this.bytes.length) throw new Error('EOF');
    return this.view.getUint8(this.pos++);
  }

  readBoolean(): boolean {
    return this.readByte() !== 0;
  }

  readInt(): number {
    if (this.pos + 4 > this.bytes.length) throw new Error('EOF');
    const v = this.view.getInt32(this.pos, false);
    this.pos += 4;
    return v;
  }

  readLong(): number {
    if (this.pos + 8 > this.bytes.length) throw new Error('EOF');
    const v = this.view.getBigInt64(this.pos, false);
    this.pos += 8;
    return Number(v);
  }

  readBytes(len: number): Uint8Array {
    if (len < 0 || len > DRIVE_CONSTANTS.MAX_WIRE_FRAME_BYTES || this.pos + len > this.bytes.length) {
      throw new Error(`Invalid byte length ${len}`);
    }
    const slice = this.bytes.slice(this.pos, this.pos + len);
    this.pos += len;
    return slice;
  }

  readStr(): string {
    const len = this.readInt();
    if (len < 0 || len > 65_536) throw new Error(`Invalid string length ${len}`);
    return decoder.decode(this.readBytes(len));
  }
}

export function encodeDriveFrame(frame: DriveFrame): Uint8Array {
  const w = new ByteWriter(frame.kind === 'chunk' ? frame.data.length + 128 : 256);
  switch (frame.kind) {
    case 'start':
      w.writeByte(TYPE_START);
      w.writeStr(frame.transferId);
      w.writeStr(frame.fileName);
      w.writeLong(frame.fileSize);
      w.writeInt(frame.chunkSize);
      w.writeStr(frame.sha256Expected);
      break;
    case 'need':
      w.writeByte(TYPE_NEED);
      w.writeStr(frame.transferId);
      w.writeInt(frame.completedBitmap.length);
      w.writeBytes(frame.completedBitmap);
      break;
    case 'chunk':
      w.writeByte(TYPE_CHUNK);
      w.writeStr(frame.transferId);
      w.writeInt(frame.index);
      w.writeInt(frame.subOffset);
      w.writeInt(frame.chunkTotalLength);
      w.writeInt(frame.data.length);
      w.writeBytes(frame.data);
      break;
    case 'complete':
      w.writeByte(TYPE_COMPLETE);
      w.writeStr(frame.transferId);
      break;
    case 'ack':
      w.writeByte(TYPE_ACK);
      w.writeStr(frame.transferId);
      w.writeBoolean(frame.sha256Verified);
      w.writeStr(frame.savedTo);
      break;
    case 'cancel':
      w.writeByte(TYPE_CANCEL);
      w.writeStr(frame.transferId);
      w.writeStr(frame.reason);
      break;
    case 'pause':
      w.writeByte(TYPE_PAUSE);
      w.writeStr(frame.transferId);
      w.writeBoolean(frame.paused);
      break;
    case 'chunk_ack':
      w.writeByte(TYPE_CHUNK_ACK);
      w.writeStr(frame.transferId);
      w.writeInt(frame.chunkIndex);
      break;
  }
  return w.toUint8Array();
}

export function decodeDriveFrame(bytes: Uint8Array): DriveFrame | null {
  if (!bytes.length) return null;
  try {
    const r = new ByteReader(bytes);
    const type = r.readByte();
    switch (type) {
      case TYPE_START:
        return {
          kind: 'start',
          transferId: r.readStr(),
          fileName: r.readStr(),
          fileSize: r.readLong(),
          chunkSize: r.readInt(),
          sha256Expected: r.readStr(),
        };
      case TYPE_NEED: {
        const transferId = r.readStr();
        const len = r.readInt();
        return {
          kind: 'need',
          transferId,
          completedBitmap: r.readBytes(len),
        };
      }
      case TYPE_CHUNK: {
        const transferId = r.readStr();
        const index = r.readInt();
        const subOffset = r.readInt();
        const chunkTotalLength = r.readInt();
        const len = r.readInt();
        return {
          kind: 'chunk',
          transferId,
          index,
          subOffset,
          chunkTotalLength,
          data: r.readBytes(len),
        };
      }
      case TYPE_COMPLETE:
        return { kind: 'complete', transferId: r.readStr() };
      case TYPE_ACK:
        return {
          kind: 'ack',
          transferId: r.readStr(),
          sha256Verified: r.readBoolean(),
          savedTo: r.readStr(),
        };
      case TYPE_CANCEL:
        return {
          kind: 'cancel',
          transferId: r.readStr(),
          reason: r.readStr(),
        };
      case TYPE_PAUSE:
        return {
          kind: 'pause',
          transferId: r.readStr(),
          paused: r.readBoolean(),
        };
      case TYPE_CHUNK_ACK:
        return {
          kind: 'chunk_ack',
          transferId: r.readStr(),
          chunkIndex: r.readInt(),
        };
      default:
        return null;
    }
  } catch {
    return null;
  }
}
