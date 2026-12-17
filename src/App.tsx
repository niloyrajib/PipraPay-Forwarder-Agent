import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Api, ApiException, NetworkException } from './lib/api';
import { Db, OutboxRow, OutboxStatus } from './lib/db';
import { Prefs, SyncMode } from './lib/prefs';
import { Uploader } from './lib/uploader';

function formatHost(url: string): string {
  try {
    return new URL(url).host || url;
  } catch {
    return url;
  }
}

function formatTs(ts: number): string {
  const d = new Date(ts);
  const months = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
  const day = d.getDate();
  const mon = months[d.getMonth()];
  const hh = String(d.getHours()).padStart(2, '0');
  const mm = String(d.getMinutes()).padStart(2, '0');
  return `${day} ${mon}, ${hh}:${mm}`;
}

function parseCreditedBdt(text: string): number | null {
  const match = /credited\s+with\s+bdt\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)/i.exec(text);
  if (!match?.[1]) return null;
  const val = Number.parseFloat(match[1].replace(/,/g, ''));
  return Number.isFinite(val) && val > 0 ? val : null;
}

function parseAnyBdtAmount(text: string): number | null {
  const credited = parseCreditedBdt(text);
  if (credited !== null) return credited;
  const match = /\b(?:bdt|tk)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)/i.exec(text);
  if (!match?.[1]) return null;
  const val = Number.parseFloat(match[1].replace(/,/g, ''));
  return Number.isFinite(val) && val > 0 ? val : null;
}

function parseOrderAmount(input: string): number | null {
  const cleaned = input.trim().replace(/,/g, '');
  if (!cleaned) return null;
  const val = Number.parseFloat(cleaned);
  return Number.isFinite(val) && val > 0 ? val : null;
}

function formatBdt(val: number): string {
  return val.toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
}

