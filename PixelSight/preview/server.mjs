// PixelSight 预览推送服务：127.0.0.1:8011
//   /            安装页（壳 APK 下载）
//   /shell.apk   一次性安装的预览壳
//   /ui.dex      最新界面字节码（壳每 1.2 秒轮询 /version）
//   /version     当前 ui.dex 版本号
//   /health      探活
//   /upload      文件上传页（GET）/ 接收上传（POST）
//
// 用法：node preview/server.mjs
// 想让手机走局域网 IP：BIND=0.0.0.0 node preview/server.mjs

import http from "node:http";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const OUT = path.join(HERE, "out");
const PORT = Number(process.env.PORT || 8011);
const BIND = process.env.BIND || "127.0.0.1";

const file = (name) => path.join(OUT, name);
const UPLOADS = path.join(HERE, "..", "uploads");
fs.mkdirSync(UPLOADS, { recursive: true });

function safeName(raw) {
  let n = decodeURIComponent(String(raw || "upload.bin"));
  n = path.basename(n).replace(/[\x00-\x1f\\/:*?"<>|]/g, "_").trim();
  if (!n || n === "." || n === "..") n = "upload.bin";
  return n;
}

function uploadList() {
  try {
    return fs.readdirSync(UPLOADS).filter((n) => !n.startsWith(".")).map((n) => {
      const st = fs.statSync(path.join(UPLOADS, n));
      return { name: n, size: st.size, mtime: st.mtimeMs };
    }).sort((a, b) => b.mtime - a.mtime);
  } catch { return []; }
}

function uploadPage() {
  const items = uploadList().map((f) => `<li><a href="/uploads/${encodeURIComponent(f.name)}">${escapeHtml(f.name)}</a><span>${(f.size / 1024).toFixed(1)} KB</span></li>`).join("");
  return `<!doctype html><html lang="zh"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>EggyAuctionking 上传通道</title>
<style>
body{margin:0;background:#0F1115;color:#EAEFF5;font-family:system-ui,sans-serif;display:flex;justify-content:center;padding:40px 20px}
.box{max-width:560px;width:100%}
h1{font-size:20px;margin:0 0 6px}
p{color:#93A0B4;font-size:14px;line-height:1.7;margin:8px 0}
.drop{display:block;border:1.5px dashed #3A4658;border-radius:16px;padding:28px 16px;text-align:center;color:#93A0B4;margin:18px 0;cursor:pointer}
.drop input{display:none}
.btn{display:block;width:100%;padding:15px;border:0;border-radius:14px;background:linear-gradient(135deg,#4F8CFF,#2E5BFF);color:#fff;font-size:15px;font-weight:600;cursor:pointer}
textarea{width:100%;box-sizing:border-box;background:#151A21;border:1px solid #2A3340;border-radius:12px;color:#EAEFF5;padding:12px;font:14px/1.6 system-ui,sans-serif;resize:vertical}
ul{list-style:none;padding:0;margin:14px 0}
li{display:flex;justify-content:space-between;gap:12px;padding:11px 0;border-bottom:1px solid #242A34;font-size:14px}
li a{color:#7FB0FF;text-decoration:none;word-break:break-all}
li span{color:#93A0B4;white-space:nowrap}
#st{min-height:22px;font-size:13px;color:#7CE0A3}
</style></head><body><div class="box">
<h1>EggyAuctionking 上传通道</h1>
<p>选文件（可多选）或直接发文字，上传后会保存到项目 <code>uploads/</code> 目录。</p>
<label class="drop"><input id="f" type="file" multiple>点这里选文件，或把文件拖进来</label>
<button class="btn" id="go">上传文件</button>
<p style="margin-top:22px">或者发一段文字</p>
<textarea id="txt" rows="4" placeholder="材料内容或备注..."></textarea>
<button class="btn" id="gotext" style="margin-top:10px">发送文字</button>
<div id="st"></div>
<p style="margin-top:24px">已上传（${uploadList().length}）</p>
<ul id="list">${items || '<li><span>还没有上传内容</span></li>'}</ul>
</div><script>
const st=document.getElementById('st'), f=document.getElementById('f');
async function up(name, body){
  const r=await fetch('/upload?name='+encodeURIComponent(name),{method:'POST',body});
  if(!r.ok) throw new Error('HTTP '+r.status);
}
document.getElementById('go').onclick=async()=>{
  const files=[...f.files]; if(!files.length){st.textContent='先选文件';return;}
  for(const file of files){ st.textContent='上传中: '+file.name; try{ await up(file.name, file); }catch(e){ st.textContent='失败: '+file.name+' '+e.message; return; } }
  st.textContent='上传完成，正在刷新...'; location.reload();
};
document.getElementById('gotext').onclick=async()=>{
  const t=document.getElementById('txt').value; if(!t.trim()){st.textContent='先写点内容';return;}
  const name='note-'+new Date().toISOString().replace(/[:.]/g,'-')+'.txt';
  try{ await up(name, t); location.reload(); }catch(e){ st.textContent='失败: '+e.message; }
};
const drop=document.querySelector('.drop');
drop.ondragover=(e)=>{e.preventDefault();drop.style.borderColor='#4F8CFF';};
drop.ondragleave=()=>{drop.style.borderColor='#3A4658';};
drop.ondrop=(e)=>{e.preventDefault(); f.files=e.dataTransfer.files; drop.style.borderColor='#3A4658'; st.textContent='已选 '+f.files.length+' 个文件';};
f.onchange=()=>{ st.textContent='已选 '+f.files.length+' 个文件'; };
</script></body></html>`;
}

function escapeHtml(s) {
  return String(s).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
}

function version() {
  try {
    return fs.readFileSync(file("version"), "utf8").trim() || "none";
  } catch {
    return "none";
  }
}

function size(name) {
  try {
    return fs.statSync(file(name)).size;
  } catch {
    return 0;
  }
}

function uploadSize(name) {
  try {
    return fs.statSync(path.join(UPLOADS, name)).size;
  } catch {
    return 0;
  }
}

function page() {
  const v = version();
  const dexKb = (size("ui.dex") / 1024).toFixed(0);
  const apkKb = (size("shell.apk") / 1024).toFixed(0);
  const appKb = Math.max(1, Math.round(size("EggyAuctionking.apk") / 1024));
  const packKb = Math.max(1, Math.round(uploadSize("PixelSight-agent-pack.zip") / 1024));
  const taskKb = Math.max(1, Math.round(size("overlay-fix-task.tar.gz") / 1024));
  return `<!doctype html><html lang="zh"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>EggyAuctionking 预览</title>
<style>
body{margin:0;background:#0F1115;color:#EAEFF5;font-family:system-ui,sans-serif;display:flex;justify-content:center;padding:40px 20px}
.box{max-width:560px;width:100%}
h1{font-size:20px;margin:0 0 6px}
p{color:#93A0B4;font-size:14px;line-height:1.7;margin:8px 0}
a.btn{display:block;text-align:center;padding:16px;border-radius:14px;background:linear-gradient(135deg,#4F8CFF,#2E5BFF);color:#fff;text-decoration:none;font-weight:600;margin:22px 0}
code{background:#1E242D;padding:2px 6px;border-radius:6px;font-size:13px}
.kv{display:flex;justify-content:space-between;border-bottom:1px solid #242A34;padding:10px 0;font-size:14px}
.kv span:last-child{color:#93A0B4}
</style></head><body><div class="box">
<h1>EggyAuctionking 预览壳</h1>
<p>装一次就够了。之后每次改 UI，只要这边重新生成 <code>ui.dex</code>，手机上会自己换界面。</p>
<a class="btn" href="/overlay-fix-task.tar.gz" download style="background:linear-gradient(135deg,#FFB454,#FF7A3D)">下载悬浮球修复任务包 (${taskKb} KB)</a>
<a class="btn" href="/shell.apk" download>下载安装包 (${apkKb} KB)</a>
<a class="btn" href="/EggyAuctionking.apk" download style="background:linear-gradient(135deg,#B48CFF,#7A4DFF)">下载正式版 EggyAuctionking APK (${appKb} KB)</a>
<a class="btn" href="/uploads/PixelSight-agent-pack.zip?v=${encodeURIComponent(v)}" download style="background:linear-gradient(135deg,#3FBF8F,#23906A)">下载本次更新源码与子Agent提示词 (${packKb} KB)</a>
<p>源码包内含 01-UI代码（完整可编译工程）、02-识图代码、子Agent提示词，以及本机预览/工具服务补丁，可直接改名或改代码后运行 <code>bash preview/build-dex.sh</code> 重新生成。</p>
<p><a href="/upload" style="color:#7FB0FF">打开上传通道</a></p>
<div class="kv"><span>当前界面版本</span><span>${v}</span></div>
<div class="kv"><span>ui.dex 大小</span><span>${dexKb} KB</span></div>
<p>安装后打开「PixelSight 预览」即可。若显示连不上服务，确认这个页面能打开，且手机和电脑在同一网络。</p>
</div></body></html>`;
}

const server = http.createServer((req, res) => {
  const url = (req.url || "/").split("?")[0];

  if (url === "/" || url === "/index.html") {
    res.writeHead(200, { "content-type": "text/html; charset=utf-8", "cache-control": "no-store" });
    return res.end(page());
  }
  if (url === "/upload" && req.method === "GET") {
    res.writeHead(200, { "content-type": "text/html; charset=utf-8", "cache-control": "no-store" });
    return res.end(uploadPage());
  }
  if (url === "/upload" && req.method === "POST") {
    const q = new URL(req.url || "/", "http://x").searchParams;
    const name = safeName(q.get("name") || "upload.bin");
    const dest = path.join(UPLOADS, name);
    const out = fs.createWriteStream(dest);
    let bytes = 0;
    req.on("data", (c) => { bytes += c.length; if (bytes > 200 * 1024 * 1024) req.destroy(); });
    req.pipe(out);
    out.on("finish", () => {
      res.writeHead(200, { "content-type": "application/json; charset=utf-8" });
      res.end(JSON.stringify({ ok: true, name, bytes }));
    });
    out.on("error", () => { res.writeHead(500); res.end("save failed"); });
    return;
  }
  if (url.startsWith("/uploads/")) {
    const name = safeName(url.slice("/uploads/".length));
    const p = path.join(UPLOADS, name);
    if (!fs.existsSync(p)) { res.writeHead(404); return res.end("404"); }
    res.writeHead(200, { "content-type": "application/octet-stream", "cache-control": "no-store" });
    return fs.createReadStream(p).pipe(res);
  }
  if (url === "/version") {
    res.writeHead(200, { "content-type": "text/plain; charset=utf-8", "cache-control": "no-store" });
    return res.end(version());
  }
  if (url === "/health") {
    res.writeHead(200, { "content-type": "text/plain; charset=utf-8", "cache-control": "no-store" });
    return res.end("ok");
  }
  if (url === "/overlay-fix-task.tar.gz") {
    const p = file("overlay-fix-task.tar.gz");
    if (!fs.existsSync(p)) {
      res.writeHead(404, { "content-type": "text/plain; charset=utf-8" });
      return res.end("还没有 overlay-fix-task.tar.gz，任务包未生成");
    }
    const st = fs.statSync(p);
    res.writeHead(200, {
      "content-type": "application/x-gzip",
      "content-length": st.size,
      "cache-control": "no-store",
    });
    return fs.createReadStream(p).pipe(res);
  }
  if (url === "/ui.dex" || url === "/shell.apk" || url === "/EggyAuctionking.apk") {
    const name = url.slice(1);
    const p = file(name);
    if (!fs.existsSync(p)) {
      const hint = name === "EggyAuctionking.apk"
        ? "还没有正式版安装包，先跑 preview/build-formal.sh"
        : "还没有 " + name + "，先跑 preview/build-" + (name === "ui.dex" ? "dex" : "shell") + ".sh";
      res.writeHead(404, { "content-type": "text/plain; charset=utf-8" });
      return res.end(hint);
    }
    const st = fs.statSync(p);
    res.writeHead(200, {
      "content-type": "application/octet-stream",
      "content-length": st.size,
      "cache-control": "no-store",
    });
    return fs.createReadStream(p).pipe(res);
  }
  res.writeHead(404, { "content-type": "text/plain; charset=utf-8" });
  res.end("404");
});

server.listen(PORT, BIND, () => {
  console.log("PixelSight 预览服务: http://" + BIND + ":" + PORT);
  console.log("界面版本: " + version());
  console.log("手机浏览器打开上面的地址安装预览壳（只需一次）");
});
