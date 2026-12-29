/* ASRA Ask: a small question box on each feature screen.
   Uses the provider and key saved in ASRA Settings (Gemini or Claude).
   The saved settings are mirrored to the phone (AndroidAsk bridge), so the
   CineFrame Studio screen can use the same key. */
(function () {
  var CFG_KEY = "jarvis_apk_cfg_v1";
  var features = {};
  var order = [];
  var current = "";
  var root, sheet, input, answer, sugg, chipsBox;

  function readCfg() {
    var cfg = null;
    try { cfg = JSON.parse(localStorage.getItem(CFG_KEY) || "null"); } catch (e) { cfg = null; }
    try {
      if (window.AndroidAsk) {
        if (cfg) AndroidAsk.save(JSON.stringify(cfg));
        else cfg = JSON.parse(AndroidAsk.load() || "null");
      }
    } catch (e) { /* bridge missing or bad JSON: fall through */ }
    return cfg || {};
  }

  function parseOk(r) {
    if (!r.ok) throw new Error("HTTP " + r.status);
    return r.json();
  }

  function callModel(cfg, feature, hint, q) {
    var system = "You are ASRA, the help assistant for the Aetheria media app. The user is on: " + feature + ". " + hint +
      " " + (window.ASRA_APP_GUIDE || "") +
      " Answer in 1 to 3 short plain sentences. Then give up to 3 suggested changes, one per line, each starting with 'Edit: '." +
      " If a change is a CineFrame command, write it as JSON on that line, for example Edit: {\"action\":\"transition\",\"value\":\"fade\"}.";
    var provider = cfg.provider || "gemini";
    if (provider === "custom") {
      return Promise.reject(new Error("this box works with Gemini or Claude. Change the provider in ASRA Settings."));
    }
    if (provider === "claude") {
      var ck = (cfg.keys && cfg.keys.claude) || "";
      if (!ck) return Promise.reject(new Error("add your Claude key in ASRA Settings first."));
      return fetch("https://api.anthropic.com/v1/messages", {
        method: "POST",
        headers: {
          "content-type": "application/json",
          "x-api-key": ck,
          "anthropic-version": "2023-06-01",
          "anthropic-dangerous-direct-browser-access": "true"
        },
        body: JSON.stringify({
          model: cfg.model || "claude-haiku-5-5",
          max_tokens: 280,
          system: system,
          messages: [{ role: "user", content: q }]
        })
      }).then(parseOk).then(function (d) {
        return (d.content && d.content[0] && d.content[0].text) || "";
      });
    }
    var gk = cfg.apiKey || "";
    if (!gk) return Promise.reject(new Error("add your Gemini key in ASRA Settings first."));
    var model = /^gemini/.test(cfg.model || "") ? cfg.model : "gemini-2.5-flash";
    var url = "https://generativelanguage.googleapis.com/v1beta/models/" + model +
      ":generateContent?key=" + encodeURIComponent(gk);
    return fetch(url, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        system_instruction: { parts: [{ text: system }] },
        contents: [{ role: "user", parts: [{ text: q }] }]
      })
    }).then(parseOk).then(function (d) {
      var parts = (d.candidates && d.candidates[0] && d.candidates[0].content && d.candidates[0].content.parts) || [];
      return parts.map(function (p) { return p.text || ""; }).join("").trim();
    });
  }

  function apply(edit) {
    var f = features[current] || {};
    var m = edit.match(/\{[\s\S]*\}/);
    if (f.run && m) {
      try { f.run(m[0]); answer.textContent = "Done."; sugg.innerHTML = ""; return; }
      catch (e) { answer.textContent = "Could not run that: " + e.message; return; }
    }
    input.value = edit;
    answer.textContent = "Tap Ask to get help with this change.";
  }

  function send() {
    var q = (input.value || "").trim();
    if (!q) { answer.textContent = "Type a question first."; return; }
    var f = features[current] || { hint: "" };
    answer.textContent = "Thinking...";
    sugg.innerHTML = "";
    callModel(readCfg(), current, f.hint || "", q).then(function (text) {
      var say = [], edits = [];
      text.split(/\n/).forEach(function (line) {
        line = line.trim();
        if (!line) return;
        if (/^edit:/i.test(line)) edits.push(line.replace(/^edit:\s*/i, ""));
        else say.push(line);
      });
      answer.textContent = say.join(" ") || text || "No answer came back.";
      edits.slice(0, 3).forEach(function (e) {
        var b = document.createElement("button");
        b.type = "button";
        var f = features[current] || {};
        b.textContent = (f.run && /\{/.test(e)) ? "Apply: " + e.replace(/\{[\s\S]*\}/, "").trim() + " " + (e.match(/\{[\s\S]*\}/) || [""])[0] : e;
        b.onclick = function () { apply(e); };
        sugg.appendChild(b);
      });
    }).catch(function (e) {
      answer.textContent = "Could not get an answer: " + (e && e.message ? e.message : e);
    });
  }

  function setFeature(name) {
    current = name;
    Array.prototype.forEach.call(chipsBox.children, function (c) {
      c.setAttribute("aria-pressed", c.getAttribute("data-f") === name ? "true" : "false");
    });
  }

  function build() {
    var css = "#asraAskBtn{position:fixed;left:12px;bottom:12px;z-index:9000;border:1px solid rgba(245,158,11,.7);" +
      "background:#0b1220;color:#fbbf24;border-radius:999px;padding:10px 14px;font:600 14px system-ui,sans-serif;" +
      "box-shadow:0 4px 14px rgba(0,0,0,.4)}" +
      "#asraAskSheet{position:fixed;left:8px;right:8px;bottom:8px;z-index:9001;max-height:72vh;overflow:auto;" +
      "background:#0b1220;color:#e2e8f0;border:1px solid rgba(245,158,11,.5);border-radius:16px;padding:14px;" +
      "font:14px/1.45 system-ui,sans-serif;box-shadow:0 10px 30px rgba(0,0,0,.6)}" +
      "#asraAskSheet[hidden]{display:none}" +
      "#asraAskSheet h3{margin:0 0 8px;font-size:16px;color:#fbbf24}" +
      "#asraAskSheet .chips{display:flex;flex-wrap:wrap;gap:6px;margin-bottom:8px}" +
      "#asraAskSheet .chips button,#asraAskSheet .sugg button,#asraAskSheet .row button{border:1px solid #334155;" +
      "background:#111c30;color:#e2e8f0;border-radius:10px;padding:8px 10px;font:inherit;min-height:40px;text-align:left}" +
      "#asraAskSheet .chips button[aria-pressed=true]{border-color:#f59e0b;color:#fbbf24}" +
      "#asraAskSheet textarea{width:100%;box-sizing:border-box;min-height:60px;border-radius:10px;border:1px solid #334155;" +
      "background:#050b16;color:#e2e8f0;padding:8px;font:inherit}" +
      "#asraAskSheet .row{display:flex;gap:8px;margin:8px 0}" +
      "#asraAskSheet .row button.go{background:#f59e0b;color:#111;border-color:#f59e0b;font-weight:700}" +
      "#asraAskSheet .answer{white-space:pre-wrap;min-height:20px;margin:6px 0}" +
      "#asraAskSheet .sugg{display:flex;flex-direction:column;gap:6px}" +
      "#asraAskSheet .close{float:right;background:none;border:0;color:#94a3b8;font-size:20px;min-width:40px;min-height:40px}";
    var st = document.createElement("style");
    st.textContent = css;
    document.head.appendChild(st);

    var btn = document.createElement("button");
    btn.id = "asraAskBtn";
    btn.type = "button";
    btn.style.touchAction = "none";
    document.body.appendChild(btn);

    // Label follows the space: full text when wide, short text when narrow
    function fitLabel() {
      btn.textContent = window.innerWidth < 420 ? "Ask" : "Ask ASRA";
    }
    fitLabel();

    // Move the button anywhere on screen; a short tap still opens the box
    var POS_KEY = "asra.askPos";
    function clampPos(x, y) {
      var w = btn.offsetWidth || 90, h = btn.offsetHeight || 40;
      return {
        x: Math.max(4, Math.min(x, window.innerWidth - w - 4)),
        y: Math.max(4, Math.min(y, window.innerHeight - h - 4))
      };
    }
    function placeBtn(x, y) {
      var c = clampPos(x, y);
      btn.style.left = c.x + "px";
      btn.style.top = c.y + "px";
      btn.style.bottom = "auto";
      btn.style.right = "auto";
    }
    try {
      var saved = JSON.parse(localStorage.getItem(POS_KEY) || "null");
      if (saved && typeof saved.x === "number") placeBtn(saved.x, saved.y);
    } catch (e) { /* no saved position */ }
    var drag = null;
    btn.addEventListener("pointerdown", function (e) {
      var r = btn.getBoundingClientRect();
      drag = { dx: e.clientX - r.left, dy: e.clientY - r.top, sx: e.clientX, sy: e.clientY, moved: false };
      btn.setPointerCapture && btn.setPointerCapture(e.pointerId);
    });
    btn.addEventListener("pointermove", function (e) {
      if (!drag) return;
      if (!drag.moved && Math.abs(e.clientX - drag.sx) + Math.abs(e.clientY - drag.sy) < 8) return;
      drag.moved = true;
      placeBtn(e.clientX - drag.dx, e.clientY - drag.dy);
    });
    btn.addEventListener("pointerup", function () {
      if (!drag) return;
      var moved = drag.moved;
      drag = null;
      if (moved) {
        try { localStorage.setItem(POS_KEY, JSON.stringify({ x: parseInt(btn.style.left, 10), y: parseInt(btn.style.top, 10) })); } catch (e) {}
      } else {
        sheet.hidden = !sheet.hidden;
      }
    });
    window.addEventListener("resize", function () {
      fitLabel();
      if (btn.style.left) placeBtn(parseInt(btn.style.left, 10), parseInt(btn.style.top, 10));
    });

    sheet = document.createElement("div");
    sheet.id = "asraAskSheet";
    sheet.hidden = true;
    sheet.innerHTML = "";
    var close = document.createElement("button");
    close.className = "close";
    close.type = "button";
    close.setAttribute("aria-label", "Close");
    close.textContent = "×";
    close.onclick = function () { sheet.hidden = true; };
    var h = document.createElement("h3");
    h.textContent = "Ask ASRA about this screen";
    chipsBox = document.createElement("div");
    chipsBox.className = "chips";
    order.forEach(function (name) {
      var c = document.createElement("button");
      c.type = "button";
      c.setAttribute("data-f", name);
      c.textContent = name;
      c.onclick = function () { setFeature(name); };
      chipsBox.appendChild(c);
    });
    input = document.createElement("textarea");
    input.placeholder = "Ask how to do something, or how to edit it...";
    answer = document.createElement("div");
    answer.className = "answer";
    sugg = document.createElement("div");
    sugg.className = "sugg";
    var row = document.createElement("div");
    row.className = "row";
    var go = document.createElement("button");
    go.type = "button";
    go.className = "go";
    go.textContent = "Ask";
    go.onclick = send;
    row.appendChild(go);

    sheet.appendChild(close);
    sheet.appendChild(h);
    if (order.length > 1) sheet.appendChild(chipsBox);
    sheet.appendChild(input);
    sheet.appendChild(row);
    sheet.appendChild(answer);
    sheet.appendChild(sugg);
    document.body.appendChild(sheet);
    if (order.length) setFeature(order[0]);
  }

  window.AsraAsk = {
    init: function (opts) {
      opts = opts || {};
      features = opts.features || {};
      order = Object.keys(features);
      var start = function () { if (!root) { root = true; build(); readCfg(); } };
      if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", start);
      else start();
    }
  };
})();
