let CFG = { adBlock: true, bgAudio: true, darkWeb: false, dataSaver: false, sniffer: true, popupBlock: true };

let port = null;
try {
  port = browser.runtime.connectNative("araby_bridge");
  port.onMessage.addListener((msg) => {
    if (!msg) return;
    if (msg.type === "config") {
      CFG = Object.assign(CFG, msg.data || {});
      browser.tabs.query({}).then((tabs) => {
        for (const t of tabs) {
          browser.tabs.sendMessage(t.id, { type: "config", data: CFG }).catch(() => {});
        }
      }).catch(() => {});
    } else if (msg.type === "cmd") {
      browser.tabs.query({ active: true }).then((tabs) => {
        for (const t of tabs) {
          browser.tabs.sendMessage(t.id, msg).catch(() => {});
        }
      }).catch(() => {});
    }
  });
} catch (_) {}

browser.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  if (!msg) return;
  if (msg.type === "getConfig") {
    sendResponse(CFG);
    return true;
  }
  if (port) {
    try { port.postMessage(msg); } catch (_) {}
  }
});
