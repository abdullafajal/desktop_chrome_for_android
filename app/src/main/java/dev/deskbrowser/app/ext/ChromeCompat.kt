package dev.deskbrowser.app.ext

/**
 * A small script added to every converted Chrome extension (background and every page).
 * Gecko implements most of Chrome's extension API; this fills the Chrome-only gaps that
 * would otherwise throw "chrome.X is undefined" and stop the extension's scripts:
 *  - chrome.sidePanel  → the side panel page is the action popup / our docked side panel
 *  - chrome.offscreen  → a hidden iframe in the background page (same messaging)
 *  - chrome.tabGroups  → "no groups"
 *  - importScripts     → scripts are listed ahead of time by the converter
 */
object ChromeCompat {
    const val FILE = "__chrome_compat.js"

    val SCRIPT = """
(() => {
  const g = globalThis;
  const c = g.chrome || (g.chrome = {});
  const ok = (v) => Promise.resolve(v);
  const ev = () => ({ addListener() {}, removeListener() {}, hasListener() { return false; } });
  const define = (obj, key, value) => {
    try { if (obj && obj[key] === undefined) obj[key] = value; } catch (e) {}
  };

  // Side panel: shown as the action popup (docked on the right in landscape).
  const openPanel = () => {
    const a = c.action || c.browserAction;
    try { return a && a.openPopup ? Promise.resolve(a.openPopup()).catch(() => {}) : ok(); }
    catch (e) { return ok(); }
  };
  define(c, "sidePanel", {
    setPanelBehavior: () => ok(),
    getPanelBehavior: () => ok({ openPanelOnActionClick: true }),
    setOptions: () => ok(),
    getOptions: () => ok({ enabled: true }),
    open: () => openPanel(),
    close: () => ok(),
    onOpened: ev(), onClosed: ev(),
  });

  // Tab groups: Gecko has none.
  define(c, "tabGroups", {
    TAB_GROUP_ID_NONE: -1,
    Color: { GREY: "grey", BLUE: "blue", RED: "red", YELLOW: "yellow", GREEN: "green",
             PINK: "pink", PURPLE: "purple", CYAN: "cyan", ORANGE: "orange" },
    query: () => ok([]),
    get: () => Promise.reject(new Error("Tab groups are not supported in this browser")),
    update: () => ok(), move: () => ok(),
    onCreated: ev(), onUpdated: ev(), onRemoved: ev(), onMoved: ev(),
  });
  if (c.tabs) {
    define(c.tabs, "group", () => ok(-1));
    define(c.tabs, "ungroup", () => ok());
  }

  // Offscreen documents: a hidden iframe in this (background) page.
  if (typeof document !== "undefined") {
    let frame = null;
    define(c, "offscreen", {
      Reason: new Proxy({}, { get: (_, k) => String(k) }),
      createDocument: async ({ url }) => {
        if (frame) throw new Error("Only a single offscreen document may be created.");
        frame = document.createElement("iframe");
        frame.style.display = "none";
        frame.src = c.runtime.getURL(url);
        const loaded = new Promise((r) => frame.addEventListener("load", r, { once: true }));
        (document.body || document.documentElement).appendChild(frame);
        await loaded;
      },
      closeDocument: async () => { if (frame) frame.remove(); frame = null; },
      hasDocument: async () => !!frame,
    });
    if (c.runtime) {
      define(c.runtime, "getContexts", async (filter) => {
        const types = filter && filter.contextTypes;
        return frame && (!types || types.includes("OFFSCREEN_DOCUMENT"))
          ? [{ contextType: "OFFSCREEN_DOCUMENT", documentUrl: frame.src }] : [];
      });
    }
  }

  // Service-worker leftovers when the worker runs as a background page.
  if (typeof g.importScripts !== "function") g.importScripts = () => {};
  if (typeof g.skipWaiting !== "function") g.skipWaiting = () => ok();
  if (!g.clients) g.clients = { claim: () => ok(), matchAll: () => ok([]) };
})();
""".trimStart()
}
