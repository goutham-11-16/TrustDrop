export const FLOW_CONTROL = {
  MAX_IN_FLIGHT_BYTES: 1024 * 1024, // 1 MiB sliding window cap
  MAX_IN_FLIGHT_CHUNKS: 12, // 8-16 un-ACKed chunks max
  ACK_INTERVAL_CHUNKS: 4,
  ACK_INTERVAL_BYTES: 256 * 1024, // 256 KB
};

export interface SlidingWindowOptions {
  totalBytes: number;
  totalChunks: number;
  initialCompletedBytes?: number;
  maxInFlightBytes?: number;
  maxInFlightChunks?: number;
}

/**
 * Coordinates end-to-end sliding-window flow control between sender and receiver.
 *
 * Before a peer sends its first chunk ACK (e.g., legacy Android/Desktop peers),
 * sending proceeds without chunk-window stalls (relying on transport backpressure)
 * and reportedBytes reflects locally transmitted bytes. Once the first peer ACK
 * arrives, both MAX_IN_FLIGHT_BYTES (1 MiB) and MAX_IN_FLIGHT_CHUNKS (12) are
 * enforced and reportedBytes tracks ACKed bytes so sender and receiver match.
 */
export class SlidingWindowController {
  public readonly totalBytes: number;
  public readonly totalChunks: number;
  public readonly maxInFlightBytes: number;
  public readonly maxInFlightChunks: number;

  private _hasPeerAck = false;
  private _ackedBytes: number;
  private _sentBytes: number;
  private _inFlightBytes = 0;
  private unackedChunks = new Map<number, number>();
  private abortedReason: string | null = null;
  private waiters: Array<{ nextChunkBytes: number; resolve: (ok: boolean) => void }> = [];

  constructor(opts: SlidingWindowOptions) {
    this.totalBytes = Math.max(0, opts.totalBytes);
    this.totalChunks = Math.max(0, opts.totalChunks);
    this.maxInFlightBytes = opts.maxInFlightBytes ?? FLOW_CONTROL.MAX_IN_FLIGHT_BYTES;
    this.maxInFlightChunks = opts.maxInFlightChunks ?? FLOW_CONTROL.MAX_IN_FLIGHT_CHUNKS;
    const initial = Math.max(0, Math.min(this.totalBytes, opts.initialCompletedBytes ?? 0));
    this._ackedBytes = initial;
    this._sentBytes = initial;
  }

  get hasPeerAck(): boolean {
    return this._hasPeerAck;
  }

  get ackedBytes(): number {
    return this._ackedBytes;
  }

  get sentBytes(): number {
    return this._sentBytes;
  }

  get reportedBytes(): number {
    return this._hasPeerAck ? this._ackedBytes : this._sentBytes;
  }

  get inFlightBytes(): number {
    return this._inFlightBytes;
  }

  get inFlightChunks(): number {
    return this.unackedChunks.size;
  }

  canSend(nextChunkBytes: number): boolean {
    if (this.abortedReason !== null) return false;
    if (!this._hasPeerAck) return true;
    const chunks = this.unackedChunks.size;
    if (chunks >= this.maxInFlightChunks) return false;
    // Always allow 1 chunk in-flight so oversized chunk tiers (e.g. 4 MiB) cannot deadlock.
    if (chunks === 0) return true;
    return this._inFlightBytes + nextChunkBytes <= this.maxInFlightBytes;
  }

  waitForSendSlot(nextChunkBytes: number): Promise<boolean> {
    if (this.abortedReason !== null) return Promise.resolve(false);
    if (this.canSend(nextChunkBytes)) return Promise.resolve(true);
    return new Promise((resolve) => {
      this.waiters.push({ nextChunkBytes, resolve });
    });
  }

  onSliceSent(sliceLen: number): void {
    this._sentBytes = Math.min(this.totalBytes, this._sentBytes + Math.max(0, sliceLen));
  }

  onChunkSent(chunkIndex: number, chunkBytes: number): void {
    const cleanLen = Math.max(0, chunkBytes);
    if (!this.unackedChunks.has(chunkIndex)) {
      this.unackedChunks.set(chunkIndex, cleanLen);
      this._inFlightBytes += cleanLen;
    }
  }

  onAck(chunkIndex: number, explicitBytesAcked?: number): number {
    this._hasPeerAck = true;
    if (chunkIndex >= 0) {
      for (const [idx, len] of Array.from(this.unackedChunks.entries())) {
        if (idx <= chunkIndex) {
          this.unackedChunks.delete(idx);
          this._inFlightBytes = Math.max(0, this._inFlightBytes - len);
          this._ackedBytes = Math.min(this.totalBytes, this._ackedBytes + len);
        }
      }
    }
    if (
      typeof explicitBytesAcked === 'number' &&
      Number.isFinite(explicitBytesAcked) &&
      explicitBytesAcked > this._ackedBytes
    ) {
      this._ackedBytes = Math.min(this.totalBytes, explicitBytesAcked);
    }
    this.flushWaiters();
    return this._ackedBytes;
  }

  abort(reason = 'Aborted'): void {
    if (this.abortedReason !== null) return;
    this.abortedReason = reason;
    const pending = this.waiters.splice(0);
    for (const w of pending) {
      w.resolve(false);
    }
  }

  private flushWaiters(): void {
    if (this.waiters.length === 0) return;
    const remaining: typeof this.waiters = [];
    for (const w of this.waiters) {
      if (this.abortedReason !== null) {
        w.resolve(false);
      } else if (this.canSend(w.nextChunkBytes)) {
        w.resolve(true);
      } else {
        remaining.push(w);
      }
    }
    this.waiters = remaining;
  }
}
