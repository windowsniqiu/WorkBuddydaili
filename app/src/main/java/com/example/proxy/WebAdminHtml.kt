package com.example.proxy

/**
 * Self-contained offline Web Management Console served directly from the local proxy server.
 * Zero external CDN dependencies; admin token is held exclusively in JS memory (never localStorage).
 */
object WebAdminHtml {
    const val HTML: String = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0" />
<title>WorkBuddy 代理 · Web 管理后台</title>
<style>
  :root {
    --bg: #0b0f17;
    --surface: #131a26;
    --surface-high: #1b2434;
    --outline: #263248;
    --text: #f1f5f9;
    --muted: #94a3b8;
    --dim: #64748b;
    --primary: #2dd4bf;
    --primary-bg: #113838;
    --blue: #60a5fa;
    --green: #34d399;
    --green-bg: #0e352a;
    --amber: #fbbf24;
    --amber-bg: #3b2b0b;
    --red: #fb7185;
    --red-bg: #3f1622;
    --mono: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, "Liberation Mono", monospace;
    --sans: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "PingFang SC", "Microsoft YaHei", sans-serif;
  }
  @media (prefers-color-scheme: light) {
    :root {
      --bg: #f6f8fb;
      --surface: #ffffff;
      --surface-high: #eef2f7;
      --outline: #d5dde8;
      --text: #0f172a;
      --muted: #64748b;
      --dim: #94a3b8;
      --primary: #0d9488;
      --primary-bg: #ccfbf1;
      --blue: #2563eb;
      --green: #047857;
      --green-bg: #d1fae5;
      --amber: #b45309;
      --amber-bg: #fef3c7;
      --red: #be123c;
      --red-bg: #ffe4e6;
    }
  }
  * { box-sizing: border-box; }
  html, body {
    margin: 0; padding: 0; background: var(--bg); color: var(--text);
    font-family: var(--sans); font-size: 14px; line-height: 1.5;
    -webkit-font-smoothing: antialiased;
  }
  .hidden { display: none !important; }
  .container { max-width: 1200px; margin: 0 auto; padding: 18px; }
  header {
    display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between;
    gap: 12px; padding: 14px 18px; background: var(--surface);
    border: 1px solid var(--outline); border-radius: 16px; margin-bottom: 16px;
  }
  .brand { display: flex; align-items: center; gap: 12px; }
  .brand-dot {
    width: 12px; height: 12px; border-radius: 99px; background: var(--green);
    box-shadow: 0 0 12px rgba(52, 211, 153, 0.7); animation: pulse 2s infinite;
  }
  @keyframes pulse { 0%, 100% { opacity: 1; } 50% { opacity: 0.45; } }
  .brand h1 { margin: 0; font-size: 17px; font-weight: 700; letter-spacing: -0.02em; }
  .brand small { color: var(--muted); font-family: var(--mono); font-size: 12px; }
  .btn {
    border: 1px solid var(--outline); background: var(--surface-high); color: var(--text);
    padding: 8px 12px; border-radius: 10px; font-size: clamp(11.5px, 2.8vw, 13px); font-weight: 600;
    cursor: pointer; transition: all 0.15s ease; display: inline-flex; align-items: center; gap: 6px;
    white-space: nowrap;
  }
  .btn:hover { border-color: var(--primary); background: #212c40; }
  .btn-primary { background: var(--primary); color: #042f2e; border-color: var(--primary); }
  .btn-primary:hover { background: #5eead4; }
  .btn-danger { color: var(--red); border-color: rgba(251, 113, 133, 0.35); background: var(--red-bg); }
  .btn-danger:hover { border-color: var(--red); }
  .btn-sm { padding: 5px 9px; font-size: 12px; border-radius: 8px; }
  .actions { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }

  /* Login screen */
  .login-wrap {
    min-height: 100vh; display: flex; align-items: center; justify-content: center; padding: 20px;
  }
  .login-card {
    width: 100%; max-width: 400px; background: var(--surface); border: 1px solid var(--outline);
    border-radius: 20px; padding: 28px; box-shadow: 0 20px 60px rgba(0, 0, 0, 0.45);
  }
  .login-card h2 { margin: 0 0 6px; font-size: 20px; }
  .login-card p { margin: 0 0 18px; color: var(--muted); font-size: 13px; }
  input[type="password"], input[type="text"], textarea {
    width: 100%; background: var(--bg); color: var(--text); border: 1px solid var(--outline);
    border-radius: 10px; padding: 10px 12px; font-family: var(--mono); font-size: 13px; outline: none;
  }
  input:focus, textarea:focus { border-color: var(--primary); }
  .error-banner {
    background: var(--red-bg); color: var(--red); border: 1px solid rgba(251, 113, 133, 0.4);
    border-radius: 10px; padding: 9px 12px; font-size: 12px; margin-bottom: 12px;
  }

  /* Grid & Cards */
  .kpi-grid {
    display: grid; grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
    gap: 12px; margin-bottom: 16px;
  }
  .card {
    background: var(--surface); border: 1px solid var(--outline); border-radius: 16px;
    padding: 16px; margin-bottom: 16px;
  }
  .kpi {
    background: var(--surface); border: 1px solid var(--outline); border-radius: 14px; padding: 14px;
  }
  .kpi-label { color: var(--muted); font-size: 12px; margin-bottom: 4px; }
  .kpi-value { font-size: clamp(19px, 4.5vw, 24px); font-weight: 700; font-family: var(--mono); letter-spacing: -0.02em; }
  .kpi-sub { font-size: 11px; color: var(--dim); margin-top: 2px; font-family: var(--mono); }
  .c-teal { color: var(--primary); }
  .c-green { color: var(--green); }
  .c-blue { color: var(--blue); }
  .c-amber { color: var(--amber); }
  .c-red { color: var(--red); }

  .card-header {
    display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between;
    gap: 10px; margin-bottom: 12px;
  }
  .card-title { margin: 0; font-size: 15px; font-weight: 700; }

  .two-col {
    display: grid; grid-template-columns: 1.2fr 1fr; gap: 16px; margin-bottom: 16px;
  }
  @media (max-width: 860px) { .two-col { grid-template-columns: 1fr; } }

  /* Upload zone */
  .dropzone {
    border: 1.5px dashed var(--outline); border-radius: 14px; padding: 20px; text-align: center;
    background: rgba(11, 15, 23, 0.55); transition: all 0.15s ease; cursor: pointer;
  }
  .dropzone.dragover { border-color: var(--primary); background: rgba(45, 212, 191, 0.08); }
  .dropzone strong { color: var(--primary); }
  .dropzone p { margin: 6px 0 0; color: var(--muted); font-size: 12px; }
  textarea { min-height: 92px; resize: vertical; margin-top: 10px; }

  /* Sparkline */
  .spark-box { width: 100%; height: 96px; display: block; }

  /* Pills & Badges */
  .chip {
    border: 1px solid var(--outline); background: var(--bg); color: var(--muted);
    padding: 5px 10px; border-radius: 99px; font-size: 12px; cursor: pointer;
  }
  .chip.active { background: var(--primary-bg); color: var(--primary); border-color: var(--primary); }
  .badge {
    display: inline-block; padding: 2px 8px; border-radius: 99px; font-size: 11px;
    font-weight: 600; font-family: var(--mono); white-space: nowrap;
  }
  .b-ACTIVE { background: var(--green-bg); color: var(--green); }
  .b-COOLDOWN { background: var(--amber-bg); color: var(--amber); }
  .b-EXPIRED, .b-INVALID { background: var(--red-bg); color: var(--red); }
  .b-DISABLED { background: #1e293b; color: var(--muted); }
  .b-INFO { background: rgba(96, 165, 250, 0.16); color: var(--blue); }
  .b-WARN { background: var(--amber-bg); color: var(--amber); }
  .b-ERROR { background: var(--red-bg); color: var(--red); }

  /* Table */
  .table-wrap { overflow-x: auto; }
  table { width: 100%; border-collapse: collapse; min-width: 680px; }
  th, td {
    text-align: left; padding: 9px 10px; border-bottom: 1px solid var(--outline);
    font-size: 12.5px; vertical-align: middle;
  }
  th { color: var(--muted); font-weight: 600; font-size: 11.5px; white-space: nowrap; }
  td.mono { font-family: var(--mono); }
  .err-text { color: var(--red); font-size: 11px; max-width: 240px; word-break: break-word; }

  /* Logs */
  .log-console {
    background: var(--bg); border: 1px solid var(--outline); border-radius: 12px;
    height: 320px; overflow-y: auto; padding: 10px; font-family: var(--mono); font-size: 12px;
  }
  .log-row {
    display: flex; flex-wrap: wrap; gap: 8px; padding: 5px 6px;
    border-bottom: 1px solid rgba(38, 50, 72, 0.45); align-items: baseline;
  }
  .log-row:last-child { border-bottom: none; }
  .log-ts { color: var(--dim); font-size: 11px; flex-shrink: 0; }
  .log-path { color: var(--primary); }
  .log-msg { color: var(--text); word-break: break-word; flex: 1; min-width: 180px; }

  .toast {
    position: fixed; right: 20px; bottom: 20px; background: var(--surface-high);
    color: var(--text); border: 1px solid var(--primary); border-radius: 12px;
    padding: 11px 16px; font-size: 13px; box-shadow: 0 12px 30px rgba(0, 0, 0, 0.5);
    z-index: 999; max-width: 380px;
  }
  .toast.err { border-color: var(--red); color: var(--red); }
</style>
</head>
<body>

<div id="loginView" class="login-wrap">
  <div class="login-card">
    <h2>WorkBuddy 代理 · Web 管理后台</h2>
    <p>请输入手机 App「设置 → Web 后台密码」中显示的管理密码以访问令牌池与实时日志。</p>
    <div id="loginErr" class="error-banner hidden"></div>
    <form id="loginForm">
      <input id="adminPassInput" type="password" placeholder="输入管理密码" autocomplete="off" required />
      <div style="height:12px"></div>
      <button class="btn btn-primary" style="width:100%;justify-content:center" type="submit">登录控制台</button>
    </form>
  </div>
</div>

<div id="appView" class="container hidden">
  <header>
    <div class="brand">
      <div class="brand-dot"></div>
      <div>
        <h1>WorkBuddy 反向代理后台</h1>
        <small id="uptimeLabel">运行时长: 0s · SSE 实时日志已连接</small>
      </div>
    </div>
    <div class="actions">
      <button class="btn" id="btnRefresh">刷新数据</button>
      <button class="btn btn-danger" id="btnLogout">退出登录</button>
    </div>
  </header>

  <section class="kpi-grid">
    <div class="kpi"><div class="kpi-label">总转发请求</div><div class="kpi-value c-teal" id="kTotalReq">0</div><div class="kpi-sub" id="kRetried">重试 0 次</div></div>
    <div class="kpi"><div class="kpi-label">请求成功率</div><div class="kpi-value c-green" id="kSuccessRate">100%</div><div class="kpi-sub" id="kOkFail">成功 0 / 失败 0</div></div>
    <div class="kpi"><div class="kpi-label">活跃 Token</div><div class="kpi-value c-blue" id="kActiveTok">0</div><div class="kpi-sub" id="kTotalTok">共 0 个</div></div>
    <div class="kpi"><div class="kpi-label">WorkBuddy 总余额</div><div class="kpi-value c-teal" id="kTotalBalance">-</div><div class="kpi-sub" id="kBalanceSub">点击刷新余额查询</div></div>
    <div class="kpi"><div class="kpi-label">冷却 / 异常</div><div class="kpi-value c-amber" id="kAbnormalTok">0 / 0</div><div class="kpi-sub" id="kDisabledTok">已停用 0</div></div>
    <div class="kpi"><div class="kpi-label">平均延迟</div><div class="kpi-value" id="kLatency">0ms</div><div class="kpi-sub" id="kLastTok">最近分发: -</div></div>
  </section>

  <div class="two-col">
    <section class="card" style="margin-bottom:0">
      <div class="card-header">
        <h3 class="card-title">上传 / 更新 access_token 文件</h3>
        <span style="color:var(--dim);font-size:12px">支持 JSON / JSON 数组 / TXT / ENV / CSV</span>
      </div>
      <div id="dropzone" class="dropzone">
        <input id="fileInput" type="file" multiple accept=".json,.txt,.env,.info,.csv,.log,*/*" class="hidden" />
        <div>拖拽文件到此处，或 <strong>点击选择文件</strong></div>
        <p>支持批量上传；同一 Token 或同一 UID 会自动原地更新并恢复可用状态</p>
      </div>
      <textarea id="pasteBox" placeholder="也可以在此粘贴 access_token（单行一个、label:token 或完整 JSON 内容）..."></textarea>
      <div class="actions" style="margin-top:10px;justify-content:space-between">
        <button class="btn" id="btnBrowserLogin">浏览器登录 WorkBuddy</button>
        <button class="btn btn-primary" id="btnPasteImport">解析并导入文本</button>
      </div>
      <div id="browserLoginStatus" class="hidden" style="margin-top:10px;font-size:12px;color:var(--muted)"></div>
    </section>

    <section class="card" style="margin-bottom:0">
      <div class="card-header">
        <h3 class="card-title">近 60 秒转发流量趋势</h3>
        <span class="badge b-INFO" id="streamBadge">实时监控</span>
      </div>
      <svg id="sparkSvg" class="spark-box" viewBox="0 0 400 100" preserveAspectRatio="none"></svg>
      <div style="margin-top:14px;color:var(--muted);font-size:12px">
        <div>OpenAI 兼容端点：<code style="font-family:var(--mono);color:var(--primary)" id="epV1">/v1/chat/completions</code></div>
        <div style="margin-top:4px">上游目标地址：<code style="font-family:var(--mono);color:var(--text)" id="epUpstream">-</code></div>
      </div>
    </section>
  </div>

  <div style="height:16px"></div>

  <section class="card">
    <div class="card-header">
      <h3 class="card-title">Token 池监控与轮询状态</h3>
      <div class="actions">
        <button class="btn btn-sm" id="btnBalanceAll">刷新余额</button>
        <button class="btn btn-sm" id="btnProbeAll">批量健康检测</button>
        <button class="btn btn-sm" id="btnResetAll">一键恢复异常</button>
        <button class="btn btn-sm btn-danger" id="btnClearInvalid">清理失效/过期</button>
      </div>
    </div>
    <div class="actions" style="margin-bottom:10px">
      <input id="tokSearch" type="text" placeholder="搜索标签 / UID / 备注..." style="max-width:240px" />
      <button class="chip active" data-tfilter="ALL">全部</button>
      <button class="chip" data-tfilter="ACTIVE">活跃</button>
      <button class="chip" data-tfilter="COOLDOWN">冷却中</button>
      <button class="chip" data-tfilter="EXPIRED">过期</button>
      <button class="chip" data-tfilter="INVALID">失效</button>
      <button class="chip" data-tfilter="DISABLED">停用</button>
    </div>
    <div class="table-wrap">
      <table>
        <thead>
          <tr>
            <th>标签 / UID</th>
            <th>脱敏凭据</th>
            <th>状态</th>
            <th>余额</th>
            <th>请求 (成/败)</th>
            <th>平均延迟</th>
            <th>最近错误</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody id="tokTbody"></tbody>
      </table>
    </div>
  </section>

  <section class="card">
    <div class="card-header">
      <h3 class="card-title">实时运行日志</h3>
      <div class="actions">
        <button class="chip active" data-lfilter="ALL">全部</button>
        <button class="chip" data-lfilter="INFO">INFO</button>
        <button class="chip" data-lfilter="WARN">WARN</button>
        <button class="chip" data-lfilter="ERROR">ERROR</button>
        <button class="btn btn-sm btn-danger" id="btnClearLogs">清空日志</button>
      </div>
    </div>
    <div id="logConsole" class="log-console"></div>
  </section>
</div>

<div id="toast" class="toast hidden"></div>

<script>
(() => {
  let adminToken = "";
  let tokensCache = [];
  let logsCache = [];
  let tokFilter = "ALL";
  let logFilter = "ALL";
  let pollTimer = null;
  let sseAbort = null;

  const $ = (id) => document.getElementById(id);
  const esc = (s) => String(s == null ? "" : s)
    .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;").replace(/'/g, "&#39;");

  function toast(msg, isErr = false) {
    const el = $("toast");
    el.textContent = msg;
    el.className = isErr ? "toast err" : "toast";
    el.classList.remove("hidden");
    clearTimeout(window.__toastTimer);
    window.__toastTimer = setTimeout(() => el.classList.add("hidden"), 3600);
  }

  async function api(path, options = {}) {
    const headers = Object.assign({}, options.headers || {});
    if (adminToken) headers["Authorization"] = "Bearer " + adminToken;
    const resp = await fetch(path, Object.assign({}, options, { headers }));
    if (resp.status === 401) {
      logout("密码无效或会话已失效，请重新登录");
      throw new Error("Unauthorized");
    }
    const text = await resp.text();
    let data = {};
    try { data = text ? JSON.parse(text) : {}; } catch (_) {}
    if (!resp.ok) throw new Error(data.error || ("HTTP " + resp.status));
    return data;
  }

  function logout(errMsg) {
    adminToken = "";
    if (pollTimer) { clearInterval(pollTimer); pollTimer = null; }
    if (sseAbort) { sseAbort.abort(); sseAbort = null; }
    $("appView").classList.add("hidden");
    $("loginView").classList.remove("hidden");
    if (errMsg) {
      $("loginErr").textContent = errMsg;
      $("loginErr").classList.remove("hidden");
    } else {
      $("loginErr").classList.add("hidden");
    }
  }

  $("loginForm").addEventListener("submit", async (e) => {
    e.preventDefault();
    const pass = $("adminPassInput").value.trim();
    if (!pass) return;
    adminToken = pass;
    try {
      await api("/admin/api/auth", { method: "POST" });
      $("adminPassInput").value = "";
      $("loginErr").classList.add("hidden");
      $("loginView").classList.add("hidden");
      $("appView").classList.remove("hidden");
      await refreshAll();
      startLiveUpdates();
    } catch (err) {
      adminToken = "";
      $("loginErr").textContent = "验证失败，请核对 App 中的 Web 后台密码";
      $("loginErr").classList.remove("hidden");
    }
  });

  $("btnLogout").addEventListener("click", () => logout(""));
  $("btnRefresh").addEventListener("click", () => refreshAll().catch((e) => toast(e.message, true)));

  function fmtUptime(sec) {
    const h = Math.floor(sec / 3600);
    const m = Math.floor((sec % 3600) / 60);
    const s = sec % 60;
    return (h > 0 ? h + "h " : "") + (m > 0 || h > 0 ? m + "m " : "") + s + "s";
  }

  function renderSparkline(buckets) {
    const svg = $("sparkSvg");
    const arr = Array.isArray(buckets) && buckets.length ? buckets : new Array(20).fill(0);
    const max = Math.max(1, ...arr);
    const w = 400, h = 100, pad = 6;
    const pts = arr.map((v, i) => {
      const x = (i / Math.max(1, arr.length - 1)) * w;
      const y = h - pad - ((v / max) * (h - pad * 2));
      return x.toFixed(1) + "," + y.toFixed(1);
    });
    const area = "0," + h + " " + pts.join(" ") + " " + w + "," + h;
    svg.innerHTML =
      '<defs><linearGradient id="sg" x1="0" y1="0" x2="0" y2="1">' +
      '<stop offset="0%" stop-color="#2dd4bf" stop-opacity="0.35"/>' +
      '<stop offset="100%" stop-color="#2dd4bf" stop-opacity="0.02"/>' +
      '</linearGradient></defs>' +
      '<polygon points="' + area + '" fill="url(#sg)"/>' +
      '<polyline points="' + pts.join(" ") + '" fill="none" stroke="#2dd4bf" stroke-width="2.5" stroke-linejoin="round" stroke-linecap="round"/>';
  }

  function renderStats(data) {
    $("kTotalReq").textContent = data.totalRequests ?? 0;
    $("kRetried").textContent = "重试 " + (data.retriedRequests ?? 0) + " 次";
    $("kSuccessRate").textContent = Number(data.successRatePercent ?? 100).toFixed(1) + "%";
    $("kOkFail").textContent = "成功 " + (data.successRequests ?? 0) + " / 失败 " + (data.failedRequests ?? 0);
    $("kActiveTok").textContent = data.activeTokens ?? 0;
    $("kTotalTok").textContent = "共 " + (data.totalTokens ?? 0) + " 个";
    const balCount = Number(data.balanceCheckedCount ?? 0);
    if (balCount > 0) {
      $("kTotalBalance").textContent = fmtCredits(data.totalBalanceRemain ?? 0);
      const cap = Number(data.totalBalanceCapacity ?? 0);
      $("kBalanceSub").textContent = (cap > 0 ? "总额度 " + fmtCredits(cap) + " · " : "") + "已查 " + balCount + " 个";
    } else {
      $("kTotalBalance").textContent = "-";
      $("kBalanceSub").textContent = "点击刷新余额查询";
    }
    $("kAbnormalTok").textContent = (data.cooldownTokens ?? 0) + " / " + ((data.expiredTokens ?? 0) + (data.invalidTokens ?? 0));
    $("kDisabledTok").textContent = "已停用 " + (data.disabledTokens ?? 0);
    $("kLatency").textContent = (data.avgLatencyMs ?? 0) + "ms";
    $("kLastTok").textContent = "最近分发: " + (data.lastDispatchTokenLabel || "-");
    $("uptimeLabel").textContent = "运行时长: " + fmtUptime(data.uptimeSeconds ?? 0) + " · 端口: " + (data.port ?? "-");
    $("epV1").textContent = location.origin + "/v1/chat/completions";
    $("epUpstream").textContent = data.upstreamBaseUrl || "-";
    renderSparkline(data.recentBuckets);
  }

  function fmtCredits(v) {
    const n = Number(v || 0);
    if (!Number.isFinite(n)) return "0";
    if (Math.abs(n - Math.round(n)) < 0.005) return String(Math.round(n));
    return n.toFixed(2).replace(/\.?0+$/, "");
  }

  function statusLabel(st) {
    return ({ ACTIVE: "活跃", COOLDOWN: "冷却中", EXPIRED: "过期", INVALID: "失效", DISABLED: "停用" })[st] || st;
  }

  function renderTokens() {
    const q = $("tokSearch").value.trim().toLowerCase();
    const rows = tokensCache.filter((t) => {
      if (tokFilter !== "ALL" && t.status !== tokFilter) return false;
      if (q && !(String(t.label).toLowerCase().includes(q) || String(t.uid || "").toLowerCase().includes(q) || String(t.sourceFile || "").toLowerCase().includes(q))) {
        return false;
      }
      return true;
    });
    const tbody = $("tokTbody");
    if (!rows.length) {
      tbody.innerHTML = '<tr><td colspan="8" style="text-align:center;color:var(--dim);padding:24px">暂无匹配的 Token，请先上传或导入 access_token 文件</td></tr>';
      return;
    }
    tbody.innerHTML = rows.map((t) => {
      const uidLine = t.uid ? '<div style="color:var(--dim);font-size:11px;font-family:var(--mono)">UID: ' + esc(t.uid) + '</div>' : '';
      let balHtml = '<span style="color:var(--dim)">-</span>';
      if (t.balanceOk === true) {
        const expLine = t.balanceExpire ? '<div style="color:var(--dim);font-size:11px;font-family:var(--mono)">至 ' + esc(t.balanceExpire) + '</div>' : '';
        balHtml = '<div style="color:var(--primary);font-weight:600;font-family:var(--mono)">' + esc(t.balanceSummary || fmtCredits(t.balanceRemain)) + '</div>' + expLine;
      } else if (t.balanceError) {
        balHtml = '<span style="color:var(--amber);font-size:11px">' + esc(t.balanceError) + '</span>';
      }
      return '<tr>' +
        '<td><div style="font-weight:600">' + esc(t.label) + '</div>' + uidLine + '</td>' +
        '<td class="mono">' + esc(t.maskedToken) + '</td>' +
        '<td><span class="badge b-' + esc(t.status) + '">' + esc(statusLabel(t.status)) + '</span></td>' +
        '<td>' + balHtml + '</td>' +
        '<td class="mono">' + t.totalRequests + ' (' + t.successCount + '/' + t.failureCount + ')</td>' +
        '<td class="mono">' + t.avgLatencyMs + 'ms</td>' +
        '<td class="err-text">' + esc(t.lastError || "-") + '</td>' +
        '<td><div class="actions">' +
          '<button class="btn btn-sm" data-act="toggle" data-id="' + t.id + '" data-en="' + (!t.enabled) + '">' + (t.enabled ? "停用" : "启用") + '</button>' +
          '<button class="btn btn-sm" data-act="balance" data-id="' + t.id + '">查余额</button>' +
          '<button class="btn btn-sm" data-act="probe" data-id="' + t.id + '">检测</button>' +
          '<button class="btn btn-sm" data-act="reset" data-id="' + t.id + '">恢复</button>' +
          '<button class="btn btn-sm btn-danger" data-act="del" data-id="' + t.id + '">删除</button>' +
        '</div></td></tr>';
    }).join("");
  }

  function fmtTime(ms) {
    const d = new Date(ms || Date.now());
    return d.toTimeString().slice(0, 8);
  }

  function renderLogs() {
    const el = $("logConsole");
    const filtered = logsCache.filter((l) => logFilter === "ALL" || l.level === logFilter);
    if (!filtered.length) {
      el.innerHTML = '<div style="color:var(--dim);text-align:center;padding:30px">暂无符合筛选条件的运行日志</div>';
      return;
    }
    el.innerHTML = filtered.slice(0, 200).map((l) => {
      const route = l.path ? '<span class="log-path">' + esc((l.method ? l.method + " " : "") + l.path) + '</span>' : '';
      const code = l.statusCode > 0 ? '<span class="badge ' + (l.statusCode < 400 ? "b-ACTIVE" : (l.statusCode < 500 ? "b-WARN" : "b-ERROR")) + '">' + l.statusCode + '</span>' : '';
      const lat = l.latencyMs > 0 ? '<span style="color:var(--dim)">' + l.latencyMs + 'ms</span>' : '';
      const tok = l.tokenLabel ? '<span style="color:var(--blue)">[' + esc(l.tokenLabel) + ']</span>' : '';
      return '<div class="log-row">' +
        '<span class="log-ts">' + esc(fmtTime(l.timestampMs)) + '</span>' +
        '<span class="badge b-' + esc(l.level) + '">' + esc(l.level) + '</span>' +
        route + code + lat + tok +
        '<span class="log-msg">' + esc(l.message) + '</span></div>';
    }).join("");
  }

  async function refreshAll() {
    const [stats, tokens, logs] = await Promise.all([
      api("/admin/api/stats"),
      api("/admin/api/tokens"),
      api("/admin/api/logs?limit=150")
    ]);
    renderStats(stats);
    tokensCache = tokens.tokens || [];
    renderTokens();
    logsCache = logs.logs || [];
    renderLogs();
  }

  function startLiveUpdates() {
    if (pollTimer) clearInterval(pollTimer);
    pollTimer = setInterval(async () => {
      try {
        const stats = await api("/admin/api/stats");
        renderStats(stats);
      } catch (_) {}
    }, 2500);

    connectLogStream();
  }

  async function connectLogStream() {
    if (sseAbort) sseAbort.abort();
    sseAbort = new AbortController();
    try {
      const resp = await fetch("/admin/api/logs/stream", {
        headers: { "Authorization": "Bearer " + adminToken },
        signal: sseAbort.signal
      });
      if (!resp.ok || !resp.body) throw new Error("stream unavailable");
      $("streamBadge").textContent = "SSE 实时推送中";
      $("streamBadge").className = "badge b-ACTIVE";
      const reader = resp.body.getReader();
      const decoder = new TextDecoder();
      let buf = "";
      while (true) {
        const { value, done } = await reader.read();
        if (done) break;
        buf += decoder.decode(value, { stream: true });
        let idx;
        while ((idx = buf.indexOf("\n\n")) >= 0) {
          const chunk = buf.slice(0, idx);
          buf = buf.slice(idx + 2);
          const line = chunk.split("\n").find((ln) => ln.startsWith("data:"));
          if (!line) continue;
          try {
            const logItem = JSON.parse(line.slice(5).trim());
            logsCache.unshift(logItem);
            if (logsCache.length > 250) logsCache.length = 250;
            renderLogs();
          } catch (_) {}
        }
      }
    } catch (e) {
      if (e.name === "AbortError") return;
      $("streamBadge").textContent = "轮询回退";
      $("streamBadge").className = "badge b-WARN";
      setTimeout(() => { if (adminToken) connectLogStream(); }, 4000);
    }
  }

  // Upload handlers
  const dz = $("dropzone");
  const fi = $("fileInput");
  dz.addEventListener("click", () => fi.click());
  dz.addEventListener("dragover", (e) => { e.preventDefault(); dz.classList.add("dragover"); });
  dz.addEventListener("dragleave", () => dz.classList.remove("dragover"));
  dz.addEventListener("drop", (e) => {
    e.preventDefault();
    dz.classList.remove("dragover");
    if (e.dataTransfer.files && e.dataTransfer.files.length) uploadFiles(e.dataTransfer.files);
  });
  fi.addEventListener("change", () => {
    if (fi.files && fi.files.length) uploadFiles(fi.files);
    fi.value = "";
  });

  async function uploadFiles(fileList) {
    const fd = new FormData();
    for (const f of fileList) fd.append("files", f, f.name);
    try {
      const res = await api("/admin/api/tokens/upload", { method: "POST", body: fd });
      toast("导入成功：新增 " + res.addedCount + "，更新 " + res.updatedCount + "，跳过 " + res.skippedCount);
      await refreshAll();
    } catch (err) {
      toast("上传失败：" + err.message, true);
    }
  }

  $("btnPasteImport").addEventListener("click", async () => {
    const text = $("pasteBox").value.trim();
    if (!text) return toast("请先粘贴 token 或 JSON 内容", true);
    try {
      const res = await api("/admin/api/tokens/import", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ content: text, sourceFile: "web_paste.txt" })
      });
      $("pasteBox").value = "";
      toast("解析完成：新增 " + res.addedCount + "，更新 " + res.updatedCount + "，跳过 " + res.skippedCount);
      await refreshAll();
    } catch (err) {
      toast("导入失败：" + err.message, true);
    }
  });

  // Token actions
  $("tokTbody").addEventListener("click", async (e) => {
    const btn = e.target.closest("button[data-act]");
    if (!btn) return;
    const act = btn.dataset.act;
    const id = btn.dataset.id;
    try {
      if (act === "toggle") {
        await api("/admin/api/tokens/" + id + "/toggle", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ enabled: btn.dataset.en === "true" })
        });
      } else if (act === "balance") {
        const res = await api("/admin/api/tokens/" + id + "/balance", { method: "POST" });
        toast(res.ok ? ("余额：" + (res.balanceSummary || fmtCredits(res.balanceRemain))) : (res.error || "查询失败"), !res.ok);
      } else if (act === "probe") {
        const res = await api("/admin/api/tokens/" + id + "/probe", { method: "POST" });
        toast(res.message, !res.ok);
      } else if (act === "reset") {
        await api("/admin/api/tokens/" + id + "/reset", { method: "POST" });
        toast("已恢复该 Token");
      } else if (act === "del") {
        if (!confirm("确定删除此 Token 吗？")) return;
        await api("/admin/api/tokens/" + id, { method: "DELETE" });
        toast("已删除");
      }
      await refreshAll();
    } catch (err) {
      toast(err.message, true);
    }
  });

