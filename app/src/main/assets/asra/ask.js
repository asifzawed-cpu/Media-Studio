/* ASRA Ask: a letterbox question panel opened from ASRA's face.
   The main app's floating face opens it on a single tap. Pages without that face
   (CineFrame Studio) get their own movable face, using window.ASRA_FACE.
   Uses the Gemini or Claude key saved in ASRA Settings; settings are mirrored to
   the phone (AndroidAsk bridge) so every screen can use them. */
(function () {
  var CFG_KEY = "jarvis_apk_cfg_v1";
  var USE_KEY = "asra.askUse";
  var FACE_POS_KEY = "asra.facePos";
  var features = {};
  var order = [];
  var current = "";
  var built = false;
  var el = {};

  /* ---------- settings and usage memory ---------- */
  function readCfg() {
    var cfg = null;
    try { cfg = JSON.parse(localStorage.getItem(CFG_KEY) || "null"); } catch (e) { cfg = null; }
    try {
      if (window.AndroidAsk) {
        if (cfg) AndroidAsk.save(JSON.stringify(cfg));
        else cfg = JSON.parse(AndroidAsk.load() || "null");
      }
    } catch (e) { /* bridge missing or bad JSON */ }
    return cfg || {};
  }
  function readUse() {
    try { return JSON.parse(localStorage.getItem(USE_KEY) || "{}") || {}; } catch (e) { return {}; }
  }
  function bump(feat, text) {
    var u = readUse();
    u[feat] = u[feat] || {};
    u[feat][text] = (u[feat][text] || 0) + 1;
    var keys = Object.keys(u[feat]);
    if (keys.length > 40) {   // keep the 40 most used
      keys.sort(function (a, b) { return u[feat][b] - u[feat][a]; });
      var keep = {};
      keys.slice(0, 40).forEach(function (k) { keep[k] = u[feat][k]; });
      u[feat] = keep;
    }
    try { localStorage.setItem(USE_KEY, JSON.stringify(u)); } catch (e) {}
  }

  /* ---------- model call ---------- */
  function parseOk(r) { if (!r.ok) throw new Error("HTTP " + r.status); return r.json(); }

  function callModel(cfg, feature, hint, q) {
    var system = "You are ASRA, the help assistant for the Aetheria media app. The user is on: " + feature + ". " + hint +
      " " + (window.ASRA_APP_GUIDE || "") +
      " Answer in 1 to 3 short plain sentences. Then give up to 3 suggested changes, one per line, each starting with 'Edit: '." +
      " If a change is a CineFrame command, write it as JSON on that line, for example Edit: {\"action\":\"transition\",\"value\":\"fade\"}.";
    var provider = cfg.provider || "gemini";
    if (provider === "custom") return Promise.reject(new Error("this panel works with Gemini or Claude. Change the provider in ASRA Settings."));
    if (provider === "claude") {
      var ck = (cfg.keys && cfg.keys.claude) || "";
      if (!ck) return Promise.reject(new Error("add your Claude key in ASRA Settings first."));
      return fetch("https://api.anthropic.com/v1/messages", {
        method: "POST",
        headers: {
          "content-type": "application/json", "x-api-key": ck,
          "anthropic-version": "2023-06-01", "anthropic-dangerous-direct-browser-access": "true"
        },
        body: JSON.stringify({ model: cfg.model || "claude-haiku-5-5", max_tokens: 280, system: system,
          messages: [{ role: "user", content: q }] })
      }).then(parseOk).then(function (d) { return (d.content && d.content[0] && d.content[0].text) || ""; });
    }
    var gk = cfg.apiKey || "";
    if (!gk) return Promise.reject(new Error("add your Gemini key in ASRA Settings first."));
    var model = /^gemini/.test(cfg.model || "") ? cfg.model : "gemini-2.5-flash";
    return fetch("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent?key=" + encodeURIComponent(gk), {
      method: "POST", headers: { "content-type": "application/json" },
      body: JSON.stringify({ system_instruction: { parts: [{ text: system }] },
        contents: [{ role: "user", parts: [{ text: q }] }] })
    }).then(parseOk).then(function (d) {
      var parts = (d.candidates && d.candidates[0] && d.candidates[0].content && d.candidates[0].content.parts) || [];
      return parts.map(function (p) { return p.text || ""; }).join("").trim();
    });
  }

  /* ---------- actions: "Tap Photos", "Open Pictures" click the matching item on the screen ---------- */
  // Parses "Tap X" / "Open X" style text into the target name, or null
  function tapTarget(text) {
    var m = String(text || "").trim().match(/^(?:please\s+)?(?:tap|open|click|press|select|choose|go to|show)\s+(.+)$/i);
    if (!m) return null;
    var target = m[1].replace(/[?.!]+$/, "");
    var lk = target.match(/\blike\s+(.+)$/i);
    if (lk) target = lk[1].split(/,| or | and /i)[0];
    target = target.replace(/^(the|a|an|your|any)\s+/i, "")
      .replace(/\s+(folder|chip|tile|button|tab|option|icon|link|file)$/i, "").trim();
    if (!target || target.length > 30) return null;
    return target.toLowerCase();
  }
  // The on-screen element a tap command refers to, or null
  function findTarget(want) {
    var exact = null, part = null, partLen = 1e9;
    Array.prototype.forEach.call(document.querySelectorAll("button,[role=button],a,[data-name],[data-title],li,div"), function (e) {
      if (!isTappable(e)) return;
      var tx = (e.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
      var atl = ((e.getAttribute && (e.getAttribute("aria-label") || e.getAttribute("title"))) || "").trim().toLowerCase();
      if (!tx && !atl) return;
      if (atl === want) { if (!exact) exact = e; return; }
      if (!tx) tx = atl;
      if (tx === want) { if (!exact) exact = e; }
      else if (tx.indexOf(want) >= 0 && tx.length < partLen && tx.length < 120) { part = e; partLen = tx.length; }
    });
    return exact || part;
  }
  function runAction(text) {
    var want = tapTarget(text);
    if (!want) return false;
    var hit = findTarget(want);
    if (!hit) return false;
    hit.click();
    return true;
  }

  /* ---------- suggestions: most used first, then keyword match on the question ---------- */
  function words(s) { return String(s || "").toLowerCase().split(/[^a-z0-9]+/).filter(function (w) { return w.length > 2; }); }
  function suggestions() {
    var f = features[current] || {};
    var use = (readUse()[current]) || {};
    var typed = words(el.input ? el.input.value : "");
    var pool = {};
    (f.tips || []).forEach(function (t) { pool[t] = 0; });
    Object.keys(use).forEach(function (t) { pool[t] = use[t]; });
    var scored = Object.keys(pool).map(function (t) {
      var overlap = words(t).filter(function (w) { return typed.indexOf(w) >= 0; }).length;
      return { t: t, score: (pool[t] || 0) + overlap * 3 };
    });
    scored.sort(function (a, b) { return b.score - a.score; });
    return scored.slice(0, 4).map(function (x) { return x.t; });
  }
  // Steps that are on the screen right now (buttons, chips, folder names).
  // Destructive or sensitive items are never offered.
  function isTappable(e) {
    if (e.closest && e.closest("#asraLetter")) return false;
    var r = e.getBoundingClientRect();
    if (r.width < 8 || r.height < 8 || r.bottom < 0 || r.top > innerHeight || r.right < 0 || r.left > innerWidth) return false;
    var cs = getComputedStyle(e);
    if (cs.display === "none" || cs.visibility === "hidden" || cs.opacity === "0" || e.disabled) return false;
    if (!e.offsetParent && cs.position !== "fixed") return false;   // inside a closed menu or hidden page
    return true;
  }
  var BAD_STEP = /(delete|bin|trash|recycle|remove|move|copy|zip|rename|share|backup|restore|format|clear|reset|stream|stop|start|sign|buy|pay|log|upload|export|save|send|cancel|hide|lock|restart|close|ask|setting|help)/i;
  function screenSteps() {
    var out = [], seen = {};
    Array.prototype.forEach.call(document.querySelectorAll("button,[role=button],a,[data-name],li,div"), function (e) {
      if (!isTappable(e)) return;
      // The label is the first plain-name text inside the item (e.g. the folder name, not its icon)
      var lab = null;
      [e].concat(Array.prototype.slice.call(e.querySelectorAll("*"))).some(function (x) {
        if (x.children.length) return false;
        var t = (x.textContent || "").replace(/\s+/g, " ").trim();
        if (/^[A-Za-z][A-Za-z '\-&]{1,24}$/.test(t) && !BAD_STEP.test(t)) { lab = t; return true; }
        return false;
      });
      if (!lab) {   // icon-only buttons use their name (aria-label or title), e.g. "Photos"
        var al = (e.getAttribute && (e.getAttribute("aria-label") || e.getAttribute("title"))) || "";
        if (/^[A-Za-z][A-Za-z '\-&]{1,24}$/.test(al)) lab = al.trim();
      }
      if (!lab) return;
      if (NAV_STEP.test("Tap " + lab)) return;   // menus and layout taps move the screen: not offered
      if (readCfg().askNotToDo !== false && BAD_STEP.test(lab)) return;
      var k = lab.toLowerCase();
      if (seen[k]) return;
      seen[k] = 1;
      out.push("Tap " + lab);
    });
    return out.slice(0, 6);
  }
  function renderSuggestions() {
    el.sugg.innerHTML = "";
    var list = [], seenT = {};
    // Tap tips are offered only when the item is really on this screen
    screenSteps().concat(suggestions()).forEach(function (t) {
      if (seenT[t]) return;
      seenT[t] = 1;
      var want = tapTarget(t);
      if (want && !findTarget(want)) return;
      list.push(t);
    });
    list.slice(0, 6).forEach(function (t) {
      var b = document.createElement("button");
      b.type = "button";
      b.className = "lb-tip";
      b.textContent = t;
      b.onclick = function () {
        if (runAction(t)) { setStatus("Done: " + t); setTimeout(renderSuggestions, 800); return; }
        if (tapTarget(t)) { setStatus("Not on this screen: " + t); renderSuggestions(); return; }
        el.input.value = t; send();
      };
      el.sugg.appendChild(b);
    });
  }

  // Runs the safe on-screen steps one after another, keeping the panel open
  // Layout and menu taps change the screen, so run-all never uses them
  var NAV_STEP = /^tap (menu|show top bar|minimize top bar|previous|next|fullscreen|back|back to folder|select folder|how to use|open asra assistant|show as details)$/i;
  function autoRun() {
    var done = {}, n = 0, before = {};
    screenSteps().forEach(function (t) { before[t] = 1; });
    function step() {
      if (n >= 5) { setStatus("Stopped after 5 steps."); renderSuggestions(); return; }
      var next = screenSteps().filter(function (t) { return !done[t] && !BAD_STEP.test(t) && !NAV_STEP.test(t); })[0];
      if (!next) { setStatus("Finished: no more safe steps on this screen."); renderSuggestions(); return; }
      done[next] = 1;
      n += 1;
      runAction(next);
      setTimeout(function () {
        // A file, player or outside page took over the screen: stop at once
        if (document.hidden || !document.hasFocus()) { setStatus("Stopped: another app or page opened."); renderSuggestions(); return; }
        // If the screen changed (a menu or another view opened), stop instead of tapping on
        var now = screenSteps(), same = now.filter(function (t) { return before[t]; }).length;
        var total = Object.keys(before).length;
        if (now.length && total && same / total < 0.5) {
          setStatus("Screen changed; stopped. Tap Run again for this screen.");
          renderSuggestions();
          return;
        }
        setStatus("Step " + n + ": " + next);
        renderSuggestions();
        step();
      }, 900);
    }
    step();
  }

  /* ---------- answer rendering ---------- */
  var typing = null;
  function typeOut(text) {
    if (typing) clearInterval(typing);
    el.answer.textContent = "";
    var i = 0;
    typing = setInterval(function () {
      i += 3;
      el.answer.textContent = text.slice(0, i);
      if (i >= text.length) { clearInterval(typing); typing = null; }
    }, 14);
  }
  function setStatus(t) { if (typing) { clearInterval(typing); typing = null; } el.answer.textContent = t; }

  function apply(edit) {
    var f = features[current] || {};
    var m = edit.match(/\{[\s\S]*\}/);
    if (f.run && m) {
      try { f.run(m[0]); setStatus("Done."); el.edits.innerHTML = ""; return; }
      catch (e) { setStatus("Could not run that: " + e.message); return; }
    }
    el.input.value = edit;
    setStatus("Press TRANSMIT to get help with this change.");
  }

  function send() {
    var q = (el.input.value || "").trim();
    if (!q) { setStatus("Type a question first."); return; }
    bump(current, q);
    renderSuggestions();
    // Opening CineFrame is a direct action: no model call, and only claim it when it happened
    if (/\b(open|start|launch)\b[\s\S]*\b(cineframe|studio|video creator)\b/i.test(q)) {
      if (window.cineCommand) { setStatus("You're already in CineFrame Studio."); return; }
      try {
        if (window.AndroidDirectStorage && typeof AndroidDirectStorage.openCreateVideo === "function") {
          AndroidDirectStorage.openCreateVideo();
          setStatus("Opening CineFrame Studio.");
        } else {
          setStatus("CineFrame Studio opens in the Android app.");
        }
      } catch (e) { setStatus("Could not open CineFrame Studio: " + e.message); }
      return;
    }
    var f = features[current] || { hint: "" };
    setStatus("Working...");
    el.edits.innerHTML = "";
    callModel(readCfg(), current, f.hint || "", q).then(function (text) {
      var say = [], edits = [];
      text.split(/\n/).forEach(function (line) {
        line = line.trim();
        if (!line) return;
        if (/^edit:/i.test(line)) edits.push(line.replace(/^edit:\s*/i, ""));
        else say.push(line);
      });
      typeOut(say.join(" ") || text || "No answer came back.");
      var fe = features[current] || {};
      edits.slice(0, 3).forEach(function (e) {
        var hasCmd = !!(fe.run && /\{/.test(e));
        // Without a runner, show the words only (never the raw JSON); skip lines with no words
        var clean = hasCmd ? e : e.replace(/\{[\s\S]*\}/g, "").replace(/\s+/g, " ").trim();
        if (!clean) return;
        var b = document.createElement("button");
        b.type = "button";
        b.className = "lb-tip lb-edit";
        b.textContent = hasCmd ? "APPLY  " + e.replace(/\{[\s\S]*\}/, "").trim() : clean;
        b.onclick = function () {
          if (!hasCmd && runAction(clean)) { setStatus("Done: " + clean); return; }
          apply(clean);
        };
        el.edits.appendChild(b);
      });
    }).catch(function (e) {
      setStatus("No answer: " + (e && e.message ? e.message : e));
    });
  }

  /* ---------- letterbox panel ---------- */
  function setFeature(name) {
    current = name;
    el.feat.textContent = name.toUpperCase();
    Array.prototype.forEach.call(el.chips.children, function (c) {
      c.setAttribute("aria-pressed", c.getAttribute("data-f") === name ? "true" : "false");
    });
    renderSuggestions();
  }
  var STYLE_TITLES = { king: "ASRA // QUERY", future: "FUTURE LINK", scifi: "SCI-FI CHANNEL",
    loading: "LOADING...", welcome: "WELCOME TO THE FUTURE" };
  function applyLook() {
    var cfg = readCfg();
    var style = STYLE_TITLES[cfg.letterStyle] ? cfg.letterStyle : "king";
    var frame = cfg.letterFrame || "classic";
    var font = cfg.letterFont || "default";
    el.box.className = "style-" + style + " frame-" + frame + " font-" + font;
    el.title.textContent = (cfg.letterText || "").trim() || STYLE_TITLES[style];
    var face = cfg.letterFace || "anime";
    var src = face === "upload" ? (cfg.letterImg || "") : (face === "anime" ? (window.ASRA_FACE || "") : "");
    el.pic.innerHTML = "";
    if (src) {
      var im = document.createElement("img");
      im.src = src; im.alt = ""; im.draggable = false;
      el.pic.appendChild(im);
      el.pic.hidden = false;
    } else {
      el.pic.hidden = true;
    }
  }
  // Shrinks the title until it fits on one line
  function fitTitle() {
    var t = el.title, size = 18;
    t.style.fontSize = size + "px";
    while (t.scrollWidth > t.clientWidth && size > 11) { size -= 1; t.style.fontSize = size + "px"; }
  }
  // Puts the bubble next to ASRA's face, with a thought-bubble tail pointing to it
  function place() {
    var f = document.getElementById("jarvisFloat") || document.getElementById("asraAskFace");
    var r = f ? f.getBoundingClientRect() : { left: innerWidth - 70, top: innerHeight - 150, width: 56, height: 56, right: innerWidth - 14, bottom: innerHeight - 94 };
    var cx = r.left + r.width / 2, cy = r.top + r.height / 2;
    var pw = Math.min(340, innerWidth - 24);
    var ph = Math.min(el.panel.offsetHeight || 380, innerHeight - 40);
    var above = cy > innerHeight / 2;
    var left = Math.max(12, Math.min(cx - pw / 2, innerWidth - pw - 12));
    var top = above ? r.top - 30 - ph : r.bottom + 30;
    top = Math.max(12, Math.min(top, innerHeight - ph - 12));
    el.panel.style.width = pw + "px";
    el.panel.style.left = left + "px";
    el.panel.style.top = top + "px";
    el.panel.style.transformOrigin = ((cx - left) / pw * 100) + "% " + (above ? "100%" : "0%");
    var ax = Math.max(left + 30, Math.min(cx, left + pw - 30));
    var ay = above ? top + ph : top;
    var tx = cx, ty = above ? r.top : r.bottom;
    var t1 = { x: ax + (tx - ax) * 0.4, y: ay + (ty - ay) * 0.4, d: 14 };
    var t2 = { x: ax + (tx - ax) * 0.72, y: ay + (ty - ay) * 0.72, d: 8 };
    [[el.t1, t1], [el.t2, t2]].forEach(function (pair) {
      pair[0].style.width = pair[1].d + "px";
      pair[0].style.height = pair[1].d + "px";
      pair[0].style.left = (pair[1].x - pair[1].d / 2) + "px";
      pair[0].style.top = (pair[1].y - pair[1].d / 2) + "px";
    });
  }

  function open() {
    if (!built) return;
    if (el.box.classList.contains("open")) { close(); return; }   // the ASRA icon toggles it
    applyLook();
    el.box.hidden = false;
    requestAnimationFrame(function () { requestAnimationFrame(function () { place(); el.box.classList.add("open"); fitTitle(); }); });
    renderSuggestions();
    // no auto-focus: the keyboard would cover the panel
  }
  function close() {
    el.box.classList.remove("open");
    window.dispatchEvent(new CustomEvent("asra-letter-close"));
    setTimeout(function () { if (!el.box.classList.contains("open")) el.box.hidden = true; }, 480);
  }

  function build() {
    var css = [
      "#asraLetter{position:fixed;inset:0;z-index:9500;display:flex;align-items:center;justify-content:center;font:14px/1.45 system-ui,sans-serif;color:#d7f7ff;pointer-events:none}",
      "#asraLetter .lb-panel{pointer-events:auto}",
      "#asraLetter[hidden]{display:none}",
      "#asraLetter .lb-bar{position:absolute;left:0;right:0;height:50%;background:#000;pointer-events:none;transition:transform .5s cubic-bezier(.7,0,.2,1)}",
      "#asraLetter .lb-bar.top{top:0}#asraLetter .lb-bar.bot{bottom:0}",
      "#asraLetter.open .lb-bar.top{transform:translateY(-100%)}#asraLetter.open .lb-bar.bot{transform:translateY(100%)}",
      "#asraLetter .lb-panel{position:relative;width:calc(100% - 20px);max-width:520px;max-height:76vh;overflow:auto;padding:14px;box-sizing:border-box;",
      "background:linear-gradient(180deg,rgba(6,20,34,.96),rgba(3,10,20,.98));border:1px solid rgba(0,240,255,.55);border-radius:14px;",
      "box-shadow:0 0 22px rgba(0,240,255,.25),inset 0 0 40px rgba(0,240,255,.06);opacity:0;transform:scaleY(.2);transition:opacity .3s .15s,transform .5s .1s}",
      "#asraLetter.open .lb-panel{opacity:1;transform:scaleY(1)}",
      "#asraLetter .lb-panel:before{content:'';position:absolute;inset:0;pointer-events:none;border-radius:14px;background:repeating-linear-gradient(0deg,rgba(0,240,255,.04) 0 1px,transparent 1px 3px)}",
      "#asraLetter .lb-head{display:flex;align-items:center;gap:8px;font:700 12px ui-monospace,Menlo,Consolas,monospace;letter-spacing:.14em;color:#00f0ff;margin-bottom:10px}",
      "#asraLetter .lb-head .lb-feat{color:#ffd166;flex:1}",
      "#asraLetter .lb-x{background:none;border:1px solid rgba(0,240,255,.45);color:#00f0ff;border-radius:8px;min-width:36px;min-height:36px;font-size:18px}",
      "#asraLetter .lb-chips{display:flex;flex-wrap:wrap;gap:6px;margin-bottom:10px}",
      "#asraLetter button{font:inherit}",
      "#asraLetter .lb-chips button,#asraLetter .lb-tip{border:1px solid rgba(0,240,255,.35);background:rgba(0,240,255,.06);color:#bff6ff;border-radius:8px;padding:8px 10px;min-height:38px;text-align:left}",
      "#asraLetter .lb-chips button[aria-pressed=true]{border-color:#ffd166;color:#ffd166;box-shadow:0 0 10px rgba(255,209,102,.35)}",
      "#asraLetter .lb-sugg,#asraLetter .lb-edits{display:flex;flex-direction:column;gap:6px;margin:8px 0}",
      "#asraLetter .lb-sugg{flex-direction:row;flex-wrap:wrap;gap:6px}",
      "#asraLetter .lb-sugg .lb-tip{width:auto;min-height:0;padding:4px 10px;font-size:12px;line-height:1.3;border-radius:999px;text-align:center}",
      "#asraLetter .lb-auto{font:800 12px ui-monospace,Menlo,Consolas,monospace;letter-spacing:.16em;text-align:center;border-color:rgba(0,240,255,.8)!important;color:#00f0ff!important;margin-bottom:6px}",
      "#asraLetter .lb-edit{border-color:rgba(255,209,102,.55);color:#ffe9b0}",
      "#asraLetter textarea{width:100%;box-sizing:border-box;min-height:64px;border-radius:10px;border:1px solid rgba(0,240,255,.4);background:#020a14;color:#d7f7ff;padding:10px;font:inherit;outline:none}",
      "#asraLetter textarea:focus{box-shadow:0 0 12px rgba(0,240,255,.35)}",
      "#asraLetter .lb-go{margin-top:8px;width:100%;min-height:44px;border:0;border-radius:10px;background:linear-gradient(90deg,#00c2d6,#00f0ff);color:#021018;font:800 13px ui-monospace,Menlo,Consolas,monospace;letter-spacing:.2em}",
      "#asraLetter .lb-answer{white-space:pre-wrap;min-height:22px;margin-top:10px;color:#e6fbff}",
      "#asraLetter .lb-answer:after{content:'_';color:#00f0ff;animation:asraBlink 1s steps(1) infinite}",
      "@keyframes asraBlink{50%{opacity:0}}",
      "#asraLetter .lb-pic{position:absolute;left:10px;top:10px;width:54px;height:54px;border-radius:10px;overflow:hidden;border:1px solid rgba(0,240,255,.7);box-shadow:0 0 10px rgba(0,240,255,.4);z-index:2}",
      "#asraLetter .lb-pic[hidden]{display:none}",
      "#asraLetter .lb-pic img{width:100%;height:100%;object-fit:cover;display:block}",
      "#asraLetter .lb-panel{padding-top:72px}",
      "#asraLetter .lb-head{padding-left:72px}",
      "#asraLetter .lb-head{flex-wrap:nowrap}",
      "#asraLetter .lb-title{flex:1;min-width:0;display:block;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}",
      "#asraLetter .lb-feat{flex:0 0 auto}",
      "#asraLetter .lb-panel{padding:30px 34px 14px}",
      "#asraLetter .lb-grip{position:sticky;bottom:-14px;margin:12px -34px -14px;padding:8px 0 10px;text-align:center;cursor:ns-resize;touch-action:none;user-select:none;background:linear-gradient(180deg,transparent,rgba(0,240,255,.12))}",
      "#asraLetter .lb-grip span{display:block;width:64px;height:5px;margin:0 auto 6px;border-radius:3px;background:#00f0ff;box-shadow:0 0 8px #00f0ff}",
      "#asraLetter .lb-grip small{font:700 10px ui-monospace,Menlo,Consolas,monospace;letter-spacing:.2em;color:#7fdfff}",
      "#asraLetter.font-mono .lb-title{font-family:ui-monospace,Menlo,Consolas,monospace}",
      "#asraLetter.font-serif .lb-title{font-family:Georgia,'Times New Roman',serif;font-style:italic;letter-spacing:.04em}",
      "#asraLetter.font-display .lb-title{font-family:'Arial Black',Impact,sans-serif;letter-spacing:.02em}",
      "#asraLetter.font-script .lb-title{font-family:'Brush Script MT','Segoe Script',cursive;font-size:22px}",
      "#asraLetter.font-wide .lb-title{font-family:system-ui,sans-serif;font-weight:800;letter-spacing:.38em}",
      /* frames: each draws its own border and corners; the centre stays blank for the chat */
      "#asraLetter.frame-classic .lb-panel{border:2px double #d4a64a;box-shadow:inset 0 0 0 6px #0b0804,inset 0 0 0 7px #d4a64a,0 0 22px rgba(212,166,74,.25)}",
      "#asraLetter.frame-classic .lb-panel:after{content:'';position:absolute;inset:6px;pointer-events:none;border:1px solid rgba(212,166,74,.5);border-radius:8px;background:radial-gradient(circle at 0 0,#d4a64a 0 5px,transparent 6px),radial-gradient(circle at 100% 0,#d4a64a 0 5px,transparent 6px),radial-gradient(circle at 0 100%,#d4a64a 0 5px,transparent 6px),radial-gradient(circle at 100% 100%,#d4a64a 0 5px,transparent 6px)}",
      "#asraLetter.frame-rose .lb-panel{border:2px solid #f2b8b5;box-shadow:0 0 0 5px rgba(242,184,181,.12),inset 0 0 26px rgba(242,184,181,.12)}",
      "#asraLetter.frame-rose .lb-panel:after{content:'';position:absolute;inset:-6px;pointer-events:none;border-radius:18px;border:1px dashed rgba(242,184,181,.55)}",
      "#asraLetter.frame-dotted .lb-panel{border:4px dotted #ff5a5a;border-radius:6px;box-shadow:0 0 14px rgba(255,90,90,.35)}",
      "#asraLetter.frame-deco .lb-panel{border:5px solid #c9a227;border-radius:2px;box-shadow:inset 0 0 0 5px #05060a,inset 0 0 0 6px #c9a227}",
      "#asraLetter.frame-deco .lb-panel:after{content:'';position:absolute;left:-5px;right:-5px;top:-5px;height:10px;pointer-events:none;background:linear-gradient(90deg,transparent 0 30px,#c9a227 30px calc(100% - 30px),transparent calc(100% - 30px));opacity:.8}",
      "#asraLetter.frame-neon .lb-panel{border:1px solid #00f0ff;box-shadow:0 0 0 2px rgba(0,240,255,.25),0 0 28px rgba(0,240,255,.55),inset 0 0 22px rgba(0,240,255,.35)}",
      "#asraLetter.frame-wave .lb-panel{border:4px solid #4f6cff;border-radius:26px;box-shadow:0 0 0 3px #0a0f2a,0 0 18px rgba(79,108,255,.5)}",
      "#asraLetter.frame-plain .lb-panel{border:1px solid rgba(0,240,255,.55)}",
      "#asraLetter.style-future .lb-panel{border-color:#7cf3ff;background:linear-gradient(160deg,rgba(10,30,60,.96),rgba(30,8,50,.96));box-shadow:0 0 30px rgba(124,243,255,.35)}",
      "#asraLetter.style-future .lb-head{font-family:system-ui,sans-serif;letter-spacing:.3em;font-weight:300;color:#e0faff}",
      "#asraLetter.style-scifi .lb-panel{border-color:#00ff9c;background:#010806;box-shadow:0 0 18px rgba(0,255,156,.3)}",
      "#asraLetter.style-scifi .lb-head{color:#00ff9c}",
      "#asraLetter.style-scifi .lb-panel:before{background:repeating-linear-gradient(0deg,rgba(0,255,156,.07) 0 1px,transparent 1px 2px)}",
      "#asraLetter.style-loading .lb-title{position:relative;overflow:hidden}",
      "#asraLetter.style-loading .lb-title:after{content:'';position:absolute;left:0;right:0;bottom:-4px;height:2px;background:#00f0ff;animation:asraLoad 1.6s ease-in-out infinite}",
      "@keyframes asraLoad{0%{transform:translateX(-100%)}100%{transform:translateX(100%)}}",
      "#asraLetter.style-loading .lb-panel{border-color:#00f0ff}",
      "#asraLetter.style-welcome .lb-title{font-size:15px;letter-spacing:.2em;text-shadow:0 0 12px #00f0ff}",
      "#asraLetter.style-welcome .lb-panel{border-color:#ffd166;box-shadow:0 0 26px rgba(255,209,102,.3)}",
      "#asraLetter.style-welcome .lb-head{color:#ffd166}",
      /* small thought-bubble popover, placed next to ASRA's face */
      "#asraLetter{display:block;background:transparent}",
      "#asraLetter .lb-bar{display:none}",
      "#asraLetter .lb-panel{position:absolute;left:0;top:0;width:340px;max-width:calc(100vw - 24px);box-sizing:border-box;padding:22px 22px 12px;max-height:min(58vh,380px);overflow:visible;display:flex;flex-direction:column;border-radius:28px!important;transform:scale(.6);opacity:0;transition:opacity .25s,transform .35s cubic-bezier(.2,.8,.2,1)}",
      "#asraLetter.open .lb-panel{opacity:1;transform:scale(1)}",
      "#asraLetter .lb-grip{margin:12px -22px -12px;flex-shrink:0}",
      "#asraLetter .lb-body{flex:1 1 auto;min-height:0;overflow:auto;padding:2px 4px 2px 0}",
      "#asraLetter .lb-tl{position:absolute;border-radius:50%;background:rgba(6,20,34,.96);border:1px solid rgba(0,240,255,.6);box-shadow:0 0 10px rgba(0,240,255,.3);display:none;box-sizing:border-box}",
      "#asraLetter.open .lb-tl{display:block}",
      "#asraLetter.frame-classic .lb-tl{border-color:#d4a64a}",
      "#asraLetter.frame-rose .lb-tl{border-color:#f2b8b5}",
      "#asraLetter.frame-dotted .lb-tl{border-color:#ff5a5a}",
      "#asraLetter.frame-deco .lb-tl{border-color:#c9a227}",
      "#asraLetter.frame-neon .lb-tl{border-color:#00f0ff}",
      "#asraLetter.frame-wave .lb-tl{border-color:#4f6cff}",
      "#asraAskFace{position:fixed;z-index:9000;width:56px;height:56px;border-radius:50%;padding:0;border:2px solid rgba(0,240,255,.7);background:#04131c;box-shadow:0 0 14px rgba(0,240,255,.45);touch-action:none;overflow:hidden}",
      "#asraAskFace img{width:100%;height:100%;object-fit:cover;border-radius:50%;pointer-events:none;-webkit-user-drag:none}"
    ].join("");
    var st = document.createElement("style");
    st.textContent = css;
    document.head.appendChild(st);

    var box = document.createElement("div");
    box.id = "asraLetter";
    box.hidden = true;
    box.innerHTML = '<div class="lb-bar top"></div><div class="lb-bar bot"></div>';
    var panel = document.createElement("div");
    panel.className = "lb-panel";
    el.pic = document.createElement("div");
    el.pic.className = "lb-pic";
    el.pic.hidden = true;
    panel.appendChild(el.pic);
    var head = document.createElement("div");
    head.className = "lb-head";
    el.title = document.createElement("span");
    el.title.className = "lb-title";
    el.title.textContent = "ASRA // QUERY";
    head.appendChild(el.title);
    el.feat = document.createElement("span");
    el.feat.className = "lb-feat";
    var x = document.createElement("button");
    x.type = "button";
    x.className = "lb-x";
    x.setAttribute("aria-label", "Close");
    x.textContent = "×";
    x.onclick = close;
    head.appendChild(el.feat);
    head.appendChild(x);
    el.chips = document.createElement("div");
    el.chips.className = "lb-chips";
    order.forEach(function (name) {
      var c = document.createElement("button");
      c.type = "button";
      c.setAttribute("data-f", name);
      c.textContent = name;
      c.onclick = function () {
        setFeature(name);
        var go = features[name] && features[name].go;
        if (go) { try { go(); setStatus("Opening " + name + "."); } catch (e) { setStatus("Could not open " + name + "."); } }
      };
      el.chips.appendChild(c);
    });
    el.sugg = document.createElement("div");
    el.sugg.className = "lb-sugg";
    el.input = document.createElement("textarea");
    el.input.placeholder = "Ask how to do something, or how to edit it...";
    el.input.addEventListener("input", renderSuggestions);
    var go = document.createElement("button");
    go.type = "button";
    go.className = "lb-go";
    go.textContent = "TRANSMIT";
    go.onclick = send;
    el.answer = document.createElement("div");
    el.answer.className = "lb-answer";
    el.edits = document.createElement("div");
    el.edits.className = "lb-edits";

    panel.appendChild(head);
    var body = document.createElement("div");
    body.className = "lb-body";
    panel.appendChild(body);
    if (order.length > 1) body.appendChild(el.chips);
    el.auto = document.createElement("button");
    el.auto.type = "button";
    el.auto.className = "lb-tip lb-auto";
    el.auto.textContent = "RUN THE NEXT STEPS";
    el.auto.onclick = autoRun;
    body.appendChild(el.auto);
    body.appendChild(el.sugg);
    body.appendChild(el.input);
    body.appendChild(go);
    body.appendChild(el.answer);
    body.appendChild(el.edits);

    // Resize grip at the bottom: press and drag up or down to change the panel height
    var grip = document.createElement("div");
    grip.className = "lb-grip";
    grip.setAttribute("aria-label", "Drag to resize");
    grip.innerHTML = "<span></span><small>DRAG TO RESIZE</small>";
    panel.appendChild(grip);
    var RH_KEY = "asra.letterH", rs = null;
    function setH(h) {
      var max = Math.round(window.innerHeight * 0.95);
      h = Math.max(220, Math.min(h, max));
      panel.style.maxHeight = h + "px";
      panel.style.height = h + "px";
      el.panelH = h;
    }
    try { var sh = parseInt(localStorage.getItem(RH_KEY), 10); if (sh) setH(sh); } catch (e) {}
    grip.addEventListener("pointerdown", function (e) {
      rs = { y: e.clientY, h: panel.getBoundingClientRect().height };
      if (grip.setPointerCapture) grip.setPointerCapture(e.pointerId);
      e.preventDefault();
    });
    grip.addEventListener("pointermove", function (e) {
      if (!rs) return;
      setH(rs.h + (e.clientY - rs.y));
    });
    function endResize() {
      if (!rs) return;
      rs = null;
      try { localStorage.setItem(RH_KEY, String(Math.round(el.panelH || 0))); } catch (e) {}
    }
    grip.addEventListener("pointerup", endResize);
    grip.addEventListener("pointercancel", endResize);
    el.panel = panel;
    el.t1 = document.createElement("div");
    el.t1.className = "lb-tl";
    el.t2 = document.createElement("div");
    el.t2.className = "lb-tl";
    box.appendChild(el.t1);
    box.appendChild(el.t2);
    box.appendChild(panel);
    document.body.appendChild(box);
    // Any tap outside the letter closes it; the list behind keeps scrolling (touches pass through)
    document.addEventListener("click", function (e) {
      if (!e.isTrusted) return;   // the panel's own step taps are not a tap on the screen
      if (!el.box.classList.contains("open") || el.box.contains(e.target)) return;
      if (e.target.closest && e.target.closest("#jarvisFloat,#asraAskFace")) return;   // the icon toggles it
      e.stopPropagation(); e.preventDefault();
      close();
    }, true);
    el.box = box;
    built = true;
    if (order.length) setFeature(order[0]);
  }

  /* ---------- movable face (used only where the main app's face is absent) ---------- */
  function makeFace() {
    if (document.getElementById("jarvisFloat")) return;   // the main app already has the face
    var f = document.createElement("button");
    f.id = "asraAskFace";
    f.type = "button";
    f.setAttribute("aria-label", "Ask ASRA");
    var img = document.createElement("img");
    img.alt = "";
    img.draggable = false;
    img.src = window.ASRA_FACE || "";
    f.appendChild(img);
    document.body.appendChild(f);

    function place(x, y) {
      var w = f.offsetWidth || 56, h = f.offsetHeight || 56;
      x = Math.max(4, Math.min(x, window.innerWidth - w - 4));
      y = Math.max(4, Math.min(y, window.innerHeight - h - 4));
      f.style.left = x + "px"; f.style.top = y + "px";
      f.style.right = "auto"; f.style.bottom = "auto";
    }
    try {
      var s = JSON.parse(localStorage.getItem(FACE_POS_KEY) || "null");
      if (s && typeof s.x === "number") place(s.x, s.y);
      else { f.style.right = "12px"; f.style.bottom = "96px"; }
    } catch (e) { f.style.right = "12px"; f.style.bottom = "96px"; }

    var drag = null;
    f.addEventListener("pointerdown", function (e) {
      var r = f.getBoundingClientRect();
      drag = { dx: e.clientX - r.left, dy: e.clientY - r.top, sx: e.clientX, sy: e.clientY, moved: false };
      if (f.setPointerCapture) f.setPointerCapture(e.pointerId);
    });
    f.addEventListener("pointermove", function (e) {
      if (!drag) return;
      if (!drag.moved && Math.abs(e.clientX - drag.sx) + Math.abs(e.clientY - drag.sy) < 8) return;
      drag.moved = true;
      place(e.clientX - drag.dx, e.clientY - drag.dy);
    });
    f.addEventListener("pointerup", function () {
      if (!drag) return;
      var moved = drag.moved;
      drag = null;
      if (moved) {
        try { localStorage.setItem(FACE_POS_KEY, JSON.stringify({ x: parseInt(f.style.left, 10), y: parseInt(f.style.top, 10) })); } catch (e) {}
      } else {
        open();
      }
    });
    window.addEventListener("resize", function () {
      if (f.style.left) place(parseInt(f.style.left, 10), parseInt(f.style.top, 10));
    });
  }

  window.AsraAsk = {
    init: function (opts) {
      opts = opts || {};
      features = opts.features || {};
      order = Object.keys(features);
      var start = function () {
        if (built) return;
        build();
        makeFace();
        readCfg();
      };
      if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", start);
      else start();
    },
    open: function () { open(); }
  };
})();
