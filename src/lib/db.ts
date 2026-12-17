import { Prefs } from './prefs';

const STORAGE_KEY = 'forwarder_agent_outbox_v1';

export const OutboxStatus = {
  PENDING: 0,
  SENT: 1,
  REJECTED: 2,
  FAILED: 3,
} as const;

export type OutboxStatusCode = (typeof OutboxStatus)[keyof typeof OutboxStatus];

export interface OutboxRow {
  id: number;
  uid: string;
  sender: string;
  body: string;
  sim: number;
  ts: number;
  status: OutboxStatusCode;
  attempts: number;
  note: string;
  updated: number;
}

interface OutboxStore {
  nextId: number;
  rows: OutboxRow[];
}

function sha1Hex(input: string): string {
  const bytes = new TextEncoder().encode(input);
  const words: number[] = [];
  for (let i = 0; i < bytes.length; i += 4) {
    words.push(
      ((bytes[i] ?? 0) << 24) |
        ((bytes[i + 1] ?? 0) << 16) |
        ((bytes[i + 2] ?? 0) << 8) |
        (bytes[i + 3] ?? 0)
    );
  }
  const bitLen = bytes.length * 8;
  const wordIndex = bytes.length >> 2;
  words[wordIndex] = (words[wordIndex] ?? 0) | (0x80 << (24 - (bytes.length % 4) * 8));
  const paddedLen = (((bytes.length + 8) >> 6) + 1) * 16;
  while (words.length < paddedLen - 1) words.push(0);
  words[paddedLen - 2] = Math.floor(bitLen / 0x100000000);
  words[paddedLen - 1] = bitLen >>> 0;

  let h0 = 0x67452301;
  let h1 = 0xefcdab89;
  let h2 = 0x98badcfe;
  let h3 = 0x10325476;
  let h4 = 0xc3d2e1f0;

  const w = new Array<number>(80);
  const rotl = (n: number, s: number) => (n << s) | (n >>> (32 - s));

  for (let i = 0; i < words.length; i += 16) {
    for (let j = 0; j < 16; j++) w[j] = words[i + j] ?? 0;
    for (let j = 16; j < 80; j++) w[j] = rotl(w[j - 3] ^ w[j - 8] ^ w[j - 14] ^ w[j - 16], 1);

    let a = h0;
    let b = h1;
    let c = h2;
    let d = h3;
    let e = h4;

    for (let j = 0; j < 80; j++) {
      let f: number;
      let k: number;
      if (j < 20) {
        f = (b & c) | (~b & d);
        k = 0x5a827999;
      } else if (j < 40) {
        f = b ^ c ^ d;
        k = 0x6ed9eba1;
      } else if (j < 60) {
        f = (b & c) | (b & d) | (c & d);
        k = 0x8f1bbcdc;
      } else {
        f = b ^ c ^ d;
        k = 0xca62c1d6;
      }
      const temp = (rotl(a, 5) + f + e + k + w[j]) >>> 0;
      e = d;
      d = c;
      c = rotl(b, 30) >>> 0;
      b = a;
      a = temp;
    }

    h0 = (h0 + a) >>> 0;
    h1 = (h1 + b) >>> 0;
    h2 = (h2 + c) >>> 0;
    h3 = (h3 + d) >>> 0;
    h4 = (h4 + e) >>> 0;
  }

  return [h0, h1, h2, h3, h4].map((x) => x.toString(16).padStart(8, '0')).join('');
}

function readStore(): OutboxStore {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<OutboxStore>;
      if (Array.isArray(parsed.rows) && typeof parsed.nextId === 'number') {
        return { nextId: parsed.nextId, rows: parsed.rows };
      }
    }
  } catch {
    // ignore storage errors
  }
  return { nextId: 1, rows: [] };
}

function writeStore(store: OutboxStore): void {
  localStorage.setItem(STORAGE_KEY, JSON.stringify(store));
}

export const Db = {
  uid(sender: string, body: string): string {
    return `${Prefs.norm(sender)}|${sha1Hex(body ?? '')}`;
  },

  enqueue(sender: string, body: string, sim: number, ts: number): boolean {
    const store = readStore();
    const uid = Db.uid(sender, body);
    if (store.rows.some((r) => r.uid === uid)) {
      return false;
    }
    store.rows.push({
      id: store.nextId++,
      uid,
      sender,
      body,
      sim,
      ts,
      status: OutboxStatus.PENDING,
      attempts: 0,
      note: '',
      updated: Date.now(),
    });
    writeStore(store);
    return true;
  },

  pending(limit: number): OutboxRow[] {
    return readStore()
      .rows.filter((r) => r.status === OutboxStatus.PENDING)
      .sort((a, b) => a.ts - b.ts)
      .slice(0, limit);
  },

  recent(limit: number): OutboxRow[] {
    return readStore()
      .rows.slice()
      .sort((a, b) => b.updated - a.updated)
      .slice(0, limit);
  },

  mark(id: number, status: OutboxStatusCode, note: string): void {
    const store = readStore();
    const row = store.rows.find((r) => r.id === id);
    if (row) {
      row.status = status;
      row.note = note;
      row.updated = Date.now();
      writeStore(store);
    }
  },

  noteAttempt(id: number, note: string, maxAttempts: number): void {
    const store = readStore();
    const row = store.rows.find((r) => r.id === id);
    if (row) {
      row.attempts += 1;
      row.note = note;
      row.updated = Date.now();
      if (row.attempts >= maxAttempts && row.status === OutboxStatus.PENDING) {
        row.status = OutboxStatus.FAILED;
      }
      writeStore(store);
    }
  },

  count(status: OutboxStatusCode): number {
    return readStore().rows.filter((r) => r.status === status).length;
  },

  pendingCount(): number {
    return Db.count(OutboxStatus.PENDING);
  },

  retryFailed(): void {
    const store = readStore();
    let changed = false;
    for (const r of store.rows) {
      if (r.status === OutboxStatus.FAILED) {
        r.status = OutboxStatus.PENDING;
        r.attempts = 0;
        changed = true;
      }
    }
    if (changed) writeStore(store);
  },

  clear(): void {
    writeStore({ nextId: 1, rows: [] });
  },

  purgeOld(): void {
    const cutoff = Date.now() - 90 * 24 * 60 * 60 * 1000;
    const store = readStore();
    const nextRows = store.rows.filter(
      (r) => r.status === OutboxStatus.PENDING || r.updated >= cutoff
    );
    if (nextRows.length !== store.rows.length) {
      writeStore({ ...store, rows: nextRows });
    }
  },
};
