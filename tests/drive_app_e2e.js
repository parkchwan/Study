// test_drive_mode.py 가 실행: 드라이브 방식 앱을 크롬에서 열어 처음 연결 → 검색 → 보기 → 원본 PDF → 열쇠 만료까지 확인
const { chromium } = require("playwright");
const { APP, API, BIG } = process.env;
const T = 20000;

(async () => {
  const b = await chromium.launch();
  const ctx = await b.newContext();
  const errs = [];
  const p = await ctx.newPage();
  p.on("pageerror", e => errs.push("page: " + e.message));
  p.on("console", m => { if (process.env.DEBUG) errs.push("console: " + m.text()); });
  await ctx.addInitScript(([api, app]) => {
    if (!localStorage.getItem("drive_cfg"))
      localStorage.setItem("drive_cfg", JSON.stringify({ cid: "test.apps.googleusercontent.com", api, gis: app + "mockgis.js" }));
  }, [API, APP]);
  const out = {};
  const st = () => p.textContent("#status");
  try {
    await p.goto(APP);
    await p.waitForFunction(() => document.getElementById("status").textContent.startsWith("⚠"), null, { timeout: T });
    await p.waitForSelector("#dvBar #dvGo", { timeout: T });
    out.before = await st();
    out.banner = await p.textContent("#dvBar");

    await p.click("#dvGo");                                          // 처음 연결
    await p.waitForFunction(() => /시각자료 페이지 2/.test(document.getElementById("status").textContent)
      && !/준비 중/.test(document.getElementById("status").textContent), null, { timeout: T });
    out.after = await st();

    // 🎯 정밀 검색 AI = Claude Sonnet 5.5 (태블릿이 직접 부름, 가짜 응답)
    const seen = [];
    await p.route("https://api.anthropic.com/v1/messages", async route => {
      const req = route.request();
      const cors = { "access-control-allow-origin": "*", "access-control-allow-headers": "*", "access-control-allow-methods": "POST" };
      if (req.method() === "OPTIONS") return route.fulfill({ status: 204, headers: cors });
      seen.push({ headers: req.headers(), body: req.postDataJSON() });
      return route.fulfill({ status: 200, headers: { ...cors, "content-type": "application/json" }, body: JSON.stringify({
        type: "message", role: "assistant", model: "claude-sonnet-5-5", stop_reason: "end_turn",
        content: [{ type: "text", text: '{"order":[1]}' }] }) });
    });
    await p.evaluate(() => { localStorage.setItem("claude_key", "sk-ant-test"); localStorage.setItem("ai_precise", "1"); aiButton(); });
    await p.fill("#q", "그림");
    await p.waitForFunction(() => /Sonnet 5\.5가 고른 결과/.test(document.getElementById("count").textContent), null, { timeout: T });
    const b0 = (seen[0] || {}).body || {}, h0 = (seen[0] || {}).headers || {};
    out.claude = { n: seen.length, model: b0.model, ver: h0["anthropic-version"], browser: h0["anthropic-dangerous-direct-browser-access"],
                   beta: h0["anthropic-beta"], fallbacks: b0.fallbacks, fmt: ((b0.output_config || {}).format || {}).type,
                   body: /본문:/.test(((b0.messages || [])[0] || {}).content || ""), count: await p.textContent("#count"),
                   top: await p.evaluate(() => state.results[0] && state.results[0]._ai) };
    out.keybar = await p.evaluate(() => {            // 키 막대: 정밀 검색 AI 고르기 + 클로드 키 버튼
      const had = DATA.meta.embed; DATA.meta.embed = had || { dim: 8 }; keyBar();
      const sel = document.getElementById("rrSel"), r = { value: sel && sel.value, n: sel ? sel.options.length : 0,
        ckey: (document.getElementById("ckeyBtn") || {}).textContent || "" };
      DATA.meta.embed = had; document.getElementById("keybar").hidden = true; return r;
    });
    await p.evaluate(() => { localStorage.setItem("ai_precise", "0"); aiButton(); });
    await p.unroute("https://api.anthropic.com/v1/messages");

    await p.fill("#q", "베이크");
    await p.press("#q", "Enter");
    await p.waitForSelector(".card img", { timeout: T });
    await p.waitForFunction(() => [...document.querySelectorAll(".card img")].some(i => i.complete && i.naturalWidth > 0), null, { timeout: T });
    out.cards = await p.locator(".card").count();
    out.thumbsOk = await p.evaluate(() => [...document.querySelectorAll(".card img")].filter(i => i.naturalWidth > 0).length);

    await p.click(".card");                                          // 페이지 크게 보기
    await p.waitForFunction(() => { const i = document.getElementById("vimg"); return /img\/pages\//.test(i.src) && i.complete && i.naturalWidth > 0; }, null, { timeout: T });
    out.pageOk = true;

    // 페이지 그림이 드라이브에 없는 쪽 → 원본 PDF에서 그 쪽을 그려 보여 줌
    await p.click("#close");
    await p.fill("#q", "CLT");
    await p.press("#q", "Enter");
    await p.waitForFunction(() => document.querySelectorAll(".card").length > 0 && /CLT/.test(document.querySelector(".card").textContent), null, { timeout: T });
    await p.click(".card");
    await p.waitForFunction(() => { const c = document.getElementById("vcanvas"); return !c.hidden && c.width > 0; }, null, { timeout: T });
    out.fallbackOk = true;

    out.range = await p.evaluate(async big => {                       // 원본 일부만 받기
      const r = await fetch(big, { headers: { Range: "bytes=0-99" } });
      const buf = await r.arrayBuffer();
      return { status: r.status, len: buf.byteLength, cr: r.headers.get("content-range") || "" };
    }, BIG);

    const q = await ctx.newPage();                                   // 큰 원본 PDF 3쪽
    q.on("pageerror", e => errs.push("pdf: " + e.message));
    await q.goto(APP + "pdf.html?" + new URLSearchParams({ src: BIG, page: "3", name: "큰 파일" }));
    await q.waitForFunction(() => document.getElementById("total").textContent === "/ 3", null, { timeout: T });
    await q.waitForFunction(() => document.getElementById("num").value === "3" && document.getElementById("cv").width > 0, null, { timeout: T });
    out.pdfPages = 3;
    out.pdfDrawn = true;

    const href = await p.getAttribute("#vorig", "href");             // 색인된 교재의 '원본 열기'
    const o = await ctx.newPage();
    await o.goto(new URL(href, APP).href);
    await o.waitForFunction(() => document.getElementById("total").textContent === "/ 2", null, { timeout: T });
    out.origOk = true;

    // 열쇠가 끊긴 상태(드라이브가 거절) → 받아 둔 데이터로 열리고, 화면을 누르면 새 열쇠
    await p.evaluate(async () => {
      await new Promise(ok => {
        const r = indexedDB.open("drive-index", 1);
        r.onsuccess = () => { const tx = r.result.transaction("kv", "readwrite"); tx.objectStore("kv").put({ t: "BAD", exp: Date.now() + 3600e3 }, "token"); tx.oncomplete = ok; };
      });
      navigator.serviceWorker.controller.postMessage({ type: "drive-token" });
    });
    if (process.env.DEBUG) await p.addInitScript(() => navigator.serviceWorker && navigator.serviceWorker.addEventListener("message", e => console.log("SWMSG " + JSON.stringify(e.data))));
    await p.reload();
    await p.waitForFunction(() => /시각자료 페이지 2/.test(document.getElementById("status").textContent), null, { timeout: T });
    out.offline = await st();
    await p.waitForSelector("#dvBar", { timeout: T });
    await p.click("#q");
    await p.waitForFunction(() => (window.__gis || 0) >= 1, null, { timeout: T });
    out.renewed = await p.evaluate(() => window.__gis);
  } catch (e) {
    out.error = String(e && e.message || e);
  }
  out.errs = errs;
  await b.close();
  console.log(JSON.stringify(out));
  process.exit(out.error ? 1 : 0);
})();
