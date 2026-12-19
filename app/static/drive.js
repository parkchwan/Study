// 드라이브 방식: 구글 로그인(드라이브 읽기 전용) + 처음 설정 화면 + 서비스 워커 준비.
// 실제 파일 받기는 서비스 워커(drive-sw.js)가 함. 여기서는 로그인 열쇠를 받아 IndexedDB 에 넣어 줌.
// 열쇠는 1시간짜리 → 끝나 갈 때 화면을 누르는 순간(검색·넘기기 등) 자동으로 새로 받음 (창이 잠깐 깜빡일 수 있음).
const DRIVE = (() => {
  const SCOPE = "https://www.googleapis.com/auth/drive.readonly";
  const LS = "drive_cfg", CONNECTED = "drive_connected";
  const lsGet = k => { try { return localStorage.getItem(k); } catch (e) { return null; } };
  const lsSet = (k, v) => { try { v == null ? localStorage.removeItem(k) : localStorage.setItem(k, v); } catch (e) {} };

  let _db = null;
  function idb() {
    return _db || (_db = new Promise((ok, no) => {
      const r = indexedDB.open("drive-index", 1);
      r.onupgradeneeded = () => r.result.createObjectStore("kv");
      r.onsuccess = () => ok(r.result);
      r.onerror = () => { _db = null; no(r.error); };
    }));
  }
  async function kvGet(k) {
    const db = await idb();
    return new Promise((ok, no) => { const q = db.transaction("kv").objectStore("kv").get(k); q.onsuccess = () => ok(q.result); q.onerror = () => no(q.error); });
  }
  async function kvSet(k, v) {
    const db = await idb();
    return new Promise((ok, no) => { const tx = db.transaction("kv", "readwrite"); tx.objectStore("kv").put(v, k); tx.oncomplete = () => ok(); tx.onerror = () => no(tx.error); });
  }

  let cfg = (() => { try { return JSON.parse(lsGet(LS) || "{}") || {}; } catch (e) { return {}; } })();
  let tc = null, pending = false, lastAsk = 0, tok = null, onConnect = null, gisP = null;
  // 원본 열기 방식: "" 앱 안 PDF 보기 | "fastpdf" 빠른PDF 앱 | "custom" 직접 넣은 링크 (예전 설정: 링크만 있으면 custom)
  const pdfMode = () => (cfg.pdfMode != null ? cfg.pdfMode : (cfg.pdfApp ? "custom" : ""));
  const swCfg = () => ({ folder: cfg.folder || "_drive_index_site", api: cfg.api || "" });
  async function saveCfg(c) {
    const changed = JSON.stringify(swCfg()) !== JSON.stringify({ folder: c.folder || "_drive_index_site", api: c.api || "" });
    cfg = c;
    lsSet(LS, JSON.stringify(c));
    await kvSet("cfg", swCfg());
    if (changed && navigator.serviceWorker && navigator.serviceWorker.controller)
      navigator.serviceWorker.controller.postMessage({ type: "drive-cfg" });
  }

  // ── 화면 (아래쪽 알림 막대 + 설정 창) ──
  const css = `
  #dvBar{position:fixed;left:0;right:0;top:0;z-index:100;display:flex;gap:8px;align-items:center;flex-wrap:wrap;
    padding:calc(10px + env(safe-area-inset-top)) 14px 10px;background:#1d4ed8;color:#fff;font-size:15px;
    box-shadow:0 2px 12px rgba(0,0,0,.35)}
  #dvBar span{flex:1;min-width:160px}
  #dvBar button{padding:8px 14px;border-radius:8px;border:0;background:#fff;color:#1d4ed8;font-weight:600;font-size:14px}
  #dvBar .x{background:transparent;color:#fff;border:1px solid rgba(255,255,255,.5);font-weight:400}
  #dvSet{position:fixed;inset:0;z-index:60;background:rgba(0,0,0,.55);display:flex;align-items:center;justify-content:center;padding:16px}
  #dvSet .box{background:var(--panel,#fff);color:var(--text,#111);border-radius:12px;max-width:520px;width:100%;padding:18px;
    display:grid;gap:10px;font-size:14px;max-height:90vh;overflow:auto}
  #dvSet h3{margin:0;font-size:17px} #dvSet label{display:grid;gap:4px;font-weight:600}
  #dvSet input{padding:9px 10px;border:1px solid var(--line,#ccc);border-radius:8px;font-size:14px;background:var(--bg,#fff);color:inherit}
  #dvSet small{color:var(--muted,#666);font-weight:400;line-height:1.5}
  #dvSet .btns{display:flex;gap:8px;justify-content:flex-end;flex-wrap:wrap}
  #dvSet button{padding:9px 14px;border-radius:8px;border:1px solid var(--line,#ccc);background:var(--panel,#fff);color:inherit;font-size:14px}
  #dvSet button.go{background:#2563eb;border-color:#2563eb;color:#fff;font-weight:600}
  #dvGear{position:fixed;right:10px;bottom:calc(10px + env(safe-area-inset-bottom));z-index:40;width:34px;height:34px;border-radius:50%;border:1px solid var(--line,#ccc);
    background:var(--panel,#fff);color:var(--muted,#666);font-size:16px;opacity:.75}`;
  function ensureCss() { if (!document.getElementById("dvCss")) { const s = document.createElement("style"); s.id = "dvCss"; s.textContent = css; document.head.appendChild(s); } }
  const escH = s => String(s ?? "").replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c]));

  function banner(msg, withBtn) {
    ensureCss();
    let b = document.getElementById("dvBar");
    if (!b) { b = document.createElement("div"); b.id = "dvBar"; document.body.appendChild(b); }
    b.innerHTML = `<span>${escH(msg)}</span>` + (withBtn ? `<button id="dvGo">구글 연결</button>` : "") + `<button class="x" id="dvHide">닫기</button>`;
    if (withBtn) document.getElementById("dvGo").onclick = () => ask();
    document.getElementById("dvHide").onclick = hideBanner;
  }
  function hideBanner() { const b = document.getElementById("dvBar"); if (b) b.remove(); }

  function setup(msg) {
    ensureCss();
    const old = document.getElementById("dvSet"); if (old) old.remove();
    const d = document.createElement("div"); d.id = "dvSet";
    d.innerHTML = `<div class="box">
      <h3>☁ 구글 드라이브 연결 설정</h3>
      ${msg ? `<div style="color:#dc2626">${escH(msg)}</div>` : ""}
      <label>클라이언트 ID <small>구글 클라우드 콘솔 → 사용자 인증 정보 → OAuth 클라이언트 ID (…apps.googleusercontent.com)</small>
        <input id="dvCid" autocomplete="off" spellcheck="false" placeholder="1234567890-xxxx.apps.googleusercontent.com" value="${escH(cfg.cid || "")}"></label>
      <label>데이터 폴더 이름 <small>PC가 내보내는 내 드라이브 폴더 (보통 바꿀 필요 없음)</small>
        <input id="dvFolder" autocomplete="off" spellcheck="false" value="${escH(cfg.folder || "_drive_index_site")}"></label>
      <label>원본 열기 <small>"원본 열기"를 누르면 어디로 열지. 빠른PDF는 안드로이드 앱 v1.0.6부터 (없으면 웹에서 열림)</small>
        <select id="dvPdfMode" style="padding:9px 10px;border:1px solid var(--line,#ccc);border-radius:8px;font-size:14px;background:var(--bg,#fff);color:inherit">
          <option value=""${pdfMode() === "" ? " selected" : ""}>이 앱 안의 PDF 보기</option>
          <option value="fastpdf"${pdfMode() === "fastpdf" ? " selected" : ""}>빠른PDF 앱 (kr.family.bookfinder)</option>
          <option value="custom"${pdfMode() === "custom" ? " selected" : ""}>다른 앱 링크 직접 입력</option>
        </select>
        <input id="dvPdfApp" autocomplete="off" spellcheck="false" placeholder="링크 형식: {id} {page} {pages} {path} {name} {web}"
          value="${escH(cfg.pdfApp || "")}" ${pdfMode() === "custom" ? "" : "hidden"}></label>
      <small>교재 파일은 이 기기와 선생님 구글 계정 사이에서만 오가요. 드라이브는 <b>읽기만</b> 하고 고치거나 지우지 않아요.</small>
      <small id="dvStatus" style="white-space:pre-line">상태 확인 중…</small>
      <div class="btns">
        ${tok ? `<button id="dvOut">연결 끊기</button>` : ""}
        ${cfg.cid ? `<button id="dvCancel">닫기</button>` : ""}
        <button class="go" id="dvSave">저장하고 연결</button>
      </div></div>`;
    document.body.appendChild(d);
    if (navigator.serviceWorker && navigator.serviceWorker.controller)
      navigator.serviceWorker.controller.postMessage({ type: "drive-status" });
    const q = id => document.getElementById(id);
    q("dvPdfMode").onchange = () => { q("dvPdfApp").hidden = q("dvPdfMode").value !== "custom"; };
    if (q("dvCancel")) q("dvCancel").onclick = () => d.remove();
    if (q("dvOut")) q("dvOut").onclick = async () => {
      try { if (tok && window.google) google.accounts.oauth2.revoke(tok.t, () => {}); } catch (e) {}
      tok = null; await kvSet("token", null); lsSet(CONNECTED, null); d.remove(); banner("연결을 끊었어요.", true);
    };
    q("dvSave").onclick = async () => {
      const cid = q("dvCid").value.trim(), folder = q("dvFolder").value.trim() || "_drive_index_site";
      const pdfApp = q("dvPdfApp").value.trim(), pdfMode = q("dvPdfMode").value;
      if (!/\.apps\.googleusercontent\.com$/.test(cid)) { q("dvCid").focus(); q("dvCid").style.borderColor = "#dc2626"; return; }
      const reinit = cid !== cfg.cid;
      await saveCfg({ ...cfg, cid, folder, pdfApp, pdfMode });
      d.remove();
      if (reinit || !tc) { tc = null; try { await gis(); initClient(); } catch (e) { banner(e.message, false); return; } }
      ask();          // '저장' 누른 손길로 바로 로그인 창
    };
  }

  // ── 구글 로그인 (Google Identity Services 토큰 방식) ──
  function gis() {
    return gisP || (gisP = new Promise((ok, no) => {
      if (window.google && google.accounts && google.accounts.oauth2) return ok();
      const s = document.createElement("script");
      s.src = cfg.gis || "https://accounts.google.com/gsi/client"; s.async = true;
      s.onload = () => ok();
      s.onerror = () => { gisP = null; no(new Error("구글 로그인 화면을 불러오지 못했어요 (인터넷 확인)")); };
      document.head.appendChild(s);
    }));
  }
  function initClient() {
    if (!cfg.cid || !(window.google && google.accounts && google.accounts.oauth2)) return;
    tc = google.accounts.oauth2.initTokenClient({
      client_id: cfg.cid, scope: SCOPE, prompt: "",
      callback: async r => {
        pending = false;
        if (!r || r.error) { banner("구글 연결 실패: " + ((r && (r.error_description || r.error)) || "알 수 없음"), true); return; }
        tok = { t: r.access_token, exp: Date.now() + (Number(r.expires_in || 3600) - 60) * 1000 };
        await kvSet("token", tok);
        lsSet(CONNECTED, "1");
        if (navigator.serviceWorker.controller) navigator.serviceWorker.controller.postMessage({ type: "drive-token" });
        hideBanner();
        retryImages();
        if (onConnect) onConnect();
      },
      error_callback: e => {
        pending = false;
        const t = e && e.type;
        banner(t === "popup_failed_to_open" ? "로그인 창이 막혔어요. 아래 버튼을 눌러 주세요."
             : t === "popup_closed" ? "로그인 창이 닫혔어요." : "구글 연결이 필요해요.", true);
      },
    });
  }
  function ask() {
    if (!cfg.cid) { setup(); return false; }
    if (!tc || pending) return false;
    pending = true; lastAsk = Date.now();
    setTimeout(() => { pending = false; }, 60000);
    tc.requestAccessToken();
    return true;
  }
  const soon = () => !tok || tok.exp - Date.now() < 10 * 60e3;
  // 화면을 누르는 순간 열쇠가 끝나 가면 새로 받음 (브라우저는 '누름'이 있어야 로그인 창을 허락함)
  function gesture(e) {
    if (e.target && e.target.closest && e.target.closest("#dvSet,#dvBar,#dvGear")) return;
    if (cfg.cid && tc && soon() && lsGet(CONNECTED) === "1" && Date.now() - lastAsk > 15000) ask();
  }

  // 진행 표시: "🖼 그림 준비 중 3,000 / 26,050 (처음 한 번만)" → 끝나면 사라짐
  let warmFinished = false;
  function warmProgress(m) {
    let el = document.getElementById("dvWarm");
    if (m.done) { warmFinished = true; if (el) el.remove(); retryImages(); return; }
    const total = (typeof DATA !== "undefined" && DATA && DATA.pages) ? DATA.pages.length * 2 : 0;
    if (!el) {
      ensureCss();
      el = document.createElement("div"); el.id = "dvWarm";
      el.style.cssText = "position:fixed;left:10px;bottom:calc(10px + env(safe-area-inset-bottom));z-index:40;padding:6px 10px;"
        + "border-radius:8px;background:rgba(37,99,235,.92);color:#fff;font-size:13px;pointer-events:none";
      document.body.appendChild(el);
    }
    const n = m.n.toLocaleString();
    el.textContent = m.err ? `🖼 그림 목록 받기 실패 (${m.err}) — 잠시 뒤 다시 시도해요`
      : `🖼 그림 목록 준비 중 ${total ? `${n} / ${total.toLocaleString()}` : n} (처음 한 번만, 끝나면 그림이 바로 떠요)`;
  }

  function retryImages() {
    for (const img of document.images) {
      if (img.complete && img.naturalWidth === 0 && /\/img\/(pages|thumbs)\//.test(img.src)) {
        const u = new URL(img.src); u.searchParams.set("r", Date.now()); img.src = u.href;
      }
    }
  }

  async function boot(reload) {
    onConnect = () => { if (!window.DATA_OK) reload(); };
    // 다른 기기 설정을 쉽게: 주소 끝에 ?cid=… (&folder=…) 를 붙여 한 번 열면 저장됨
    const P = new URLSearchParams(location.search);
    if (P.get("cid") || P.get("folder")) {
      await saveCfg({ ...cfg, cid: P.get("cid") || cfg.cid, folder: P.get("folder") || cfg.folder });
      P.delete("cid"); P.delete("folder");
      history.replaceState(null, "", location.pathname + (P.toString() ? "?" + P : ""));
    }
    if (!("serviceWorker" in navigator) || !isSecureContext) {
      banner("이 브라우저에서는 드라이브 방식을 쓸 수 없어요 (https 주소, 크롬·사파리 최신 버전 필요)", false);
      return false;
    }
    await kvSet("cfg", swCfg());
    try { await navigator.serviceWorker.register("sw.js"); await navigator.serviceWorker.ready; }
    catch (e) { banner("앱 준비 실패: " + e.message, false); return false; }
    if (!navigator.serviceWorker.controller) {          // 처음 열 때: 서비스 워커가 이 화면을 맡을 때까지 기다림
      await new Promise(r => { navigator.serviceWorker.addEventListener("controllerchange", r, { once: true }); setTimeout(r, 4000); });
      if (!navigator.serviceWorker.controller) {
        if (!sessionStorage.getItem("dv_reload")) { sessionStorage.setItem("dv_reload", "1"); location.reload(); return false; }
        banner("앱 준비가 덜 됐어요. 새로고침해 주세요.", false);
        return false;
      }
    }
    navigator.serviceWorker.addEventListener("message", e => {
      if (e.data && e.data.type === "drive-auth") {
        if (tok && tok.exp > Date.now() + 60e3 && Date.now() - lastAsk < 5000) return;
        tok = null;
        banner(lsGet(CONNECTED) === "1" ? "구글 연결 시간이 끝났어요. 화면을 한 번 누르거나 버튼을 누르세요." : "구글 드라이브에 연결해 주세요.", true);
      }
      if (e.data && e.data.type === "drive-warm") warmProgress(e.data);
      if (e.data && e.data.type === "drive-status") {
        const st = document.getElementById("dvStatus"), d = e.data;
        if (st) st.textContent = `앱 버전 ${d.version} · ` + (d.packs ? `그림 묶음 ${d.packIds} / ${d.packs}`
            : `그림 목록 썸네일 ${d.thumbs.toLocaleString()} / 페이지 ${d.pages.toLocaleString()}`)
          + (d.done ? " · 준비됨" : d.err ? ` · 받기 실패: ${d.err} (잠시 뒤 다시 시도)` : " · 준비 중")
          + (d.stats && d.stats.n ? `\n그림 ${d.stats.n}장: 저장된 것 ${d.stats.cache} · 묶음 ${d.stats.pack} · 개별 ${d.stats.file} · 실패 ${d.stats.fail}`
             + ` · 평균 ${(d.stats.total / d.stats.n / 1000).toFixed(1)}초 · 가장 느림 ${(d.stats.max / 1000).toFixed(1)}초(${d.stats.maxSrc})`
             + ` · 3초 넘음 ${d.stats.slow || 0}장` + (d.stats.hedged ? ` · 다시 요청 ${d.stats.hedged}번` : "")
             + (d.stats.err ? ` · 마지막 오류: ${d.stats.err}` : "") : "");
      }
    });
    // 그림 목록 받기(처음 한 번)가 끝날 때까지, 화면이 켜져 있으면 15초마다 서비스 워커를 깨워 이어서 받게 함
    if (navigator.serviceWorker.controller) navigator.serviceWorker.controller.postMessage({ type: "drive-warm" });   // 열자마자 시작
    if (!document.querySelector('link[href="https://www.googleapis.com"]')) {   // 드라이브 서버와 미리 연결
      const l = document.createElement("link"); l.rel = "preconnect"; l.href = "https://www.googleapis.com"; l.crossOrigin = "anonymous";
      document.head.appendChild(l);
    }
    const keep = setInterval(() => {
      if (warmFinished) return clearInterval(keep);
      if (document.visibilityState === "visible" && navigator.serviceWorker.controller)
        navigator.serviceWorker.controller.postMessage({ type: "drive-warm" });
    }, 15000);
    addEventListener("pointerup", gesture, true);
    addEventListener("keydown", gesture, true);
    ensureCss();
    if (!document.getElementById("dvGear")) {
      const g = document.createElement("button"); g.id = "dvGear"; g.title = "구글 드라이브 연결 설정"; g.textContent = "☁";
      g.onclick = () => setup(); document.body.appendChild(g);
    }
    if (!cfg.cid) { setup(); return false; }
    try { tok = await kvGet("token"); } catch (e) { tok = null; }
    if (tok && tok.exp < Date.now()) tok = null;
    try { await gis(); initClient(); } catch (e) { banner(e.message, false); }
    if (!tok) banner(lsGet(CONNECTED) === "1" ? "화면을 한 번 누르면 구글 드라이브에 다시 연결돼요." : "구글 드라이브에 연결해 주세요.", true);
    return true;       // 열쇠가 없어도 받아 둔 데이터가 있으면 바로 보여 줌
  }

  // 내 드라이브 기준 경로 → 드라이브 파일 ID (서비스 워커가 찾아 줌, 한 번 찾으면 저장)
  const idCache = new Map();
  function fileId(rel) {
    if (idCache.has(rel)) return idCache.get(rel);
    const pr = new Promise(ok => {
      const c = navigator.serviceWorker && navigator.serviceWorker.controller;
      if (!c) return ok("");
      const ch = new MessageChannel();
      ch.port1.onmessage = e => ok((e.data && e.data.id) || "");
      c.postMessage({ type: "drive-id", rel }, [ch.port2]);
      setTimeout(() => ok(""), 15000);
    }).then(id => { if (!id) idCache.delete(rel); return id; });
    idCache.set(rel, pr);
    return pr;
  }
  function setPdfApp(t, mode) {
    cfg = { ...cfg, pdfApp: String(t || "").trim(), pdfMode: mode != null ? mode : (t ? "custom" : "") };
    lsSet(LS, JSON.stringify(cfg));
  }
  return { boot, ask, setup, fileId, setPdfApp, get pdfMode() { return pdfMode(); },
           get pdfApp() { return pdfMode() === "custom" ? cfg.pdfApp || "" : ""; }, get token() { return tok; } };
})();
