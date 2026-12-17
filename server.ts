import express from 'express';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import zlib from 'node:zlib';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const PORT = Number(process.env.PORT) || 3000;
const HOST = '0.0.0.0';

function normalizeBase(input: string): string {
  let s = (input || '').trim();
  if (!s) return '';
  if (!/^https?:\/\//i.test(s)) {
    s = 'https://' + s;
  }
  while (s.endsWith('/')) {
    s = s.slice(0, -1);
  }
  return s;
}

function crc32(buf: Buffer): number {
  let crc = 0xffffffff;
  for (let i = 0; i < buf.length; i++) {
    crc ^= buf[i]!;
    for (let j = 0; j < 8; j++) {
      crc = (crc >>> 1) ^ (crc & 1 ? 0xedb88320 : 0);
    }
  }
  return (crc ^ 0xffffffff) >>> 0;
}

async function collectFiles(dir: string, prefix: string): Promise<Array<{ name: string; data: Buffer }>> {
  const entries = await fs.readdir(dir, { withFileTypes: true });
  const files: Array<{ name: string; data: Buffer }> = [];
  for (const entry of entries) {
    if (entry.name === 'build' || entry.name === '.gradle' || entry.name === '.idea') continue;
    const fullPath = path.join(dir, entry.name);
    const relName = `${prefix}/${entry.name}`;
    if (entry.isDirectory()) {
      files.push(...(await collectFiles(fullPath, relName)));
    } else if (entry.isFile()) {
      files.push({ name: relName, data: await fs.readFile(fullPath) });
    }
  }
  return files;
}

function buildZip(entries: Array<{ name: string; data: Buffer }>): Buffer {
  const localParts: Buffer[] = [];
  const centralParts: Buffer[] = [];
  let offset = 0;

  for (const entry of entries) {
    const nameBuf = Buffer.from(entry.name, 'utf8');
    const compressed = zlib.deflateRawSync(entry.data);
    const crc = crc32(entry.data);

    const local = Buffer.alloc(30 + nameBuf.length);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt16LE(0x0800, 6);
    local.writeUInt16LE(8, 8);
    local.writeUInt16LE(0, 10);
    local.writeUInt16LE(0, 12);
    local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(compressed.length, 18);
    local.writeUInt32LE(entry.data.length, 22);
    local.writeUInt16LE(nameBuf.length, 26);
    local.writeUInt16LE(0, 28);
    nameBuf.copy(local, 30);

    const central = Buffer.alloc(46 + nameBuf.length);
    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(20, 4);
    central.writeUInt16LE(20, 6);
    central.writeUInt16LE(0x0800, 8);
    central.writeUInt16LE(8, 10);
    central.writeUInt16LE(0, 12);
    central.writeUInt16LE(0, 14);
    central.writeUInt32LE(crc, 16);
    central.writeUInt32LE(compressed.length, 20);
    central.writeUInt32LE(entry.data.length, 24);
    central.writeUInt16LE(nameBuf.length, 28);
    central.writeUInt16LE(0, 30);
    central.writeUInt16LE(0, 32);
    central.writeUInt16LE(0, 34);
    central.writeUInt16LE(0, 36);
    central.writeUInt32LE(0, 38);
    central.writeUInt32LE(offset, 42);
    nameBuf.copy(central, 46);

    localParts.push(local, compressed);
    centralParts.push(central);
    offset += local.length + compressed.length;
  }

  const centralDir = Buffer.concat(centralParts);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(0, 4);
  eocd.writeUInt16LE(0, 6);
  eocd.writeUInt16LE(entries.length, 8);
  eocd.writeUInt16LE(entries.length, 10);
  eocd.writeUInt32LE(centralDir.length, 12);
  eocd.writeUInt32LE(offset, 16);
  eocd.writeUInt16LE(0, 20);

  return Buffer.concat([...localParts, centralDir, eocd]);
}

async function createApp() {
  const app = express();
  app.use(express.json({ limit: '1mb' }));

  app.get('/api/download-android-project', async (_req, res) => {
    const projectDir = path.join(__dirname, 'ForwarderAgent');
    try {
      const files = await collectFiles(projectDir, 'ForwarderAgent');
      const zipBuffer = buildZip(files);
      res.setHeader('Content-Type', 'application/zip');
      res.setHeader('Content-Disposition', 'attachment; filename="ForwarderAgent-AndroidStudio.zip"');
      res.send(zipBuffer);
    } catch {
      res.status(404).json({ ok: false, error: 'Android Studio project files not found.' });
    }
  });

  app.post('/api/companion', async (req, res) => {
    const { baseUrl, form, timeoutMs } = req.body ?? {};
    const base = normalizeBase(String(baseUrl ?? ''));
    if (!base) {
      res.status(400).json({ ok: false, error: 'Site URL is required.' });
      return;
    }

    let parsedUrl: URL;
    try {
      parsedUrl = new URL(base + '/');
      if (parsedUrl.protocol !== 'http:' && parsedUrl.protocol !== 'https:') {
        res.status(400).json({ ok: false, error: 'Site URL must use http:// or https://.' });
        return;
      }
    } catch {
      res.status(400).json({ ok: false, error: 'Invalid Site URL.' });
      return;
    }

    const params = new URLSearchParams();
    if (form && typeof form === 'object') {
      for (const [key, value] of Object.entries(form)) {
        params.append(key, value == null ? '' : String(value));
      }
    }

    const timeout = typeof timeoutMs === 'number' && timeoutMs > 0 ? Math.min(timeoutMs, 45000) : 30000;

    try {
      const upstream = await fetch(parsedUrl.toString(), {
        method: 'POST',
        headers: {
          'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8',
          Accept: 'application/json',
          'User-Agent': 'ForwarderAgent/1.0 (Web)',
        },
        body: params.toString(),
        redirect: 'manual',
        signal: AbortSignal.timeout(timeout),
      });

      if (upstream.status >= 300 && upstream.status < 400) {
        const loc = upstream.headers.get('location');
        res.status(502).json({
          ok: false,
          networkError: true,
          error: `The server redirected to ${loc ?? 'another address'}. Use that exact address as the Site URL (check http/https and www).`,
        });
        return;
      }

      const raw = await upstream.text();
      const text = raw.slice(0, 1024 * 1024);
      const start = text.indexOf('{');
      if (start >= 0) {
        try {
          const data = JSON.parse(text.slice(start));
          if (data && typeof data === 'object' && !Array.isArray(data)) {
            res.json({ ok: true, data });
            return;
          }
        } catch {
          // Fall through to badReply below
        }
      }

      res.status(502).json({
        ok: false,
        badReply: true,
        error: `Unexpected reply from the server (HTTP ${upstream.status}). Check that the Site URL is your PipraPay root address.`,
      });
    } catch (err) {
      const message = err instanceof Error ? err.message : 'Network error';
      res.status(502).json({
        ok: false,
        networkError: true,
        error: message,
      });
    }
  });

  if (process.env.NODE_ENV !== 'production') {
    const { createServer: createViteServer } = await import('vite');
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: 'spa',
    });
    app.use(vite.middlewares);
  } else {
    const distDir = path.join(__dirname, 'dist');
    app.use(express.static(distDir));
    app.get('*', (_req, res) => {
      res.sendFile(path.join(distDir, 'index.html'));
    });
  }

  app.listen(PORT, HOST, () => {
    console.log(`Forwarder Agent listening on http://${HOST}:${PORT}`);
  });
}

createApp();
