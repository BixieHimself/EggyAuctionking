// 8080 中转：/v1/* -> https://integrate.api.nvidia.com/v1/*
// 密钥来源：OpenCode 本地数据库中的 nvidia provider key（仅驻留内存，不写日志）。
import http from 'node:http';
import { Readable } from 'node:stream';
import { readFileSync, writeFileSync, appendFileSync } from 'node:fs';

const DB = '/root/.oc-opencode2/data/opencode/opencode.db';
let key = '';
for (const f of [DB, DB + '-wal']) {
  try {
    const m = readFileSync(f, 'utf8').match(/nvapi-[A-Za-z0-9_-]+/);
    if (m) { key = m[0]; break; }
  } catch {}
}
if (!key) { console.error('no nvapi key found'); process.exit(1); }

const UP = 'https://integrate.api.nvidia.com/v1';
const SKIP_HEADERS = new Set(['content-encoding', 'content-length', 'transfer-encoding', 'connection']);

// 英伟达账号限速保护：任意 60 秒窗口内最多 39 次上游请求，超出则排队等待。
const RATE_LIMIT = 39;
const RATE_WINDOW_MS = 60000;
const upstreamTimes = [];
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function acquireUpstreamSlot() {
  for (;;) {
    const now = Date.now();
    while (upstreamTimes.length && now - upstreamTimes[0] >= RATE_WINDOW_MS) upstreamTimes.shift();
    if (upstreamTimes.length < RATE_LIMIT) { upstreamTimes.push(now); return; }
    const wait = upstreamTimes[0] + RATE_WINDOW_MS - now + 50;
    console.log(new Date().toISOString(), 'rate-limit wait', wait, 'ms');
    await sleep(wait);
  }
}

function normalizeSchema(schema) {
  if (!schema || typeof schema !== 'object') return;
  if (Array.isArray(schema)) { schema.forEach(normalizeSchema); return; }
  const props = schema.properties;
  if (props && typeof props === 'object' && !Array.isArray(props)) {
    // 修复客户端误包一层：properties 变成 {"type":"object","properties":{...}}
    if (props.type === 'object' && props.properties && typeof props.properties === 'object' && Object.keys(props).length === 2) {
      schema.properties = props.properties;
    } else {
      for (const k of Object.keys(schema.properties)) normalizeSchema(schema.properties[k]);
    }
  }
  if (schema.items) normalizeSchema(schema.items);
}

http.createServer(async (req, res) => {
  try {
    if (!req.url.startsWith('/v1/')) { res.writeHead(404); res.end('not found'); return; }
    const chunks = [];
    for await (const c of req) chunks.push(c);
    let body = Buffer.concat(chunks);
    if (req.url === '/v1/chat/completions' && req.method === 'POST') {
      try {
        const j = JSON.parse(body.toString('utf8'));
        const msgs = (j.messages || []).map(m => ({ role: m.role, contentLen: typeof m.content === 'string' ? m.content.length : m.content === null ? -1 : Array.isArray(m.content) ? m.content.length : typeof m.content, hasToolCalls: !!m.tool_calls, toolCallId: m.tool_call_id }));
        const tools = (j.tools || []).map(t => t && t.function && t.function.name);
        appendFileSync(new URL('./proxy_req.log', import.meta.url).pathname, new Date().toISOString() + ' ' + JSON.stringify({ model: j.model, keys: Object.keys(j), tool_choice: j.tool_choice, tools, messages: msgs }).slice(0, 4000) + '\n');
        if (Array.isArray(j.tools)) {
          for (const t of j.tools) {
            const p = t && t.function && t.function.parameters;
            if (p) normalizeSchema(p);
          }
        }
        writeFileSync(new URL('./proxy_last_req.json', import.meta.url).pathname, Buffer.from(JSON.stringify(j), 'utf8'));
        body = Buffer.from(JSON.stringify(j), 'utf8');
      } catch {}
    }
    const headers = {
      'content-type': req.headers['content-type'] || 'application/json',
      'accept': req.headers['accept'] || '*/*',
      'authorization': 'Bearer ' + key,
    };
    await acquireUpstreamSlot();
    const r = await fetch(UP + req.url.slice(3), {
      method: req.method,
      headers,
      body: (req.method === 'GET' || req.method === 'HEAD') ? undefined : body,
    });
    const h = {};
    r.headers.forEach((v, k) => { if (!SKIP_HEADERS.has(k)) h[k] = v; });
    res.writeHead(r.status, h);
    if (r.status < 200 || r.status >= 300) {
      const txt = await r.text().catch(() => '');
      console.log(new Date().toISOString(), req.method, req.url, '->', r.status, txt.slice(0, 600).replace(/\s+/g, ' '));
      res.end(txt);
    } else if (r.body) {
      console.log(new Date().toISOString(), req.method, req.url, '->', r.status);
      Readable.fromWeb(r.body).pipe(res);
    } else {
      console.log(new Date().toISOString(), req.method, req.url, '->', r.status);
      res.end();
    }
  } catch (e) {
    try { res.writeHead(502, { 'content-type': 'application/json' }); res.end(JSON.stringify({ error: String(e) })); } catch {}
  }
}).listen(8080, '127.0.0.1', () => console.log('nvidia proxy: http://127.0.0.1:8080 -> ' + UP));