  $("btnBalanceAll").addEventListener("click", async () => {
    toast("正在查询所有账号余额...");
    try {
      const res = await api("/admin/api/tokens/balance", { method: "POST" });
      toast("余额查询完成：" + (res.okCount ?? 0) + " 成功 / " + (res.failCount ?? 0) + " 失败");
      await refreshAll();
    } catch (err) { toast(err.message, true); }
  });
  $("btnProbeAll").addEventListener("click", async () => {
    toast("正在批量检测活跃 Token...");
    try {
      const res = await api("/admin/api/tokens/probe", { method: "POST" });
      toast("检测完成：" + res.okCount + " 可用 / " + res.failCount + " 异常");
      await refreshAll();
    } catch (err) { toast(err.message, true); }
  });
  $("btnResetAll").addEventListener("click", async () => {
    try {
      const res = await api("/admin/api/tokens/batch/reset", { method: "POST" });
      toast("已恢复 " + res.count + " 个 Token");
      await refreshAll();
    } catch (err) { toast(err.message, true); }
  });
  $("btnClearInvalid").addEventListener("click", async () => {
    if (!confirm("确定清理所有过期与失效 Token 吗？")) return;
    try {
      const res = await api("/admin/api/tokens/batch/clear-invalid", { method: "POST" });
      toast("已清理 " + res.count + " 个 Token");
      await refreshAll();
    } catch (err) { toast(err.message, true); }
  });
  $("btnClearLogs").addEventListener("click", async () => {
    try {
      await api("/admin/api/logs/clear", { method: "POST" });
      logsCache = [];
      renderLogs();
      toast("日志已清空");
    } catch (err) { toast(err.message, true); }
  });