export default function App() {
  const [connected, setConnected] = useState<boolean>(() => Prefs.connected());
  const [tick, setTick] = useState(0);
  const refreshTick = useCallback(() => setTick((t) => t + 1), []);

  // Connect screen state
  const [urlInput, setUrlInput] = useState('');
  const [otpInput, setOtpInput] = useState('');
  const [nameInput, setNameInput] = useState(() =>
    typeof navigator !== 'undefined' ? navigator.platform || 'Web Browser' : 'Web Browser'
  );
  const [connecting, setConnecting] = useState(false);
  const [connectStatus, setConnectStatus] = useState<{ msg: string; tone: 'muted' | 'bad' }>({
    msg: '',
    tone: 'muted',
  });
  const [qrModalOpen, setQrModalOpen] = useState(false);
  const [qrRawInput, setQrRawInput] = useState('');

  // Dashboard state
  const [serverSummary, setServerSummary] = useState('Not loaded yet');
  const [syncing, setSyncing] = useState(false);
  const [toastMsg, setToastMsg] = useState<string | null>(null);
  const [clearModalOpen, setClearModalOpen] = useState(false);
  const [clearChecks, setClearChecks] = useState<[boolean, boolean, boolean]>([false, false, false]);
  const [disconnectModalOpen, setDisconnectModalOpen] = useState(false);

  // Manual SMS forwarder form state (web equivalent of incoming SMS / inbox scan)
  const [smsSender, setSmsSender] = useState('bKash');
  const [smsSim, setSmsSim] = useState<1 | 2>(1);
  const [orderAmountInput, setOrderAmountInput] = useState('');
  const [smsBody, setSmsBody] = useState('');
  const [smsFeedback, setSmsFeedback] = useState<{ msg: string; tone: 'ok' | 'warn' | 'bad' } | null>(null);

  const lastServerRefreshRef = useRef<number>(0);

  const showToast = useCallback((msg: string) => {
    setToastMsg(msg);
  }, []);

  useEffect(() => {
    if (!toastMsg) return;
    const id = window.setTimeout(() => setToastMsg(null), 4000);
    return () => window.clearTimeout(id);
  }, [toastMsg]);

  const refreshServer = useCallback(
    async (userInitiated: boolean) => {
      if (!Prefs.connected()) return;
      lastServerRefreshRef.current = Date.now();
      if (userInitiated) setServerSummary('Loading...');

      const base = Prefs.baseUrl();
      const token = Prefs.token();
      let summary = '';
      let stateChanged = false;

      try {
        const s = await Api.senders(base, token);
        if (s.length > 0) Prefs.setSenders(s);
        if (Prefs.authFailed()) {
          Prefs.setAuthFailed(false);
          stateChanged = true;
          if (Db.pendingCount() > 0) {
            void Uploader.flush().then(() => refreshTick());
          }
        }
        try {
          const j = await Api.accountInfo(base, token);
          Prefs.setAccount(j.fullname ?? '', j.email ?? '');
          summary = `Stored: ${j.stored_count ?? 0}    Used: ${j.used_count ?? 0}    Errors: ${j.error_count ?? 0}`;
        } catch (err) {
          summary = `Counts unavailable: ${err instanceof Error ? err.message : 'Unknown error'}`;
        }
      } catch (err) {
        if (err instanceof ApiException) {
          summary = `${err.title}: ${err.message}`;
          if (err.title.toLowerCase().includes('authentication')) {
            Prefs.setAuthFailed(true);
            stateChanged = true;
          }
        } else if (err instanceof NetworkException) {
          summary = 'Offline - could not reach the server';
        } else {
          summary = 'Offline - could not reach the server';
        }
      }

      setServerSummary(summary);
      if (stateChanged) refreshTick();
    },
    [refreshTick]
  );

  // Initial server refresh + automatic retry & periodic sweep when Auto Sync is enabled
  useEffect(() => {
    if (!connected) return;
    if (Date.now() - lastServerRefreshRef.current > 60000) {
      void refreshServer(false);
    }

    const runAutoSync = () => {
      if (!Prefs.connected() || Prefs.syncMode() !== 'auto' || Prefs.authFailed()) return;
      if (Db.pendingCount() > 0) {
        void Uploader.flush(false).then(() => {
          refreshTick();
          void refreshServer(false);
        });
      }
    };

    // Retry waiting messages quickly when coming back online
    window.addEventListener('online', runAutoSync);

    // Auto-sync waiting messages every 10s and refresh server counts every 30s in Auto Sync mode
    const retryInterval = window.setInterval(runAutoSync, 10 * 1000);
    const serverInterval = window.setInterval(() => {
      if (Prefs.connected() && Prefs.syncMode() === 'auto') {
        void refreshServer(false);
      }
    }, 30 * 1000);

    // 15-minute periodic safety-net sweep
    const periodicInterval = window.setInterval(() => {
      if (Prefs.connected() && Prefs.syncMode() === 'auto') {
        void Uploader.flush().then(() => refreshTick());
      }
    }, 15 * 60 * 1000);

    return () => {
      window.removeEventListener('online', runAutoSync);
      window.clearInterval(retryInterval);
      window.clearInterval(serverInterval);
      window.clearInterval(periodicInterval);
    };
  }, [connected, refreshServer, refreshTick]);

  const handleConnect = async (rawUrl: string, rawOtp: string, rawName: string) => {
    const base = Api.normalizeBase(rawUrl);
    const password = (rawOtp ?? '').trim();
    if (!base || !password) {
      setConnectStatus({ msg: 'Enter the site URL and the one-time password.', tone: 'bad' });
      return;
    }
    const deviceName = rawName.trim() || 'Web Browser';

    setConnecting(true);
    setConnectStatus({ msg: 'Connecting...', tone: 'muted' });

    try {
      const token = await Api.login(
        base,
        password,
        deviceName,
        typeof navigator !== 'undefined' ? navigator.userAgent.slice(0, 64) : 'Web Browser',
        'Web Companion',
        '1.0.0'
      );
      Db.clear();
      Prefs.saveConnection(base, token, deviceName);
      try {
        const senders = await Api.senders(base, token);
        if (senders.length > 0) Prefs.setSenders(senders);
      } catch {
        // defaults are used until the next refresh
      }
      lastServerRefreshRef.current = 0;
      setConnected(true);
      setConnectStatus({ msg: '', tone: 'muted' });
      refreshTick();
    } catch (err) {
      if (err instanceof ApiException) {
        setConnectStatus({ msg: `${err.title}: ${err.message}`, tone: 'bad' });
      } else if (err instanceof NetworkException) {
        setConnectStatus({ msg: `Could not reach the server. ${err.message}`, tone: 'bad' });
      } else {
        setConnectStatus({ msg: `Unexpected error: ${String(err)}`, tone: 'bad' });
      }
    } finally {
      setConnecting(false);
    }
  };

  const handleParseQrPayload = () => {
    const raw = qrRawInput;
    const idx = raw.lastIndexOf('----');
    if (idx <= 0 || idx + 4 >= raw.length) {
      setConnectStatus({ msg: "That QR payload isn't a PipraPay device code.", tone: 'bad' });
      setQrModalOpen(false);
      return;
    }
    const parsedUrl = raw.slice(0, idx).trim();
    const parsedOtp = raw.slice(idx + 4).trim();
    setUrlInput(parsedUrl);
    setOtpInput(parsedOtp);
    setQrRawInput('');
    setQrModalOpen(false);
    void handleConnect(parsedUrl, parsedOtp, nameInput);
  };

  const handleSetSyncMode = async (mode: SyncMode) => {
    Prefs.setSyncMode(mode);
    refreshTick();
    if (mode === 'auto' && !Prefs.authFailed()) {
      Db.retryFailed();
      if (Db.pendingCount() > 0) {
        setSyncing(true);
        const left = await Uploader.flush(false);
        refreshTick();
        setSyncing(false);
        showToast(
          left === 0
            ? 'Auto Sync enabled — waiting messages delivered'
            : `Auto Sync enabled — ${left} message(s) still waiting`
        );
        if (left === 0) void refreshServer(false);
        return;
      }
    }
    showToast(
      mode === 'auto'
        ? 'Auto Sync enabled — new messages will sync automatically'
        : 'Manual Sync enabled — tap Manual Sync now to send queued messages'
    );
  };

  const handleSyncNow = async () => {
    setSyncing(true);
    Db.retryFailed();
    const left = await Uploader.flush(false);
    refreshTick();
    setSyncing(false);
    if (left === 0) void refreshServer(false);
    showToast(left === 0 ? 'All messages delivered' : `${left} message(s) still waiting - will retry`);
  };

  const handleQueueSms = async (e: React.FormEvent) => {
    e.preventDefault();
    const sender = smsSender.trim();
    const body = smsBody.trim();
    if (!sender || !body) {
      setSmsFeedback({ msg: 'Enter both a sender ID and the SMS text.', tone: 'bad' });
      return;
    }
    if (!Prefs.isAllowedSender(sender)) {
      setSmsFeedback({
        msg: `Sender "${sender}" is not in PipraPay's allowed sender list and was ignored.`,
        tone: 'warn',
      });
      return;
    }

    const isEbl = Prefs.norm(sender) === 'ebl plc';
    const detectedAmount = isEbl ? parseCreditedBdt(body) : parseAnyBdtAmount(body);

    if (isEbl && detectedAmount === null) {
      setSmsFeedback({
        msg: 'EBL PLC SMS ignored: message must contain "credited with BDT <amount>".',
        tone: 'bad',
      });
      return;
    }

    let matchedNote = '';
    if (orderAmountInput.trim() !== '') {
      const expected = parseOrderAmount(orderAmountInput);
      if (expected === null) {
        setSmsFeedback({ msg: 'Enter a valid numeric Order Amount in BDT.', tone: 'bad' });
        return;
      }
      if (detectedAmount === null) {
        setSmsFeedback({
          msg: `Could not detect a BDT amount in this SMS to match Order Amount BDT ${formatBdt(expected)}.`,
          tone: 'warn',
        });
        return;
      }
      if (Math.round(detectedAmount * 100) !== Math.round(expected * 100)) {
        setSmsFeedback({
          msg: `Amount mismatch: SMS credited BDT ${formatBdt(detectedAmount)} does not match Order Amount BDT ${formatBdt(expected)}.`,
          tone: 'bad',
        });
        return;
      }
      matchedNote = `Matched Order Amount BDT ${formatBdt(expected)} — `;
    } else if (isEbl && detectedAmount !== null) {
      matchedNote = `Credited BDT ${formatBdt(detectedAmount)} verified — `;
    }

    const added = Db.enqueue(sender, body, smsSim, Date.now());
    if (!added) {
      setSmsFeedback({
        msg: 'Duplicate message: same sender and text already in the outbox.',
        tone: 'warn',
      });
      return;
    }
    setSmsBody('');
    refreshTick();

    if (Prefs.syncMode() === 'auto') {
      setSmsFeedback({ msg: `${matchedNote}auto syncing to server...`, tone: 'ok' });
      setSyncing(true);
      const left = await Uploader.flush(true);
      refreshTick();
      setSyncing(false);
      showToast(left === 0 ? 'Auto synced to server' : `${left} message(s) waiting - will auto retry`);
      setSmsFeedback(
        left === 0
          ? { msg: `${matchedNote}delivered to server via Auto Sync.`, tone: 'ok' }
          : { msg: `${matchedNote}queued in outbox — Auto Sync will retry automatically.`, tone: 'warn' }
      );
      if (left === 0) void refreshServer(false);
    } else {
      setSmsFeedback({
        msg: `${matchedNote}saved to outbox (Manual Sync). Tap Manual Sync now below when ready.`,
        tone: 'ok',
      });
      showToast('Message queued — tap Manual Sync now to send');
    }
  };

  const handleDeleteServerData = async () => {
    const [stored, used, error] = clearChecks;
    if (!stored && !used && !error) {
      showToast('Nothing selected');
      return;
    }
    setClearModalOpen(false);
    try {
      await Api.deleteData(Prefs.baseUrl(), Prefs.token(), stored, used, error);
      showToast('Deleted from the server');
      void refreshServer(true);
    } catch (err) {
      if (err instanceof ApiException) {
        showToast(`${err.title}: ${err.message}`);
      } else {
        showToast('Could not reach the server');
      }
    }
  };

  const handleDisconnect = () => {
    Prefs.clearConnection();
    Db.clear();
    setServerSummary('Not loaded yet');
    setDisconnectModalOpen(false);
    setConnected(false);
    setOtpInput('');
    refreshTick();
  };

  // Derived dashboard values (re-evaluated on tick)
  const dashboardData = useMemo(() => {
    void tick;
    const pending = Db.count(OutboxStatus.PENDING);
    const sent = Db.count(OutboxStatus.SENT);
    const issues = Db.count(OutboxStatus.REJECTED) + Db.count(OutboxStatus.FAILED);
    const recent: OutboxRow[] = Db.recent(15);
    const allowedSenders = Prefs.sendersList();
    return {
      host: formatHost(Prefs.baseUrl()),
      authFailed: Prefs.authFailed(),
      deviceName: Prefs.deviceName(),
      accountName: Prefs.accountName(),
      accountEmail: Prefs.accountEmail(),
      autoForward: Prefs.autoForward(),
      syncMode: Prefs.syncMode(),
      pending,
      sent,
      issues,
      recent,
      allowedSenders,
    };
  }, [tick]);

  return (
    <div className="min-h-screen bg-[#F4F6FA] px-4 py-5 pb-10">
      <div className="mx-auto max-w-lg">
        {/* Header */}
        <header className="px-1 pb-4">
          <h1 className="text-[26px] font-bold leading-tight text-[#0F172A]">Forwarder Agent</h1>
          <p className="text-[14px] text-[#64748B]">
            {connected ? dashboardData.host : 'Companion app for your PipraPay server'}
          </p>
        </header>

        {!connected ? (
          <>
            {/* Connect card */}
            <section className="mb-3 rounded-2xl border border-[#E2E8F0] bg-white p-4">
              <h2 className="text-[18px] font-bold text-[#0F172A]">Connect to your server</h2>
              <p className="mt-1 text-[14px] text-[#64748B]">
                In the PipraPay admin panel open Devices, tap Connect device, then scan the QR code or
                type the details below.
              </p>

              <button
                type="button"
                onClick={() => setQrModalOpen(true)}
                className="mt-3.5 min-h-[48px] w-full rounded-xl bg-[#1A56DB] px-4 text-[15px] font-bold text-white transition hover:bg-[#1648B8] active:scale-[0.99]"
              >
                Paste QR code payload
              </button>

              <p className="py-2.5 text-center text-[13px] text-[#64748B]">or enter manually</p>

              <div className="space-y-2">
                <input
                  type="url"
                  value={urlInput}
                  onChange={(e) => setUrlInput(e.target.value)}
                  placeholder="Site URL, e.g. https://pay.example.com"
                  className="w-full rounded-[10px] border border-[#E2E8F0] bg-[#F8FAFC] px-3 py-2.5 text-[15px] text-[#0F172A] placeholder:text-[#94A3B8] focus:border-[#1A56DB] focus:outline-none"
                />
                <input
                  type="text"
                  value={otpInput}
                  onChange={(e) => setOtpInput(e.target.value)}
                  placeholder="One-time password"
                  autoComplete="off"
                  className="w-full rounded-[10px] border border-[#E2E8F0] bg-[#F8FAFC] px-3 py-2.5 text-[15px] text-[#0F172A] placeholder:text-[#94A3B8] focus:border-[#1A56DB] focus:outline-none"
                />
                <input
                  type="text"
                  value={nameInput}
                  onChange={(e) => setNameInput(e.target.value)}
                  placeholder="Device name"
                  className="w-full rounded-[10px] border border-[#E2E8F0] bg-[#F8FAFC] px-3 py-2.5 text-[15px] text-[#0F172A] placeholder:text-[#94A3B8] focus:border-[#1A56DB] focus:outline-none"
                />
              </div>

              <button
                type="button"
                disabled={connecting}
                onClick={() => void handleConnect(urlInput, otpInput, nameInput)}
                className="mt-3 min-h-[48px] w-full rounded-xl bg-[#1A56DB] px-4 text-[15px] font-bold text-white transition hover:bg-[#1648B8] disabled:opacity-60"
              >
                {connecting ? 'Connecting...' : 'Connect'}
              </button>

              {connectStatus.msg && (
                <p
                  className={`pt-2.5 text-[14px] ${
                    connectStatus.tone === 'bad' ? 'text-[#DC2626]' : 'text-[#64748B]'
                  }`}
                >
                  {connectStatus.msg}
                </p>
              )}
            </section>

            {/* How it works card */}
            <section className="mb-3 rounded-2xl border border-[#E2E8F0] bg-white p-4">
              <h3 className="text-[15px] font-bold text-[#0F172A]">How it works</h3>
              <p className="mt-1 text-[14px] text-[#64748B]">
                Payment SMS from bKash, Nagad, Rocket and the other senders PipraPay supports are
                forwarded to your server within seconds. Nothing is sent to anyone else, and
                messages from other senders are ignored.
              </p>
            </section>
          </>
        ) : (
          <>
            {/* Connection status card */}
            <section className="mb-3 rounded-2xl border border-[#E2E8F0] bg-white p-4">
              <h2
                className={`text-[18px] font-bold ${
                  dashboardData.authFailed ? 'text-[#DC2626]' : 'text-[#16A34A]'
                }`}
              >
                {dashboardData.authFailed ? 'Disconnected by server' : 'Connected'}
              </h2>
              <p className="mt-1 whitespace-pre-line text-[14px] text-[#64748B]">
                {`Device: ${dashboardData.deviceName}${
                  dashboardData.accountName
                    ? `\nAccount: ${dashboardData.accountName}${
                        dashboardData.accountEmail ? `  (${dashboardData.accountEmail})` : ''
                      }`
                    : ''
                }`}
              </p>
              {dashboardData.authFailed && (
                <p className="mt-2 text-[14px] text-[#DC2626]">
                  The server no longer recognises this device (it may have been deleted in the admin
                  panel). Disconnect and connect again with a new QR code.
                </p>
              )}
            </section>

            {/* Receive SMS card */}
            <section className="mb-3 rounded-2xl border border-[#E2E8F0] bg-white p-4">
              <div className="flex items-center justify-between gap-2">
                <h2 className="text-[16px] font-bold text-[#0F172A]">Receive payment SMS</h2>
                <span
                  className={`rounded-md px-2 py-0.5 text-[12px] font-semibold ${
                    dashboardData.syncMode === 'auto'
                      ? 'bg-[#DCFCE7] text-[#16A34A]'
                      : 'bg-[#F1F5F9] text-[#64748B]'
                  }`}
                >
                  {dashboardData.syncMode === 'auto' ? 'Auto Sync' : 'Manual Sync'}
                </span>
              </div>
              <p className="mt-1 text-[13px] text-[#64748B]">
                Allowed senders ({dashboardData.allowedSenders.length}):{' '}
                {dashboardData.allowedSenders.map((s, idx) => (
                  <span key={s}>
                    <button
                      type="button"
                      onClick={() => setSmsSender(s === 'ebl plc' ? 'EBL PLC' : s)}
                      className="font-medium text-[#0F172A] underline-offset-2 hover:text-[#1A56DB] hover:underline"
                    >
                      {s === 'ebl plc' ? 'EBL PLC' : s}
                    </button>
                    {idx < dashboardData.allowedSenders.length - 1 ? ', ' : ''}
                  </span>
                ))}
              </p>

              <form onSubmit={handleQueueSms} className="mt-3 border-t border-[#E2E8F0] pt-3">
                <p className="text-[12px] text-[#64748B]">
                  {dashboardData.syncMode === 'auto'
                    ? 'Any received message is automatically synced to PipraPay right away.'
                    : 'Received messages are saved in the outbox until you trigger Manual Sync.'}
                </p>
                <div className="mt-2.5 grid grid-cols-3 gap-2">
                  <input
                    type="text"
                    value={smsSender}
                    onChange={(e) => setSmsSender(e.target.value)}
                    placeholder="Sender (e.g. EBL PLC)"
                    list="allowed-senders-list"
                    className="col-span-2 rounded-[10px] border border-[#E2E8F0] bg-[#F8FAFC] px-3 py-2 text-[14px] text-[#0F172A] focus:border-[#1A56DB] focus:outline-none"
                  />
                  <datalist id="allowed-senders-list">
                    {dashboardData.allowedSenders.map((s) => (
                      <option key={s} value={s === 'ebl plc' ? 'EBL PLC' : s} />
                    ))}
                  </datalist>
                  <select
                    value={smsSim}
                    onChange={(e) => setSmsSim(Number(e.target.value) === 2 ? 2 : 1)}
                    className="rounded-[10px] border border-[#E2E8F0] bg-[#F8FAFC] px-2.5 py-2 text-[14px] text-[#0F172A] focus:border-[#1A56DB] focus:outline-none"
                  >
                    <option value={1}>SIM 1</option>
                    <option value={2}>SIM 2</option>
                  </select>
                </div>
                <input
                  type="text"
                  inputMode="decimal"
                  value={orderAmountInput}
                  onChange={(e) => setOrderAmountInput(e.target.value)}
                  placeholder="Order Amount in BDT (optional, e.g. 1500.00)"
                  className="mt-2 w-full rounded-[10px] border border-[#E2E8F0] bg-[#F8FAFC] px-3 py-2 text-[14px] text-[#0F172A] placeholder:text-[#94A3B8] focus:border-[#1A56DB] focus:outline-none"
                />
                <textarea
                  rows={3}
                  value={smsBody}
                  onChange={(e) => setSmsBody(e.target.value)}
                  placeholder="Paste raw SMS text (e.g. Your A/C ... credited with BDT 1,500.00)"
                  className="mt-2 w-full rounded-[10px] border border-[#E2E8F0] bg-[#F8FAFC] px-3 py-2 text-[14px] text-[#0F172A] placeholder:text-[#94A3B8] focus:border-[#1A56DB] focus:outline-none"
                />
                {smsBody.trim() && (() => {
                  const isEbl = Prefs.norm(smsSender) === 'ebl plc';
                  const detected = isEbl ? parseCreditedBdt(smsBody) : parseAnyBdtAmount(smsBody);
                  const expected = parseOrderAmount(orderAmountInput);
                  if (detected === null) {
                    return isEbl ? (
                      <p className="mt-1.5 text-[12px] font-medium text-[#D97706]">
                        Checking EBL PLC SMS: waiting for &quot;credited with BDT XXXX&quot;
                      </p>
                    ) : null;
                  }
                  const matched =
                    expected !== null
                      ? Math.round(detected * 100) === Math.round(expected * 100)
                      : null;
                  return (
                    <p
                      className={`mt-1.5 text-[12px] font-medium ${
                        matched === false ? 'text-[#DC2626]' : 'text-[#16A34A]'
                      }`}
                    >
                      {`Detected: Credited BDT ${formatBdt(detected)}`}
                      {matched === true && expected !== null
                        ? ` — Matches Order Amount (BDT ${formatBdt(expected)})`
                        : ''}
                      {matched === false && expected !== null
                        ? ` — Does not match Order Amount (BDT ${formatBdt(expected)})`
                        : ''}
                    </p>
                  );
                })()}
                <button
                  type="submit"
                  className="mt-2 min-h-[44px] w-full rounded-xl bg-[#1A56DB] px-4 text-[14px] font-bold text-white transition hover:bg-[#1648B8]"
                >
                  {dashboardData.syncMode === 'auto'
                    ? 'Receive & Auto Sync SMS'
                    : 'Receive & Save for Manual Sync'}
                </button>
                {smsFeedback && (
                  <p
                    className={`mt-2 text-[13px] ${
                      smsFeedback.tone === 'ok'
                        ? 'text-[#16A34A]'
                        : smsFeedback.tone === 'warn'
                          ? 'text-[#D97706]'
                          : 'text-[#DC2626]'
                    }`}
                  >
                    {smsFeedback.msg}
                  </p>
                )}
              </form>
            </section>

            {/* Queue + Sync mode card */}
            <section className="mb-3 rounded-2xl border border-[#E2E8F0] bg-white p-4">
              <div className="flex items-center justify-between gap-2">
                <h2 className="text-[16px] font-bold text-[#0F172A]">Messages on this device</h2>
                <span className="text-[12px] font-semibold text-[#64748B]">
                  {dashboardData.syncMode === 'auto' ? 'Auto Sync ON' : 'Manual Sync'}
                </span>
              </div>

              <div className="mt-2.5 grid grid-cols-3 gap-2">
                <div className="rounded-xl border border-[#E2E8F0] bg-[#F8FAFC] px-2 py-3 text-center">
                  <div
                    className={`text-[24px] font-bold ${
                      dashboardData.pending > 0 ? 'text-[#D97706]' : 'text-[#0F172A]'
                    }`}
                  >
                    {dashboardData.pending}
                  </div>
                  <div className="text-[12px] text-[#64748B]">Waiting</div>
                </div>
                <div className="rounded-xl border border-[#E2E8F0] bg-[#F8FAFC] px-2 py-3 text-center">
                  <div className="text-[24px] font-bold text-[#16A34A]">{dashboardData.sent}</div>
                  <div className="text-[12px] text-[#64748B]">Delivered</div>
                </div>
                <div className="rounded-xl border border-[#E2E8F0] bg-[#F8FAFC] px-2 py-3 text-center">
                  <div
                    className={`text-[24px] font-bold ${
                      dashboardData.issues > 0 ? 'text-[#DC2626]' : 'text-[#0F172A]'
                    }`}
                  >
                    {dashboardData.issues}
                  </div>
                  <div className="text-[12px] text-[#64748B]">Issues</div>
                </div>
              </div>

              {/* Auto Sync & Manual Sync Option */}
              <div className="mt-3 grid grid-cols-2 gap-2 rounded-xl bg-[#F1F5F9] p-1">
                <button
                  type="button"
                  onClick={() => void handleSetSyncMode('auto')}
                  className={`min-h-[40px] rounded-lg px-3 text-[14px] font-bold transition ${
                    dashboardData.syncMode === 'auto'
                      ? 'bg-[#1A56DB] text-white shadow-sm'
                      : 'text-[#64748B] hover:text-[#0F172A]'
                  }`}
                >
                  Auto Sync
                </button>
                <button
                  type="button"
                  onClick={() => void handleSetSyncMode('manual')}
                  className={`min-h-[40px] rounded-lg px-3 text-[14px] font-bold transition ${
                    dashboardData.syncMode === 'manual'
                      ? 'bg-[#1A56DB] text-white shadow-sm'
                      : 'text-[#64748B] hover:text-[#0F172A]'
                  }`}
                >
                  Manual Sync
                </button>
              </div>
              <p className="mt-1.5 text-[12px] text-[#64748B]">
                {dashboardData.syncMode === 'auto'
                  ? 'Auto Sync: syncs automatically whenever any message is received.'
                  : 'Manual Sync: messages stay waiting until you tap Manual Sync now.'}
              </p>

              <button
                type="button"
                disabled={syncing}
                onClick={() => void handleSyncNow()}
                className="mt-3 min-h-[48px] w-full rounded-xl bg-[#1A56DB] px-4 text-[15px] font-bold text-white transition hover:bg-[#1648B8] disabled:opacity-60"
              >
                {syncing
                  ? 'Syncing...'
                  : dashboardData.syncMode === 'manual'
                    ? dashboardData.pending > 0
                      ? `Manual Sync now (${dashboardData.pending} waiting)`
                      : 'Manual Sync now'
                    : 'Sync now'}
              </button>
            </section>

            {/* Server card */}
            <section className="mb-3 rounded-2xl border border-[#E2E8F0] bg-white p-4">
              <h2 className="text-[16px] font-bold text-[#0F172A]">On the server</h2>
              <p className="mt-1.5 whitespace-pre-wrap text-[14px] text-[#64748B]">
                {serverSummary}
              </p>
              <div className="mt-2.5 space-y-2">
                <button
                  type="button"
                  onClick={() => void refreshServer(true)}
                  className="min-h-[48px] w-full rounded-xl border border-[#1A56DB] bg-white px-4 text-[15px] font-bold text-[#1A56DB] transition hover:bg-[#EFF6FF]"
                >
                  Refresh from server
                </button>
                <button
                  type="button"
                  onClick={() => {
                    setClearChecks([false, false, false]);
                    setClearModalOpen(true);
                  }}
                  className="min-h-[48px] w-full rounded-xl border border-[#1A56DB] bg-white px-4 text-[15px] font-bold text-[#1A56DB] transition hover:bg-[#EFF6FF]"
                >
                  Clear server data...
                </button>
              </div>
            </section>

            {/* Recent activity card */}
            <section className="mb-3 rounded-2xl border border-[#E2E8F0] bg-white p-4">
              <h2 className="text-[16px] font-bold text-[#0F172A]">Recent activity</h2>
              {dashboardData.recent.length === 0 ? (
                <p className="mt-1.5 text-[14px] text-[#64748B]">
                  Nothing yet. New payment SMS will appear here.
                </p>
              ) : (
                <div className="mt-2.5 space-y-3">
                  {dashboardData.recent.map((r) => {
                    let label = 'Waiting';
                    let color = 'text-[#D97706]';
                    if (r.status === OutboxStatus.SENT) {
                      label = 'Delivered';
                      color = 'text-[#16A34A]';
                    } else if (r.status === OutboxStatus.REJECTED) {
                      label = 'Rejected';
                      color = 'text-[#DC2626]';
                    } else if (r.status === OutboxStatus.FAILED) {
                      label = 'Failed';
                      color = 'text-[#DC2626]';
                    }
                    return (
                      <div key={r.id}>
                        <div className={`text-[13px] font-bold ${color}`}>
                          {r.sender} - {label} - {formatTs(r.ts)}
                        </div>
                        <p className="line-clamp-2 text-[13px] text-[#64748B]">{r.body}</p>
                        {r.status !== OutboxStatus.SENT && r.note && (
                          <p className={`text-[12px] ${color}`}>{r.note}</p>
                        )}
                      </div>
                    );
                  })}
                </div>
              )}
            </section>

            <button
              type="button"
              onClick={() => setDisconnectModalOpen(true)}
              className="min-h-[48px] w-full rounded-xl border border-[#1A56DB] bg-white px-4 text-[15px] font-bold text-[#1A56DB] transition hover:bg-[#EFF6FF]"
            >
              Disconnect this device
            </button>
          </>
        )}

        {/* Android Studio APK project download */}
        <section className="mt-3 rounded-2xl border border-[#E2E8F0] bg-white p-4">
          <h2 className="text-[15px] font-bold text-[#0F172A]">Android Studio APK Project</h2>
          <p className="mt-1 text-[13px] text-[#64748B]">
            Ready-to-build Android project with Auto/Manual Sync, EBL PLC (credited with BDT),
            and Order Amount verification. Open the extracted <code className="rounded bg-[#F1F5F9] px-1">ForwarderAgent</code>{' '}
            folder in Android Studio and click <strong>Build &gt; Build APK(s)</strong>.
          </p>
          <a
            href="/api/download-android-project"
            download="ForwarderAgent-AndroidStudio.zip"
            className="mt-3 flex min-h-[44px] w-full items-center justify-center rounded-xl border border-[#1A56DB] bg-white px-4 text-[14px] font-bold text-[#1A56DB] transition hover:bg-[#EFF6FF]"
          >
            Download Android Studio Project (.zip)
          </a>
        </section>
      </div>

      {/* QR Payload Modal */}
      {qrModalOpen && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/40 p-4">
          <div className="w-full max-w-md rounded-2xl bg-white p-5 shadow-xl">
            <h3 className="text-[18px] font-bold text-[#0F172A]">Paste QR code payload</h3>
            <p className="mt-1 text-[13px] text-[#64748B]">
              Paste the decoded PipraPay QR string in the format{' '}
              <code className="rounded bg-[#F1F5F9] px-1 py-0.5 text-[12px]">
                {'<site_url>----<otp>'}
              </code>
              .
            </p>
            <input
              type="text"
              value={qrRawInput}
              onChange={(e) => setQrRawInput(e.target.value)}
              placeholder="https://pay.example.com----123456"
              className="mt-3 w-full rounded-[10px] border border-[#E2E8F0] bg-[#F8FAFC] px-3 py-2.5 text-[14px] text-[#0F172A] focus:border-[#1A56DB] focus:outline-none"
            />
            <div className="mt-4 flex justify-end gap-2">
              <button
                type="button"
                onClick={() => setQrModalOpen(false)}
                className="rounded-lg px-4 py-2 text-[14px] font-semibold text-[#64748B] hover:bg-[#F1F5F9]"
              >
                Cancel
              </button>
              <button
                type="button"
                onClick={handleParseQrPayload}
                className="rounded-lg bg-[#1A56DB] px-4 py-2 text-[14px] font-semibold text-white hover:bg-[#1648B8]"
              >
                Connect
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Clear server data modal */}
      {clearModalOpen && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/40 p-4">
          <div className="w-full max-w-md rounded-2xl bg-white p-5 shadow-xl">
            <h3 className="text-[18px] font-bold text-[#0F172A]">Clear server data</h3>
            <div className="mt-3 space-y-2.5">
              {(
                [
                  'Stored (approved / awaiting review)',
                  'Used',
                  'Errors',
                ] as const
              ).map((label, idx) => (
                <label key={label} className="flex cursor-pointer items-center gap-3 text-[14px]">
                  <input
                    type="checkbox"
                    checked={clearChecks[idx]}
                    onChange={(e) => {
                      const next: [boolean, boolean, boolean] = [...clearChecks];
                      next[idx] = e.target.checked;
                      setClearChecks(next);
                    }}
                    className="h-4 w-4 accent-[#1A56DB]"
                  />
                  <span>{label}</span>
                </label>
              ))}
            </div>
            <div className="mt-5 flex justify-end gap-2">
              <button
                type="button"
                onClick={() => setClearModalOpen(false)}
                className="rounded-lg px-4 py-2 text-[14px] font-semibold text-[#64748B] hover:bg-[#F1F5F9]"
              >
                Cancel
              </button>
              <button
                type="button"
                onClick={() => void handleDeleteServerData()}
                className="rounded-lg bg-[#DC2626] px-4 py-2 text-[14px] font-semibold text-white hover:bg-[#B91C1C]"
              >
                Delete
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Disconnect modal */}
      {disconnectModalOpen && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/40 p-4">
          <div className="w-full max-w-md rounded-2xl bg-white p-5 shadow-xl">
            <h3 className="text-[18px] font-bold text-[#0F172A]">Disconnect this device?</h3>
            <p className="mt-2 text-[14px] text-[#64748B]">
              Forwarding stops and the queue on this device is cleared. You can remove the device
              from the PipraPay admin panel too.
            </p>
            <div className="mt-5 flex justify-end gap-2">
              <button
                type="button"
                onClick={() => setDisconnectModalOpen(false)}
                className="rounded-lg px-4 py-2 text-[14px] font-semibold text-[#64748B] hover:bg-[#F1F5F9]"
              >
                Cancel
              </button>
              <button
                type="button"
                onClick={handleDisconnect}
                className="rounded-lg bg-[#DC2626] px-4 py-2 text-[14px] font-semibold text-white hover:bg-[#B91C1C]"
              >
                Disconnect
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Toast */}
      {toastMsg && (
        <div className="fixed bottom-5 left-1/2 z-50 -translate-x-1/2 rounded-full bg-[#0F172A] px-4 py-2 text-[13px] font-medium text-white shadow-lg">
          {toastMsg}
        </div>
      )}
    </div>
  );
}
