// 드라이브 방식 서비스 워커 (sw.js 가 importScripts 로 불러옴).
// 보기 앱이 요청하는 data.json·그림·원본 PDF를 NAS 대신 구글 드라이브(Drive API, 읽기 전용)에서 받아 줌.
// 화면 코드는 그대로 'img/pages/…webp' 같은 주소를 쓰고, 여기서 가로채 드라이브 파일로 바꿔 줌.
//  - 데이터 폴더: 내 드라이브의 _drive_index_site (PC가 G: 에 내보내고 구글 드라이브 프로그램이 올림)
//  - 원본 PDF: files/<내 드라이브 기준 경로> → 원본을 직접, 필요한 부분만(Range) 받음
//  - 로그인 열쇠(1시간짜리)는 화면(drive.js)이 받아 IndexedDB 에 넣어 둠
//  - 한 번 받은 그림·데이터는 기기에 저장 → 다음부터 바로, 인터넷이 끊겨도 보임
const APP_VERSION = "z2 (2026-12-19)";                    // ☁ 설정 창에 보임 → 새 버전이 적용됐는지 확인용
const DRV_DEFAULT = "https://www.googleapis.com/drive/v3";
const DCACHE = "drive-data-v1";
const DATA_RE = /^(data\.json|questions\.json|text\.json|thesaurus\.json|embeddings\.bin|img\/(pages|thumbs)\/[^/]+\.webp|files\/.+)$/;
const FOLDER = "application/vnd.google-apps.folder";
const BIG_FILE = 1.5 * 1024 * 1024;

// ── IndexedDB (화면과 같이 씀: token, cfg, ids) ──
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

// ── 로그인 열쇠 ──
let TOK = null, CFG = null;
class NeedAuth extends Error {}
async function cfg() { if (!CFG) CFG = (await kvGet("cfg")) || {}; return CFG; }
async function token() {
  if (TOK && TOK.exp > Date.now() + 20000) return TOK.t;
  const v = await kvGet("token");
  TOK = v && v.exp > Date.now() + 20000 ? v : null;
  return TOK && TOK.t;
}
// 화면마다 한 번씩만 (새로고침 중이던 예전 화면에만 가고 새 화면엔 안 가는 일이 없게, 화면별로 셈)
const authNotified = new Map();
async function notifyAuth() {
  const now = Date.now();
  for (const c of await self.clients.matchAll({ includeUncontrolled: true })) {
    if (now - (authNotified.get(c.id) || 0) < 3000) continue;
    authNotified.set(c.id, now);
    c.postMessage({ type: "drive-auth" });
  }
}
async function gapi(path, init = {}) {
  const t = await token();
  if (!t) { notifyAuth(); throw new NeedAuth("구글 드라이브 연결 필요"); }
  const h = new Headers(init.headers || {});
  h.set("Authorization", "Bearer " + t);
  const base = ((await cfg()).api || DRV_DEFAULT).replace(/\/$/, "");
  // cache: "no-store" → 브라우저 자체 캐시를 거치지 않음. (거치면 같은 묶음 주소로 가는 요청을 크롬이 한 줄로 세워
  // 하나씩 보내서, 앞 그림 하나가 늦으면 같은 책 그림이 전부 늦어짐. 받은 그림은 따로 저장하므로 문제 없음)
  const r = await fetch(base + path, { ...init, headers: h, cache: "no-store" });
  if (r.status === 401) { TOK = null; notifyAuth(); throw new NeedAuth("구글 드라이브 연결 필요"); }
  return r;
}

