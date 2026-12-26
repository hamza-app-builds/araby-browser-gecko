(function () {
  let CFG = { adBlock: true, bgAudio: true, darkWeb: false, dataSaver: false, sniffer: true, popupBlock: true };

  function applyAll() {
    try {
      // 1) Background Audio Visibility Shim (keeps YouTube/Facebook/any video audio playing on screen lock!)
      if (CFG.bgAudio && !window.__arabyBgPatched) {
        window.__arabyBgPatched = true;
        try {
          Object.defineProperty(document, "hidden", { get: () => false, configurable: true });
          Object.defineProperty(document, "visibilityState", { get: () => "visible", configurable: true });
          window.addEventListener("visibilitychange", (e) => e.stopImmediatePropagation(), true);
          document.addEventListener("visibilitychange", (e) => e.stopImmediatePropagation(), true);
          window.addEventListener("pagehide", (e) => e.stopImmediatePropagation(), true);
        } catch (_) {}
      }

      // 2) YouTube & Web Ad Shield
      let adStyle = document.getElementById("araby_gecko_adcss");
      if (CFG.adBlock) {
        if (!adStyle) {
          adStyle = document.createElement("style");
          adStyle.id = "araby_gecko_adcss";
          adStyle.textContent = 'ytm-promoted-sparkles-web-renderer,ytm-promoted-video-renderer,ytd-ad-slot-renderer,.ytp-ad-overlay-container,.ytp-ad-message-container,ins.adsbygoogle,[id*="google_ads"],[class*="ad-banner"]{display:none!important;height:0!important;}';
          (document.head || document.documentElement).appendChild(adStyle);
        }
        if (!window.__arabyYtLoop) {
          window.__arabyYtLoop = setInterval(() => {
            if (!CFG.adBlock) return;
            try {
              const skip = document.querySelector(".ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button");
              if (skip) skip.click();
              if (document.querySelector(".ad-showing,.ad-interrupting")) {
                const v = document.querySelector("video");
                if (v && v.duration && isFinite(v.duration)) { v.muted = true; v.currentTime = v.duration; }
              }
            } catch (_) {}
          }, 600);
        }
      } else if (adStyle) {
        adStyle.remove();
      }

      // 3) Smart Dark Reader
      let darkStyle = document.getElementById("araby_gecko_darkcss");
      if (CFG.darkWeb) {
        if (!darkStyle) {
          darkStyle = document.createElement("style");
          darkStyle.id = "araby_gecko_darkcss";
          darkStyle.textContent = "html{filter:invert(92%) hue-rotate(180deg)!important;background:#111!important;}img,video,picture,canvas,svg,iframe{filter:invert(100%) hue-rotate(180deg)!important;}";
          (document.head || document.documentElement).appendChild(darkStyle);
        }
      } else if (darkStyle) {
        darkStyle.remove();
      }

      // 4) Data Saver Mode (hide heavy images + disable autoplay!)
      let dsStyle = document.getElementById("araby_gecko_dsc");
      if (CFG.dataSaver) {
        if (!dsStyle) {
          dsStyle = document.createElement("style");
          dsStyle.id = "araby_gecko_dsc";
          dsStyle.textContent = "img,picture{opacity:.08!important;max-height:48px!important;}";
          (document.head || document.documentElement).appendChild(dsStyle);
        }
        document.querySelectorAll("video").forEach((v) => { v.autoplay = false; v.preload = "none"; });
      } else if (dsStyle) {
        dsStyle.remove();
      }
    } catch (_) {}
  }

  function scanMedia() {
    if (!CFG.sniffer) return;
    try {
      const found = [];
      document.querySelectorAll("video,audio,source").forEach((el) => {
        const u = el.currentSrc || el.src || el.getAttribute("src");
        if (u && u.indexOf("http") === 0 && found.indexOf(u) < 0) found.push(u);
      });
      if (found.length) {
        browser.runtime.sendMessage({ type: "mediaFound", urls: found }).catch(() => {});
      }
    } catch (_) {}
  }

  function toggleReader() {
    const prev = document.getElementById("araby_gecko_reader");
    if (prev) { prev.remove(); return; }
    const art = document.querySelector("article,main,[role='main']") || document.body;
    const html = Array.from(art.querySelectorAll("h1,h2,h3,p,li")).map((e) => `<${e.tagName.toLowerCase()}>${e.innerText}</${e.tagName.toLowerCase()}>`).join("");
    const ov = document.createElement("div");
    ov.id = "araby_gecko_reader";
    ov.style.cssText = "position:fixed;inset:0;z-index:2147483647;background:#fbf7ef;color:#1e293b;overflow:auto;padding:22px 18px 80px;font-family:sans-serif;font-size:19px;line-height:1.9;direction:auto;";
    ov.innerHTML = `<div style="display:flex;justify-content:space-between;align-items:center;border-bottom:1px solid #d6cbb5;padding-bottom:10px;margin-bottom:12px"><b>📖 وضع القراءة الصافي</b><button onclick="this.parentNode.parentNode.remove()" style="background:#dc2626;color:#fff;border:none;border-radius:10px;padding:6px 14px;font-weight:bold">✕ إغلاق</button></div><h1 style="font-size:23px">${document.title || ""}</h1>${html}`;
    document.body.appendChild(ov);
  }

  function runBatchGrab() {
    const items = [];
    const seen = {};
    document.querySelectorAll("img").forEach((im) => {
      const u = im.currentSrc || im.src;
      if (u && u.indexOf("http") === 0 && !seen[u] && (im.naturalWidth >= 150 || !im.naturalWidth)) {
        seen[u] = 1;
        items.push({ type: "image", url: u, name: (u.split("/").pop() || "img.jpg").split("?")[0] });
      }
    });
    document.querySelectorAll("a[href],video,source").forEach((el) => {
      const u = el.href || el.currentSrc || el.src;
      if (u && /\.(pdf|mp4|mp3|m4a|zip|rar|apk|webm)(\?|$)/i.test(u) && !seen[u]) {
        seen[u] = 1;
        items.push({ type: "file", url: u, name: (u.split("/").pop() || "file").split("?")[0] });
      }
    });
    browser.runtime.sendMessage({ type: "batchFound", items: items.slice(0, 80) }).catch(() => {});
  }

  function runFind(query) {
    if (!query) return;
    try { window.find(query, false, false, true); } catch (_) {}
  }

  browser.runtime.sendMessage({ type: "getConfig" }).then((c) => {
    if (c) CFG = Object.assign(CFG, c);
    applyAll();
  }).catch(() => applyAll());

  browser.runtime.onMessage.addListener((msg) => {
    if (!msg) return;
    if (msg.type === "config") { CFG = Object.assign(CFG, msg.data || {}); applyAll(); }
    else if (msg.type === "cmd") {
      if (msg.action === "reader") toggleReader();
      else if (msg.action === "batch") runBatchGrab();
      else if (msg.action === "find") runFind(msg.query || "");
      else if (msg.action === "speak") {
        const txt = (document.body && document.body.innerText || "").slice(0, 2500);
        browser.runtime.sendMessage({ type: "speakText", text: txt }).catch(() => {});
      }
    }
  });

  document.addEventListener("DOMContentLoaded", () => { applyAll(); scanMedia(); });
  setInterval(scanMedia, 2500);
})();