  // Browser Login for WorkBuddy
  let loginPollTimer = null;
  function stopLoginPoll() {
    if (loginPollTimer) { clearInterval(loginPollTimer); loginPollTimer = null; }
  }
  $("btnBrowserLogin").addEventListener("click", async () => {
    const statusEl = $("browserLoginStatus");
    stopLoginPoll();
    statusEl.classList.remove("hidden");
    statusEl.textContent = "正在创建 WorkBuddy 浏览器登录会话...";
    try {
      const res = await api("/admin/api/browser-login/start", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({})
      });
      if (res.authUrl && (res.authUrl.startsWith("https://") || res.authUrl.startsWith("http://127.0.0.1") || res.authUrl.startsWith("http://localhost"))) {
        window.open(res.authUrl, "_blank", "noopener,noreferrer");
        statusEl.innerHTML = '已发起登录，若未自动弹出请 <a href="' + esc(res.authUrl) + '" target="_blank" rel="noopener noreferrer" style="color:var(--primary)">点击此处打开登录页</a>，完成后自动入库...';
      }
      loginPollTimer = setInterval(async () => {
        try {
          const st = await api("/admin/api/browser-login/status");
          if (st.status === "success") {
            stopLoginPoll();
            statusEl.textContent = "登录成功：" + (st.accountLabel || "") + " (" + (st.maskedToken || "") + ")";
            toast("浏览器登录成功，已自动加入号池");
            await refreshAll();
          } else if (st.status === "failed") {
            stopLoginPoll();
            statusEl.textContent = "登录失败：" + (st.message || "未知错误");
          }
        } catch (_) {}
      }, 2000);
    } catch (err) {
      statusEl.textContent = "发起失败：" + err.message;
      toast("发起浏览器登录失败：" + err.message, true);
    }
  });

  $("tokSearch").addEventListener("input", renderTokens);
  document.querySelectorAll("[data-tfilter]").forEach((el) => el.addEventListener("click", () => {
    document.querySelectorAll("[data-tfilter]").forEach((c) => c.classList.remove("active"));
    el.classList.add("active");
    tokFilter = el.dataset.tfilter;
    renderTokens();
  }));
  document.querySelectorAll("[data-lfilter]").forEach((el) => el.addEventListener("click", () => {
    document.querySelectorAll("[data-lfilter]").forEach((c) => c.classList.remove("active"));
    el.classList.add("active");
    logFilter = el.dataset.lfilter;
    renderLogs();
  }));
})();
</script>
</body>
</html>
"""
}