// ── 경로 → 드라이브 파일 id (한 번 찾으면 저장) ──
const qs = s => "'" + String(s).replace(/\\/g, "\\\\").replace(/'/g, "\\'") + "'";
let IDS = null, idsTimer = 0;
async function ids() {
  if (!IDS) { let v = null; try { v = await kvGet("ids"); } catch (e) {} IDS = new Map(Object.entries(v || {})); }
  return IDS;
}
function saveIds() {
  if (idsTimer) return;
  idsTimer = setTimeout(async () => { idsTimer = 0; try { await kvSet("ids", Object.fromEntries(IDS)); } catch (e) {} }, 3000);
}
let findBusy = 0;
const findWait = [];
async function findOne(q) {
  if (findBusy >= 8) await new Promise(ok => findWait.push(ok));
  findBusy++;
  try {
    const p = new URLSearchParams({ q, fields: "files(id,name,size,mimeType)", pageSize: "10", orderBy: "modifiedTime desc" });
    const r = await gapi("/files?" + p);
    if (!r.ok) throw new Error("드라이브 검색 실패 " + r.status);
    return ((await r.json()).files || [])[0] || null;
  } finally {
    findBusy--;
    const next = findWait.shift(); if (next) next();
  }
}
async function saveIdsNow() {
  clearTimeout(idsTimer); idsTimer = 0;
  try { await kvSet("ids", Object.fromEntries(IDS)); } catch (e) {}
}
async function siteRoot() {
  const m = await ids();
  const hit = m.get("site:");
  if (hit) return hit.id;
  const name = (await cfg()).folder || "_drive_index_site";
  const f = await findOne(`name = ${qs(name)} and mimeType = '${FOLDER}' and trashed = false`);
  if (!f) return null;
  m.set("site:", { id: f.id });
  saveIds();
  return f.id;
}
// base: "site"(데이터 폴더 기준) | "root"(내 드라이브 기준). segs: 경로 조각들. folder: 마지막 조각도 폴더
async function resolve(base, segs, folder = false, force = false) {
  const m = await ids(), key = base + ":" + segs.join("/");
  const hit = m.get(key);
  if (hit) return hit;
  // 그림 목록을 이번에 다 받았으면 목록에 없는 그림은 '없음' (느린 이름 검색 없이 바로 → 화면이 원본 PDF로 대신 그림)
  if (!force && base === "site" && segs[0] === "img" && segs.length === 3 && folderDone[segs[1]]) return null;
  let parent = base === "site" ? await siteRoot() : "root";
  if (!parent) return null;
  for (let i = 0; i < segs.length; i++) {
    const k = base + ":" + segs.slice(0, i + 1).join("/");
    let f = m.get(k);
    if (!f) {
      const file = i === segs.length - 1 && !folder;
      const x = await findOne(`${qs(parent)} in parents and name = ${qs(segs[i])} and trashed = false`
                              + (file ? ` and mimeType != '${FOLDER}'` : ` and mimeType = '${FOLDER}'`));
      if (!x) return null;
      f = { id: x.id, size: +x.size || 0 };
      m.set(k, f);
      saveIds();
    }
    parent = f.id;
  }
  return m.get(key);
}
function forget(base, segs) { if (IDS) { IDS.delete(base + ":" + segs.join("/")); saveIds(); } }

// 그림 폴더 목록을 미리 한꺼번에 받아 둠 (그림마다 이름으로 찾는 느린 검색을 없앰). 두 번째부터는 새로 생긴 것만.
// 태블릿은 서비스 워커를 30초쯤 쉬면 멈추므로, 쪽마다 진행 위치를 저장해 두고 다음에 이어서 받음
let warming = null, warmDone = false, warmErr = "";
const folderDone = {};                                   // thumbs / pages: 이번에 목록이 온전히 갖춰졌나
function countDir(dir) {
  let n = 0; const pre = `site:${dir}/`;
  for (const k of IDS.keys()) if (k.startsWith(pre)) n++;
  return n;
}
async function tellClients(msg) {
  for (const c of await self.clients.matchAll({ includeUncontrolled: true })) c.postMessage(msg);
}
async function listFolder(dir, counter) {
  const f = await resolve("site", dir.split("/"), true);
  if (!f) return false;
  const mark = "listed:" + dir, partKey = "listing:" + dir;
  const last = await kvGet(mark), m = await ids();
  let part = await kvGet(partKey);
  if (part && part.id !== f.id) part = null;
  let q = `${qs(f.id)} in parents and trashed = false`;
  const started = part ? part.started : new Date().toISOString();
  // 지난번에 다 받았고, 받아 둔 목록도 그대로 있을 때만 '새로 생긴 것만'. 목록이 사라졌으면(예전 버전) 처음부터 전부
  // (받아 둔 목록에 지난번 표식(gen)이 그대로 있어야 '그대로 있음')
  const intact = last && last.id === f.id && last.gen && m.get("gen:" + dir) === last.gen;
  if (!part && intact)
    q += ` and createdTime > ${qs(new Date(Date.parse(last.at) - 6 * 3600e3).toISOString().slice(0, 19))}`;
  if (part) q = part.q;
  if (!intact && !part) tellClients({ type: "drive-warm", n: counter.n, done: false });
  let page = part ? part.token : "";
  for (;;) {
    const p = new URLSearchParams({ q, fields: "nextPageToken,files(id,name)", pageSize: "1000" });
    if (page) p.set("pageToken", page);
    const r = await gapi("/files?" + p);
    if (r.status === 400 && page) { await kvSet(partKey, null); page = ""; continue; }   // 이어받기 표가 만료 → 처음부터
    if (!r.ok) throw new Error("목록 " + r.status);
    const j = await r.json();
    for (const x of j.files || []) m.set(`site:${dir}/${x.name}`, { id: x.id, size: 0 });
    counter.n += (j.files || []).length;
    page = j.nextPageToken || "";
    await saveIdsNow();
    await kvSet(partKey, page ? { id: f.id, q, token: page, started } : null);
    tellClients({ type: "drive-warm", n: counter.n, done: false });
    if (!page) break;
  }
  const gen = Math.random().toString(36).slice(2);
  m.set("gen:" + dir, gen);
  await saveIdsNow();
  await kvSet(mark, { id: f.id, at: started, gen });
  folderDone[dir.split("/")[1]] = true;
  return true;
}
function warm() {
  if (warmDone) return Promise.resolve();
  if (warming) return warming;
  warmErr = "";
  const counter = { n: 0 };
  // 그림 묶음이 있으면 묶음 폴더(수십 개)만 목록으로 받으면 끝. 없으면(예전 내보내기) 그림 폴더 전체 목록
  const job = packIndex().then(P => (P.packs.length ? listPacks().then(async n => {
      counter.n = n;
      const m = await ids();
      let cut = 0;
      for (const k of [...m.keys()]) if (k.startsWith("site:img/thumbs/") || k.startsWith("site:img/pages/")) { m.delete(k); cut++; }
      if (cut) await saveIdsNow();
      return [true];
    })
    : Promise.all(["img/thumbs", "img/pages"].map(d => listFolder(d, counter)))));
  warming = job
    .then(ok => { if (ok.every(Boolean)) { warmDone = true; warmErr = ""; tellClients({ type: "drive-warm", n: counter.n, done: true }); } })
    .catch(e => {
      if (e instanceof NeedAuth) return;                    // 로그인 전·열쇠 만료: 연결되면 다시 (drive-token)
      warmErr = String(e && e.message || e); tellClients({ type: "drive-warm", n: counter.n, done: false, err: warmErr });
    })
    .finally(() => { if (!warmDone) setTimeout(() => { warming = null; }, 5000); });   // 실패하면 5초 뒤부터 다시
  return warming;
}

// ── 그림 묶음: img/packs.json (그림 → 묶음 번호·위치·길이) + img/packs/*.bin ──
let PACKS = null, packsAt = 0, packsLoading = null, packsListedAt = 0;
async function driveMtime(id) {
  const ctl = new AbortController(), t = setTimeout(() => ctl.abort(), 6000);
  try { const r = await gapi(`/files/${id}?fields=modifiedTime`, { signal: ctl.signal }); return r.ok ? ((await r.json()).modifiedTime || "") : ""; }
  finally { clearTimeout(t); }
}
async function packIndex() {
  if (PACKS && Date.now() - packsAt < 10 * 60e3) return PACKS;
  if (PACKS) { refreshPacks(); return PACKS; }             // 받아 둔 목록으로 바로, 새것인지는 뒤에서 확인
  const cache = await caches.open(DCACHE);
  const hit = await cache.match(packsKey());
  if (hit) {                                                // 태블릿에 저장된 목록이 있으면 기다리지 않음
    try { const j = await hit.json(); if (j && j.packs) { PACKS = j; packsAt = 0; refreshPacks(); return PACKS; } } catch (e) {}
  }
  await refreshPacks();                                     // 처음 한 번만 기다림
  return PACKS || { packs: [], thumbs: {}, pages: {} };
}
const packsKey = () => new URL("img/packs.json", self.registration.scope).href;
function refreshPacks() {
  if (packsLoading) return packsLoading;
  packsLoading = (async () => {
    const cache = await caches.open(DCACHE), key = packsKey();
    const hit = await cache.match(key);
    let resp = null;
    try {
      const f = await resolve("site", ["img", "packs.json"]);
      if (f) {
        const mtime = await driveMtime(f.id);
        if (hit && mtime && hit.headers.get("x-drive-mtime") === mtime) resp = hit;
        else {
          const d = await download("site", ["img", "packs.json"]);
          if (d.ok) {
            resp = new Response(await d.blob(), { headers: { "Content-Type": "application/json", "x-drive-mtime": mtime } });
            await cache.put(key, resp.clone());
          }
        }
      }
    } catch (e) { resp = null; }
    if (resp && resp !== hit) {
      try { const j = await resp.json(); if (j && j.packs) PACKS = j; } catch (e) {}
    } else if (!PACKS && hit) {
      try { const j = await hit.json(); if (j && j.packs) PACKS = j; } catch (e) {}
    }
    PACKS = PACKS && PACKS.packs ? PACKS : { packs: [], thumbs: {}, pages: {} };
    packsAt = Date.now();
    return PACKS;
  })().finally(() => { packsLoading = null; });
  return packsLoading;
}
let listingPacks = null;
function listPacks() {                                     // 여러 그림이 동시에 불러도 목록은 한 번만
  if (!listingPacks) listingPacks = listPacksNow().finally(() => { listingPacks = null; });
  return listingPacks;
}
async function listPacksNow() {                            // 묶음 폴더 목록 (보통 요청 1번)
  const f = await resolve("site", ["img", "packs"], true);
  if (!f) return 0;
  const m = await ids();
  let page = "", n = 0;
  do {
    const p = new URLSearchParams({ q: `${qs(f.id)} in parents and trashed = false`, fields: "nextPageToken,files(id,name)", pageSize: "1000" });
    if (page) p.set("pageToken", page);
    const r = await gapi("/files?" + p);
    if (!r.ok) throw new Error("묶음 목록 " + r.status);
    const j = await r.json();
    for (const x of j.files || []) m.set(`site:img/packs/${x.name}`, { id: x.id, size: 0 });
    n += (j.files || []).length;
    page = j.nextPageToken || "";
  } while (page);
  packsListedAt = Date.now();
  await saveIdsNow();
  return n;
}
async function packFile(name) {
  const m = await ids(), key = `site:img/packs/${name}`;
  if (!m.get(key) && Date.now() - packsListedAt > 60000) await listPacks();
  return m.get(key) || resolve("site", ["img", "packs", name], false, true);
}
// 드라이브가 가끔 한 요청만 늦게 주는 경우 대비: 2초 안에 응답이 없으면 같은 요청을 하나 더 → 먼저 온 것 사용.
// 한 요청이 10초를 넘기면 끊고 다음 것으로. (응답 머리글이 오면 '도착'으로 봄)
async function hedged(path, headers) {
  const ctls = [];
  const one = () => {
    const ctl = new AbortController(); ctls.push(ctl);
    const t = setTimeout(() => ctl.abort(), 10000);
    return gapi(path, { headers, signal: ctl.signal }).finally(() => clearTimeout(t));
  };
  const first = one();
  const early = await Promise.race([first, new Promise(ok => setTimeout(() => ok(null), 1500))]).catch(() => null);
  if (early) return early;
  STATS.hedged = (STATS.hedged || 0) + 1;
  const second = one();
  try {
    const { r, i } = await Promise.any([first.then(r => ({ r, i: 0 })), second.then(r => ({ r, i: 1 }))]);
    ctls.forEach((c, j) => { if (j !== i) c.abort(); });      // 늦은 쪽은 끊음
    return r;
  } catch (e) {
    const err = e && e.errors ? e.errors.find(x => x instanceof NeedAuth) : null;
    throw err || new Error("그림 응답 없음");
  }
}

// 묶음에서 그림 하나만 (Range). 묶음 목록에 없으면 null → 예전 방식(그림 파일)으로
async function fromPack(kind, pageKey) {
  const P = await packIndex();
  const e = (P[kind] || {})[pageKey];
  if (!e) return null;
  const name = P.packs[e[0]], off = e[1], len = e[2];
  for (let attempt = 0; attempt < 2; attempt++) {
    const f = await packFile(name);
    if (!f) return null;
    const r = await hedged(`/files/${f.id}?alt=media`, { Range: `bytes=${off}-${off + len - 1}` });
    if (r.status === 404 && attempt === 0) { forget("site", ["img", "packs", name]); packsListedAt = 0; continue; }
    if (r.status === 206) return new Response(await r.blob(), { headers: { "Content-Type": "image/webp" } });
    if (r.ok) return new Response((await r.arrayBuffer()).slice(off, off + len), { headers: { "Content-Type": "image/webp" } });
    return null;
  }
  return null;
}

const TYPES = { json: "application/json", bin: "application/octet-stream", webp: "image/webp", pdf: "application/pdf",
                png: "image/png", jpg: "image/jpeg", jpeg: "image/jpeg", gif: "image/gif", bmp: "image/bmp" };
const ctype = name => TYPES[(name.split(".").pop() || "").toLowerCase()] || "application/octet-stream";

async function download(base, segs, init) {
  for (let attempt = 0; attempt < 2; attempt++) {
    // 두 번째는 '목록에 없음'으로 넘기지 말고 꼭 다시 찾음 (다시 만든 그림은 드라이브 번호가 바뀜)
    const f = await resolve(base, segs, false, attempt > 0);
    if (!f) return new Response("드라이브에 아직 없어요", { status: 404 });
    const r = await gapi(`/files/${f.id}?alt=media`, init);
    if (r.status === 404 && attempt === 0) { forget(base, segs); continue; }     // 지우고 다시 올린 파일 → 다시 찾기
    return r;
  }
}

async function serveData(url, segs) {
  const rel = segs.join("/");
  const cache = await caches.open(DCACHE);
  const plain = url.origin + url.pathname;
  const key = plain + (url.searchParams.has("v") ? "?v=" + url.searchParams.get("v") : url.search);
  const fresh = rel === "data.json" || rel === "questions.json";      // 바뀌었으면 새로 (안 되면 받아 둔 것)
  const im = /^img\/(thumbs|pages)\/(.+)\.webp$/.exec(rel);
  if (im) return serveImage(cache, key, segs, im[1], im[2]);
  if (!fresh) { const hit = await cache.match(key); if (hit) return hit; }
  let mtime = "";
  if (fresh) {                                                      // 드라이브 수정 시각만 먼저 확인 → 같으면 받아 둔 것
    const hit = await cache.match(key);
    try {
      const f = await resolve("site", segs);
      if (f) {
        const ctl = new AbortController(), t = setTimeout(() => ctl.abort(), 6000);
        const r = await gapi(`/files/${f.id}?fields=modifiedTime`, { signal: ctl.signal }).finally(() => clearTimeout(t));
        if (r.ok) mtime = (await r.json()).modifiedTime || "";
      }
    } catch (e) { if (hit) return hit; }
    if (hit && mtime && hit.headers.get("x-drive-mtime") === mtime) return hit;
  }
  try {
    const r = await download("site", segs);
    if (r.ok) {
      const blob = await r.blob();
      const resp = new Response(blob, { headers: { "Content-Type": ctype(rel), "Content-Length": String(blob.size),
                                                   "x-drive-mtime": mtime } });
      await cache.delete(plain, { ignoreSearch: true });              // 예전 버전 정리
      await cache.put(key, resp.clone());
      return resp;
    }
    const old = await cache.match(key, { ignoreSearch: true });
    return old || r;
  } catch (e) {
    const old = await cache.match(key, { ignoreSearch: true });       // 인터넷 끊김·로그인 필요 → 받아 둔 것
    if (old) return old;
    throw e;
  }
}

// ── 그림 ── (태블릿에서 어디서 시간이 걸리는지 ☁ 상태 줄에 보여 줌)
const STATS = { n: 0, cache: 0, pack: 0, file: 0, fail: 0, total: 0, max: 0, maxSrc: "", err: "" };
function stat(src, ms, err) {
  STATS.n++; STATS[src]++; STATS.total += ms;
  if (ms > STATS.max) { STATS.max = ms; STATS.maxSrc = src; }
  if (ms > 3000) STATS.slow = (STATS.slow || 0) + 1;
  if (err) STATS.err = String(err).slice(0, 80);
}
const inflight = new Map();
async function serveImage(cache, key, segs, kind, pageKey) {
  const t0 = Date.now();
  const hit = await cache.match(key);
  if (hit) { stat("cache", Date.now() - t0); return hit; }
  if (!inflight.has(key)) {                                 // 같은 그림을 여러 번 요청해도 드라이브에서는 한 번만
    inflight.set(key, (async () => {
      let r = null, src = "pack";
      try { r = await fromPack(kind, pageKey); } catch (e) { if (e instanceof NeedAuth) throw e; STATS.err = "묶음: " + (e && e.message || e); }
      if (!r) { src = "file"; r = await download("site", segs); }
      if (!r.ok) return { resp: r, src: "fail" };
      const blob = await r.blob();
      const resp = new Response(blob, { headers: { "Content-Type": "image/webp", "Content-Length": String(blob.size) } });
      cache.put(key, resp.clone()).catch(() => {});        // 저장은 기다리지 않음
      return { resp, src };
    })().finally(() => setTimeout(() => inflight.delete(key), 0)));
  }
  try {
    const { resp, src } = await inflight.get(key);
    stat(src, Date.now() - t0, src === "fail" ? `그림 ${resp.status}` : "");
    return resp.clone();
  } catch (e) {
    stat("fail", Date.now() - t0, e && e.message || e);
    if (e instanceof NeedAuth) throw e;
    return new Response("", { status: 502 });
  }
}

// 원본 PDF: 내 드라이브에서 직접. pdf.js 가 필요한 부분만 달라고 하면(Range) 그 부분만 받음
async function serveOriginal(req, segs) {
  const f = await resolve("root", segs);
  if (!f) return new Response("원본을 드라이브에서 찾지 못했어요: " + segs.join("/"), { status: 404 });
  const type = ctype(segs[segs.length - 1]), size = f.size || 0;
  const range = /bytes=(\d+)-(\d*)/.exec(req.headers.get("range") || "");
  if (range && size) {
    const a = +range[1], b = range[2] ? Math.min(+range[2], size - 1) : size - 1;
    const r = await download("root", segs, { headers: { Range: `bytes=${a}-${b}` } });
    const h = { "Content-Type": type, "Content-Range": `bytes ${a}-${b}/${size}`, "Content-Length": String(b - a + 1), "Accept-Ranges": "bytes" };
    if (r.status === 206) return new Response(r.body, { status: 206, headers: h });
    if (r.ok) return new Response((await r.arrayBuffer()).slice(a, b + 1), { status: 206, headers: h });   // 부분 받기를 무시한 경우
    return r;
  }
  // 전체 요청: 머리글만 먼저 주고 내용은 실제로 읽을 때 받음 → pdf.js 가 '부분 받기'로 바꾸면 바로 끊음
  const ctl = new AbortController();
  let reader = null, cancelled = false;
  const body = new ReadableStream({
    async pull(c) {
      try {
        if (!reader) {
          // 큰 파일: pdf.js 는 머리글만 보고 이 요청을 끊은 뒤 필요한 부분만 다시 달라고 함 → 잠깐 기다려서
          // 끊기면 아예 받지 않음 (작은 파일은 바로 받음)
          if (size > BIG_FILE) await new Promise(r => setTimeout(r, 2500));
          if (cancelled) return;
          const r = await download("root", segs, { signal: ctl.signal });
          if (!r.ok) { c.error(new Error("드라이브 " + r.status)); return; }
          reader = r.body.getReader();
        }
        const { done, value } = await reader.read();
        if (done) c.close(); else c.enqueue(value);
      } catch (e) { c.error(e); }
    },
    cancel() { cancelled = true; ctl.abort(); },
  }, { highWaterMark: 0 });
  const h = { "Content-Type": type, "Accept-Ranges": "bytes" };
  if (size) h["Content-Length"] = String(size);
  return new Response(body, { headers: h });
}

self.addEventListener("fetch", event => {
  const req = event.request;
  if (req.method !== "GET") return;
  const url = new URL(req.url), base = new URL("./", self.registration.scope);
  if (url.origin !== base.origin || !url.pathname.startsWith(base.pathname)) return;
  const rel = url.pathname.slice(base.pathname.length);
  if (!DATA_RE.test(rel)) return;                                   // 앱 화면 파일은 그대로 (호스팅에서)
  let segs;
  try { segs = rel.split("/").map(decodeURIComponent); } catch (e) { return; }
  const job = segs[0] === "files" ? serveOriginal(req, segs.slice(1)) : serveData(url, segs);
  event.respondWith(job.catch(e => new Response(String(e && e.message || e), { status: e instanceof NeedAuth ? 401 : 502 })));
  if (!warmDone) event.waitUntil(token().then(t => (t ? warm() : null)).catch(() => {}));
});

self.addEventListener("message", e => {
  const m = e.data || {};
  const warmIfToken = () => token().then(t => (t && !warmDone ? warm() : null)).catch(() => {});
  if (m.type === "drive-token") { TOK = null; warming = null; e.waitUntil(warmIfToken()); }
  if (m.type === "drive-warm")                                   // 화면이 켜져 있는 동안 계속 이어서 받게 + 미리 준비
    e.waitUntil(Promise.all([warmIfToken(), ids(), token().then(t => (t ? packIndex() : null)).catch(() => {})]));
  if (m.type === "drive-cfg") {
    CFG = null; IDS = new Map(); warming = null; warmDone = false;
    for (const k of Object.keys(folderDone)) delete folderDone[k];
    kvSet("ids", {}).catch(() => {});
  }
  if (m.type === "drive-id" && e.ports && e.ports[0])           // '원본 열기 앱'에 넘길 드라이브 파일 ID
    e.waitUntil(resolve("root", String(m.rel || "").split("/").filter(Boolean))
      .then(f => e.ports[0].postMessage({ id: f ? f.id : "" }), () => e.ports[0].postMessage({ id: "" })));
  if (m.type === "drive-status" && e.source)                 // ☁ 설정 창의 상태 줄 (+ 목록 받기도 깨움)
    e.waitUntil(Promise.all([ids().then(() => e.source.postMessage({ type: "drive-status", version: APP_VERSION,
      thumbs: countDir("img/thumbs"), pages: countDir("img/pages"), done: warmDone, err: warmErr,
      packs: PACKS ? PACKS.packs.length : 0, packIds: countDir("img/packs"), stats: STATS })),
      warmIfToken()]));
});
