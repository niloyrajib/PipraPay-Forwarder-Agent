const STORAGE_KEY = 'forwarder_agent_prefs_v1';

/** Sender IDs PipraPay 3.0.0 whitelists. Refreshed from the server after connecting. */
export const DEFAULT_SENDERS: string[] = [
  'bkash',
  'nagad',
  '16216',
  'upay',
  'tap.',
  'ibbl .',
  '01847-348685',
  '16259',
  'pathaopay',
  'telecash',
  '09638-900800',
  'ebl plc',
];

/** Local companion senders always allowed even when server returns default list. */
export const LOCAL_ALLOWED_SENDERS: string[] = ['ebl plc'];

interface PrefsData {
  base_url: string;
  token: string;
  device_name: string;
  auto_forward: boolean;
  auth_failed: boolean;
  last_inbox_date: number;
  connected_at: number;
  senders?: string[];
  account_name: string;
  account_email: string;
}

function read(): PrefsData {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<PrefsData>;
      return {
        base_url: parsed.base_url ?? '',
        token: parsed.token ?? '',
        device_name: parsed.device_name ?? '',
        auto_forward: parsed.auto_forward ?? true,
        auth_failed: parsed.auth_failed ?? false,
        last_inbox_date: parsed.last_inbox_date ?? Date.now(),
        connected_at: parsed.connected_at ?? 0,
        senders: Array.isArray(parsed.senders) ? parsed.senders : undefined,
        account_name: parsed.account_name ?? '',
        account_email: parsed.account_email ?? '',
      };
    }
  } catch {
    // ignore storage errors
  }
  return {
    base_url: '',
    token: '',
    device_name: '',
    auto_forward: true,
    auth_failed: false,
    last_inbox_date: Date.now(),
    connected_at: 0,
    account_name: '',
    account_email: '',
  };
}

function write(next: PrefsData): void {
  localStorage.setItem(STORAGE_KEY, JSON.stringify(next));
}

export type SyncMode = 'auto' | 'manual';

export const Prefs = {
  connected(): boolean {
    const d = read();
    return Boolean(d.token && d.base_url);
  },

  baseUrl(): string {
    return read().base_url;
  },

  token(): string {
    return read().token;
  },

  deviceName(): string {
    return read().device_name;
  },

  saveConnection(baseUrl: string, token: string, deviceName: string): void {
    const d = read();
    write({
      ...d,
      base_url: baseUrl,
      token,
      device_name: deviceName,
      auth_failed: false,
      last_inbox_date: Date.now(),
      connected_at: Date.now(),
      senders: undefined,
      account_name: '',
      account_email: '',
    });
  },

  clearConnection(): void {
    const d = read();
    write({
      ...d,
      base_url: '',
      token: '',
      device_name: '',
      auth_failed: false,
      last_inbox_date: Date.now(),
      connected_at: 0,
      senders: undefined,
      account_name: '',
      account_email: '',
    });
  },

  autoForward(): boolean {
    return read().auto_forward;
  },

  setAutoForward(v: boolean): void {
    const d = read();
    write({ ...d, auto_forward: v });
  },

  syncMode(): SyncMode {
    return read().auto_forward ? 'auto' : 'manual';
  },

  setSyncMode(mode: SyncMode): void {
    Prefs.setAutoForward(mode === 'auto');
  },

  authFailed(): boolean {
    return read().auth_failed;
  },

  setAuthFailed(v: boolean): void {
    const d = read();
    write({ ...d, auth_failed: v });
  },

  accountName(): string {
    return read().account_name;
  },

  accountEmail(): string {
    return read().account_email;
  },

  setAccount(name: string, email: string): void {
    const d = read();
    write({ ...d, account_name: name, account_email: email });
  },

  setSenders(senders: string[]): void {
    const d = read();
    write({ ...d, senders });
  },

  sendersList(): string[] {
    const stored = read().senders;
    const raw = stored && stored.length > 0 ? stored : DEFAULT_SENDERS;
    const set = new Set<string>();
    for (const s of raw) {
      const n = Prefs.norm(s);
      if (n) set.add(n);
    }
    for (const s of LOCAL_ALLOWED_SENDERS) {
      const n = Prefs.norm(s);
      if (n) set.add(n);
    }
    if (set.size === 0) {
      for (const s of DEFAULT_SENDERS) {
        set.add(Prefs.norm(s));
      }
    }
    return Array.from(set);
  },

  /** The server compares senders lower-cased and trimmed, so we do the same. */
  norm(s: string | null | undefined): string {
    return (s ?? '').trim().toLowerCase();
  },

  isAllowedSender(address: string): boolean {
    return Prefs.sendersList().includes(Prefs.norm(address));
  },
};
