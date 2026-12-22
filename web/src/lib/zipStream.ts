// Zero-compression (STORE) streaming ZIP builder for instant folder transfers without CPU overhead.

const CRC32_TABLE = (() => {
  const tbl = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let c = i;
    for (let k = 0; k < 8; k++) {
      c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    }
    tbl[i] = c >>> 0;
  }
  return tbl;
})();

function crc32(bytes: Uint8Array): number {
  let c = 0xffffffff;
  for (let i = 0; i < bytes.length; i++) {
    c = CRC32_TABLE[(c ^ bytes[i]) & 0xff] ^ (c >>> 8);
  }
  return (c ^ 0xffffffff) >>> 0;
}

export interface FolderZipEntry {
  path: string;
  file: File;
}

export async function buildStoreZipFile(entries: FolderZipEntry[], archiveName: string): Promise<File> {
  const encoder = new TextEncoder();
  const parts: BlobPart[] = [];
  const centralRecords: Uint8Array[] = [];
  let offset = 0;

  for (const entry of entries) {
    const cleanPath = entry.path.replace(/^\/+/, '');
    const nameBytes = encoder.encode(cleanPath);
    const data = new Uint8Array(await entry.file.arrayBuffer());
    const crc = crc32(data);
    const size = data.length;

    const localHeader = new Uint8Array(30 + nameBytes.length);
    const lv = new DataView(localHeader.buffer);
    lv.setUint32(0, 0x04034b50, true);
    lv.setUint16(4, 20, true);
    lv.setUint16(6, 0x0800, true); // UTF-8
    lv.setUint16(8, 0, true); // STORE
    lv.setUint16(10, 0, true);
    lv.setUint16(12, 0, true);
    lv.setUint32(14, crc, true);
    lv.setUint32(18, size, true);
    lv.setUint32(22, size, true);
    lv.setUint16(26, nameBytes.length, true);
    lv.setUint16(28, 0, true);
    localHeader.set(nameBytes, 30);

    parts.push(localHeader as unknown as BlobPart, data as unknown as BlobPart);

    const central = new Uint8Array(46 + nameBytes.length);
    const cv = new DataView(central.buffer);
    cv.setUint32(0, 0x02014b50, true);
    cv.setUint16(4, 20, true);
    cv.setUint16(6, 20, true);
    cv.setUint16(8, 0x0800, true);
    cv.setUint16(10, 0, true);
    cv.setUint16(12, 0, true);
    cv.setUint16(14, 0, true);
    cv.setUint32(16, crc, true);
    cv.setUint32(20, size, true);
    cv.setUint32(24, size, true);
    cv.setUint16(28, nameBytes.length, true);
    cv.setUint16(30, 0, true);
    cv.setUint16(32, 0, true);
    cv.setUint16(34, 0, true);
    cv.setUint16(36, 0, true);
    cv.setUint32(38, 0, true);
    cv.setUint32(42, offset, true);
    central.set(nameBytes, 46);

    centralRecords.push(central);
    offset += localHeader.length + size;
  }

  let cdSize = 0;
  for (const c of centralRecords) {
    parts.push(c as unknown as BlobPart);
    cdSize += c.length;
  }

  const eocd = new Uint8Array(22);
  const ev = new DataView(eocd.buffer);
  ev.setUint32(0, 0x06054b50, true);
  ev.setUint16(4, 0, true);
  ev.setUint16(6, 0, true);
  ev.setUint16(8, centralRecords.length, true);
  ev.setUint16(10, centralRecords.length, true);
  ev.setUint32(12, cdSize, true);
  ev.setUint32(16, offset, true);
  ev.setUint16(20, 0, true);
  parts.push(eocd as unknown as BlobPart);

  const safeName = archiveName.endsWith('.zip') ? archiveName : `${archiveName}.zip`;
  return new File(parts, safeName, { type: 'application/zip' });
}

interface WebKitEntryLike {
  isFile: boolean;
  isDirectory: boolean;
  name: string;
  fullPath: string;
  file?: (cb: (f: File) => void) => void;
  createReader?: () => { readEntries: (cb: (entries: WebKitEntryLike[]) => void) => void };
}

async function readEntryFiles(entry: WebKitEntryLike, prefix = ''): Promise<FolderZipEntry[]> {
  if (entry.isFile && entry.file) {
    const f = await new Promise<File>((resolve) => entry.file!(resolve));
    const rel = prefix ? `${prefix}/${entry.name}` : entry.name;
    return [{ path: rel, file: f }];
  }
  if (entry.isDirectory && entry.createReader) {
    const reader = entry.createReader();
    const allEntries: WebKitEntryLike[] = [];
    while (true) {
      const batch = await new Promise<WebKitEntryLike[]>((resolve) => reader.readEntries(resolve));
      if (!batch.length) break;
      allEntries.push(...batch);
    }
    const nextPrefix = prefix ? `${prefix}/${entry.name}` : entry.name;
    const nested = await Promise.all(allEntries.map((child) => readEntryFiles(child, nextPrefix)));
    return nested.flat();
  }
  return [];
}

export async function extractDroppedFilesOrFolders(dt: DataTransfer): Promise<File[]> {
  const items = Array.from(dt.items || []);
  const results: File[] = [];
  for (const item of items) {
    const getEntry = (item as unknown as { webkitGetAsEntry?: () => WebKitEntryLike | null }).webkitGetAsEntry;
    const entry = getEntry ? getEntry.call(item) : null;
    if (entry && entry.isDirectory) {
      const entries = await readEntryFiles(entry);
      if (entries.length > 0) {
        results.push(await buildStoreZipFile(entries, entry.name || 'folder'));
      }
    } else if (item.kind === 'file') {
      const f = item.getAsFile();
      if (f) results.push(f);
    }
  }
  if (results.length > 0) return results;
  return Array.from(dt.files || []);
}
