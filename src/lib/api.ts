export type Outcome = 'OK' | 'DUPLICATE' | 'REJECTED' | 'AUTH_FAILED' | 'RETRY';

export interface SendResult {
  outcome: Outcome;
  message: string;
}

export interface AccountInfo {
  fullname?: string;
  email?: string;
  stored_count?: number;
  used_count?: number;
  error_count?: number;
}

export class ApiException extends Error {
  title: string;
  constructor(title: string, message: string) {
    super(message);
    this.title = title;
  }
}

export class BadReplyException extends Error {}

export class NetworkException extends Error {}

export function normalizeBase(input: string): string {
  let s = (input ?? '').trim();
  if (!s) return '';
  if (!s.toLowerCase().startsWith('http://') && !s.toLowerCase().startsWith('https://')) {
    s = 'https://' + s;
  }
  while (s.endsWith('/')) s = s.slice(0, -1);
  return s;
}

interface CompanionPayload {
  status?: string;
  token?: string;
  title?: string;
  message?: string;
  senders?: unknown[];
  fullname?: string;
  email?: string;
  stored_count?: number;
  used_count?: number;
  error_count?: number;
}

async function post(
  base: string,
  form: Record<string, string>,
  timeoutMs = 30000
): Promise<CompanionPayload> {
  const res = await fetch('/api/companion', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ baseUrl: base, form, timeoutMs }),
  });

  const payload = (await res.json().catch(() => null)) as
    | { ok: true; data: CompanionPayload }
    | { ok: false; badReply?: boolean; networkError?: boolean; error?: string }
    | null;

  if (!payload) {
    throw new NetworkException('Could not reach the local bridge.');
  }
  if (!payload.ok) {
    if (payload.badReply) {
      throw new BadReplyException(payload.error ?? 'Unexpected reply from the server.');
    }
    throw new NetworkException(payload.error ?? 'Network error');
  }
  return payload.data;
}

function isOk(j: CompanionPayload): boolean {
  return String(j.status ?? '').toLowerCase() === 'true';
}

export const Api = {
  normalizeBase,

  async login(
    base: string,
    otp: string,
    name: string,
    model: string,
    androidLevel: string,
    appVersion: string
  ): Promise<string> {
    const j = await post(base, {
      'action-companion': 'login',
      onetimepassword: otp.trim(),
      name,
      model,
      android_level: androidLevel,
      app_version: appVersion,
    });
    if (isOk(j) && j.token) {
      return j.token;
    }
    throw new ApiException(
      j.title || 'Login failed',
      j.message || 'The server did not accept this one-time password.'
    );
  },

  async accountInfo(base: string, token: string): Promise<AccountInfo> {
    const j = await post(base, {
      'action-companion': 'account-information',
      token,
    });
    if (isOk(j)) return j;
    throw new ApiException(
      j.title || 'Request failed',
      j.message || 'Could not load account information.'
    );
  },

  async senders(base: string, token: string): Promise<string[]> {
    const j = await post(base, {
      'action-companion': 'sms-transmit-sender',
      token,
    });
    if (!isOk(j)) {
      throw new ApiException(
        j.title || 'Request failed',
        j.message || 'Could not load sender list.'
      );
    }
    const out: string[] = [];
    if (Array.isArray(j.senders)) {
      for (const item of j.senders) {
        if (typeof item === 'string' && item.trim()) {
          out.push(item);
        }
      }
    }
    return out;
  },

  async sendSms(
    base: string,
    token: string,
    id: string,
    sender: string,
    message: string,
    simSlot: number,
    timestampMillis: number,
    quick = false
  ): Promise<SendResult> {
    const list = [
      {
        id,
        sender,
        message,
        simSlot: String(simSlot),
        timestamp: String(timestampMillis),
      },
    ];
    const j = await post(
      base,
      {
        'action-companion': 'sms-transmit-bulk',
        token,
        sms_list: JSON.stringify(list),
      },
      quick ? 10000 : 30000
    );

    if (isOk(j)) {
      return { outcome: 'OK', message: j.message || 'Delivered' };
    }

    const title = j.title || '';
    const msg = j.message || title;
    const lower = title.toLowerCase();
    if (lower.includes('authentication')) return { outcome: 'AUTH_FAILED', message: msg };
    if (lower.includes('duplicate')) return { outcome: 'DUPLICATE', message: 'Already on server' };
    if (lower.includes('invalid or unknown')) {
      return { outcome: 'REJECTED', message: 'Server could not read this message' };
    }
    return { outcome: 'RETRY', message: title || msg };
  },

  async deleteData(
    base: string,
    token: string,
    stored: boolean,
    used: boolean,
    error: boolean
  ): Promise<void> {
    const j = await post(base, {
      'action-companion': 'delete-sms-data',
      token,
      stored: stored ? 'yes' : 'no',
      used: used ? 'yes' : 'no',
      error: error ? 'yes' : 'no',
    });
    if (!isOk(j)) {
      throw new ApiException(
        j.title || 'Request failed',
        j.message || 'Could not delete data.'
      );
    }
  },
};
