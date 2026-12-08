package dev.deskbrowser.app.ext

/**
 * A small script added to every converted Chrome extension (background and every page).
 * Gecko implements most of Chrome's extension API; this fills the Chrome-only gaps that
 * would otherwise throw "chrome.X is undefined" and stop the extension's scripts:
 *  - chrome.sidePanel  → the side panel page is the action popup / our docked side panel
 *  - chrome.offscreen  → a hidden iframe in the background page (same messaging)
 *  - chrome.tabGroups  → "no groups"
 *  - importScripts     → scripts are listed ahead of time by the converter
 *  - chrome.debugger   → a DevTools-protocol subset: content scripts for the page, and
 *                        the app (DebuggerBridge) for real input and screenshots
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

  // ---- chrome.debugger: a DevTools-protocol subset on top of Gecko ----
  // Real touch/key input and screenshots go to the app through the built-in bridge
  // extension; page work runs as content scripts.
  if (c.debugger === undefined && c.runtime && c.scripting && c.tabs) {
    const BRIDGE = "bridge@deskbrowser.app";
    const attached = new Set();
    const mkEvent = () => {
      const ls = new Set();
      return {
        addListener: (f) => ls.add(f), removeListener: (f) => ls.delete(f), hasListener: (f) => ls.has(f),
        _emit: (...a) => ls.forEach((f) => { try { f(...a); } catch (e) { console.error(e); } }),
      };
    };
    const onEvent = mkEvent(), onDetach = mkEvent();
    const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
    const native = (payload) => c.runtime.sendMessage(BRIDGE, { __deskbridge: 1, payload: payload });
    const tabOf = (t) => {
      if (t && typeof t.tabId === "number") return t.tabId;
      if (t && t.targetId && /^\d+$/.test(String(t.targetId))) return Number(t.targetId);
      throw new Error("Only tab targets are supported");
    };
    const run = async (tabId, func, args, world) => {
      const res = await c.scripting.executeScript({ target: { tabId: tabId }, func: func, args: args || [], world: world || "ISOLATED" });
      const r = res && res[0];
      if (r && r.error) throw (r.error instanceof Error ? r.error : new Error(String(r.error)));
      return r ? r.result : undefined;
    };
    const activate = async (tabId) => {
      const t = await c.tabs.get(tabId);
      if (!t.active) { await c.tabs.update(tabId, { active: true }); await sleep(300); }
    };
    const metrics = (tabId) => run(tabId, () => {
      const v = window.visualViewport;
      const d = document.documentElement;
      return {
        ox: v ? v.offsetLeft : 0, oy: v ? v.offsetTop : 0,
        vw: v ? v.width : innerWidth, vh: v ? v.height : innerHeight, scale: v ? v.scale : 1,
        sx: scrollX, sy: scrollY, iw: innerWidth, ih: innerHeight,
        dw: d ? d.scrollWidth : innerWidth, dh: d ? d.scrollHeight : innerHeight,
        url: location.href, origin: location.origin,
      };
    });
    const point = async (tabId, x, y) => {
      const m = await metrics(tabId);
      return { fx: (x - m.ox) / m.vw, fy: (y - m.oy) / m.vh };
    };

    // ---- input
    const insertText = (tabId, text) => run(tabId, (t) => {
      const el = document.activeElement;
      try { if (document.execCommand("insertText", false, t)) return true; } catch (e) {}
      if (el && "value" in el) {
        const s = el.selectionStart == null ? el.value.length : el.selectionStart;
        const e2 = el.selectionEnd == null ? s : el.selectionEnd;
        el.value = el.value.slice(0, s) + t + el.value.slice(e2);
        try { el.selectionStart = el.selectionEnd = s + t.length; } catch (e) {}
        el.dispatchEvent(new InputEvent("input", { bubbles: true, data: t, inputType: "insertText" }));
        return true;
      }
      return false;
    }, [text]);

    const mouse = async (tabId, p) => {
      if (p.type === "mouseWheel") {
        await run(tabId, (x, y, dx, dy) => {
          let el = document.elementFromPoint(x, y);
          while (el && el !== document.documentElement && el !== document.body) {
            const s = getComputedStyle(el);
            const canY = /(auto|scroll)/.test(s.overflowY) && el.scrollHeight > el.clientHeight;
            const canX = /(auto|scroll)/.test(s.overflowX) && el.scrollWidth > el.clientWidth;
            if ((dy && canY) || (dx && canX)) { el.scrollBy(dx, dy); return; }
            el = el.parentElement;
          }
          window.scrollBy(dx, dy);
        }, [p.x || 0, p.y || 0, p.deltaX || 0, p.deltaY || 0]);
        return {};
      }
      if (p.button === "right") {
        if (p.type === "mouseReleased") {
          await run(tabId, (x, y) => {
            const el = document.elementFromPoint(x, y);
            if (el) el.dispatchEvent(new MouseEvent("contextmenu", { bubbles: true, cancelable: true, clientX: x, clientY: y, button: 2 }));
          }, [p.x, p.y]);
        }
        return {};
      }
      const action = { mousePressed: "down", mouseReleased: "up", mouseMoved: "move" }[p.type];
      if (!action) return {};
      await activate(tabId);
      const pt = await point(tabId, p.x, p.y);
      await native({ cmd: "mouse", action: action, fx: pt.fx, fy: pt.fy });
      return {};
    };

    const touch = async (tabId, p) => {
      const tp = (p.touchPoints && p.touchPoints[0]) || {};
      const type = { touchStart: "mousePressed", touchEnd: "mouseReleased", touchMove: "mouseMoved" }[p.type];
      if (!type) return {};
      return mouse(tabId, { type: type, x: tp.x, y: tp.y, button: "left" });
    };

    const key = async (tabId, p) => {
      const mods = p.modifiers || 0;
      const text = p.type === "char" ? (p.text || p.key) : p.text;
      const printable = typeof text === "string" && text.length > 0 && text !== "\r" && text !== "\n" && !(mods & 6);
      if (p.type === "keyUp") return {};
      if (printable) { await insertText(tabId, text); return {}; }
      if (p.type === "char") return {};
      await activate(tabId);
      await native({ cmd: "key", action: "press", key: p.key || "", code: p.code || "", modifiers: mods });
      return {};
    };

    const screenshot = async (tabId, p) => {
      await activate(tabId);
      const m = await metrics(tabId);
      const r = await native({
        cmd: "screenshot", format: p.format || "png", quality: p.quality || 80,
        width: Math.round(m.vw), height: Math.round(m.vh),
      });
      return { data: r.data };
    };

    // ---- runtime
    const remote = (v) => {
      if (v === undefined) return { type: "undefined" };
      if (v === null) return { type: "object", subtype: "null", value: null };
      if (typeof v === "object") {
        return { type: "object", subtype: Array.isArray(v) ? "array" : undefined, value: v,
                 description: Array.isArray(v) ? "Array(" + v.length + ")" : "Object" };
      }
      return { type: typeof v, value: v, description: String(v) };
    };
    const thrown = (text) => ({
      result: { type: "object", subtype: "error", className: "Error", description: text },
      exceptionDetails: { exceptionId: 1, text: "Uncaught", lineNumber: 0, columnNumber: 0,
        exception: { type: "object", subtype: "error", className: "Error", description: text } },
    });
    const evalIn = async (tabId, src, awaitPromise, nodeId, args) => {
      const out = await run(tabId, async (src2, awaitP, id, fnArgs) => {
        try {
          let v;
          if (id) {
            const el = id === 1 ? document : document.querySelector('[data-deskdbg="' + id + '"]');
            const fn = (0, eval)("(" + src2 + ")");
            v = fn.apply(el, fnArgs || []);
          } else {
            v = (0, eval)(src2);
          }
          if (awaitP && v && typeof v.then === "function") v = await v;
          if (v instanceof Node) v = { nodeName: v.nodeName };
          try { v = v === undefined ? undefined : JSON.parse(JSON.stringify(v)); } catch (e) { v = String(v); }
          return { ok: true, v: v };
        } catch (e) {
          return { ok: false, e: String((e && e.stack) || e) };
        }
      }, [src, !!awaitPromise, nodeId || 0, args || []], "MAIN");
      if (!out || !out.ok) return thrown(out ? out.e : "Evaluation failed");
      return { result: remote(out.v) };
    };

    // ---- DOM and accessibility (elements get a data-deskdbg id)
    const dom = (tabId, op, arg) => run(tabId, (op2, a) => {
      const W = window;
      W.__deskdbg = W.__deskdbg || { n: 2 };
      const idOf = (el) => {
        if (!el) return 0;
        if (el === document) return 1;
        if (!el.dataset) return 0;
        if (!el.dataset.deskdbg) el.dataset.deskdbg = String(W.__deskdbg.n++);
        return Number(el.dataset.deskdbg);
      };
      const byId = (id) => (id === 1 ? document : document.querySelector('[data-deskdbg="' + id + '"]'));
      const target = () => {
        const id = a.nodeId || a.backendNodeId || (a.objectId && Number(String(a.objectId).replace("node:", "")));
        const el = id ? byId(id) : null;
        if (!el) throw new Error("Could not find node with given id");
        return el;
      };
      const attrs = (el) => {
        const out = [];
        if (el.attributes) for (const at of el.attributes) if (at.name !== "data-deskdbg") out.push(at.name, at.value);
        return out;
      };
      const describe = (el) => ({
        nodeId: idOf(el), backendNodeId: idOf(el), nodeType: el.nodeType, nodeName: el.nodeName,
        localName: el.localName || "", nodeValue: "", childNodeCount: el.children ? el.children.length : 0,
        attributes: attrs(el),
      });
      const quad = (el) => {
        const r = el.getBoundingClientRect();
        return { q: [r.left, r.top, r.right, r.top, r.right, r.bottom, r.left, r.bottom], w: r.width, h: r.height };
      };
      switch (op2) {
        case "getDocument":
          return { root: { nodeId: 1, backendNodeId: 1, nodeType: 9, nodeName: "#document", localName: "",
            nodeValue: "", childNodeCount: 1, documentURL: location.href, baseURL: document.baseURI,
            children: document.documentElement ? [describe(document.documentElement)] : [] } };
        case "querySelector": {
          const root = a.nodeId ? byId(a.nodeId) : document;
          return { nodeId: idOf(root && root.querySelector(a.selector)) };
        }
        case "querySelectorAll": {
          const root = a.nodeId ? byId(a.nodeId) : document;
          return { nodeIds: root ? Array.from(root.querySelectorAll(a.selector)).map(idOf) : [] };
        }
        case "describeNode": return { node: describe(target()) };
        case "getOuterHTML": return { outerHTML: (target().outerHTML || "").replace(/ data-deskdbg="\d+"/g, "") };
        case "focus": target().focus(); return {};
        case "scrollIntoViewIfNeeded": target().scrollIntoView({ block: "center", inline: "center" }); return {};
        case "getBoxModel": {
          const b = quad(target());
          return { model: { content: b.q, padding: b.q, border: b.q, margin: b.q, width: b.w, height: b.h } };
        }
        case "getContentQuads": return { quads: [quad(target()).q] };
        case "resolveNode": {
          const el = target();
          return { object: { type: "object", subtype: "node", className: el.constructor.name,
            description: (el.nodeName || "").toLowerCase(), objectId: "node:" + idOf(el) } };
        }
        case "getNodeForLocation": {
          const id = idOf(document.elementFromPoint(a.x, a.y));
          return { backendNodeId: id, nodeId: id, frameId: "main" };
        }
        case "ax": {
          const ROLE = { A: "link", BUTTON: "button", TEXTAREA: "textbox", SELECT: "combobox", IMG: "image",
            H1: "heading", H2: "heading", H3: "heading", H4: "heading", H5: "heading", H6: "heading",
            NAV: "navigation", MAIN: "main", HEADER: "banner", FOOTER: "contentinfo", ASIDE: "complementary",
            UL: "list", OL: "list", LI: "listitem", TABLE: "table", TR: "row", TD: "cell", TH: "columnheader",
            FORM: "form", P: "paragraph", DIALOG: "dialog", LABEL: "LabelText", OPTION: "option",
            SUMMARY: "button", VIDEO: "video", AUDIO: "audio", IFRAME: "Iframe" };
          const INPUT = { checkbox: "checkbox", radio: "radio", button: "button", submit: "button", reset: "button",
            range: "slider", search: "searchbox", email: "textbox", password: "textbox", number: "spinbutton" };
          const roleOf = (el) => {
            const r = el.getAttribute("role");
            if (r) return r.split(" ")[0];
            if (el.tagName === "INPUT") return INPUT[el.type] || "textbox";
            if (el.isContentEditable && el.getAttribute("contenteditable") !== null) return "textbox";
            return ROLE[el.tagName] || "generic";
          };
          const text = (s) => (s || "").replace(/\s+/g, " ").trim().slice(0, 200);
          const nameOf = (el, role) => {
            const l = el.getAttribute("aria-label");
            if (l) return text(l);
            const lb = el.getAttribute("aria-labelledby");
            if (lb) return text(lb.split(" ").map((i) => { const n = document.getElementById(i); return n ? n.innerText : ""; }).join(" "));
            if (el.labels && el.labels.length) return text(el.labels[0].innerText);
            const alt = el.getAttribute("alt") || el.getAttribute("title") || el.getAttribute("placeholder");
            if (alt) return text(alt);
            if (["link", "button", "heading", "option", "listitem", "cell", "columnheader", "tab", "menuitem", "LabelText", "paragraph"].includes(role)) return text(el.innerText);
            return "";
          };
          const visible = (el) => {
            const r = el.getBoundingClientRect();
            if (r.width === 0 && r.height === 0 && el.children.length === 0) return false;
            const s = getComputedStyle(el);
            return s.display !== "none" && s.visibility !== "hidden";
          };
          const nodes = [];
          const walk = (el) => {
            if (nodes.length > 4000 || !visible(el)) return null;
            const role = roleOf(el);
            const node = { nodeId: String(idOf(el)), ignored: false, role: { type: "role", value: role },
              name: { type: "computedString", value: nameOf(el, role) }, childIds: [], backendDOMNodeId: idOf(el), properties: [] };
            if ("value" in el && typeof el.value === "string" && el.tagName !== "BUTTON") node.value = { type: "string", value: el.value };
            if (el.disabled) node.properties.push({ name: "disabled", value: { type: "boolean", value: true } });
            if (el.checked !== undefined && (role === "checkbox" || role === "radio")) node.properties.push({ name: "checked", value: { type: "tristate", value: String(!!el.checked) } });
            if (document.activeElement === el) node.properties.push({ name: "focused", value: { type: "boolean", value: true } });
            const level = /^H([1-6])$/.exec(el.tagName);
            if (level) node.properties.push({ name: "level", value: { type: "integer", value: Number(level[1]) } });
            nodes.push(node);
            if (role !== "generic" || !node.name.value) {
              for (const ch of el.children) { const n = walk(ch); if (n) node.childIds.push(n.nodeId); }
            }
            if (role === "generic" && !node.childIds.length) {
              const t = text(el.innerText);
              if (t) node.name.value = t; else node.ignored = true;
            }
            return node;
          };
          const root = walk(document.body || document.documentElement);
          if (root) root.role.value = "RootWebArea", root.name.value = document.title;
          return { nodes: nodes };
        }
      }
      throw new Error("Unsupported DOM operation " + op2);
    }, [op, arg || {}]);

    // ---- command table
    const NOOP = /(\.enable|\.disable)$|^Emulation\.|^Network\.set|^Page\.set|^Log\.|^Overlay\.|^Runtime\.runIfWaitingForDebugger$|^Target\.setAutoAttach$|^Target\.setDiscoverTargets$|^Debugger\.setSkipAllPauses$|^Page\.stopLoading$/;
    const command = async (tabId, method, p) => {
      if (!attached.has(tabId)) throw new Error("Debugger is not attached to the tab with id: " + tabId + ".");
      switch (method) {
        case "Page.captureScreenshot": return screenshot(tabId, p);
        case "Input.dispatchMouseEvent": return mouse(tabId, p);
        case "Input.dispatchTouchEvent": return touch(tabId, p);
        case "Input.dispatchKeyEvent": return key(tabId, p);
        case "Input.insertText": await insertText(tabId, p.text || ""); return {};
        case "Runtime.evaluate": return evalIn(tabId, p.expression, p.awaitPromise);
        case "Runtime.callFunctionOn": {
          const id = p.objectId && String(p.objectId).indexOf("node:") === 0 ? Number(String(p.objectId).slice(5)) : 0;
          const args = (p.arguments || []).map((x) => x.value);
          return evalIn(tabId, p.functionDeclaration, p.awaitPromise, id || 1, args);
        }
        case "Page.navigate": await c.tabs.update(tabId, { url: p.url }); return { frameId: "main", loaderId: String(Date.now()) };
        case "Page.reload": await c.tabs.reload(tabId, { bypassCache: !!p.ignoreCache }); return {};
        case "Page.bringToFront": await activate(tabId); return {};
        case "Page.getLayoutMetrics": {
          const m = await metrics(tabId);
          const layout = { pageX: m.sx, pageY: m.sy, clientWidth: m.iw, clientHeight: m.ih };
          const visual = { offsetX: m.ox, offsetY: m.oy, pageX: m.sx + m.ox, pageY: m.sy + m.oy,
            clientWidth: m.vw, clientHeight: m.vh, scale: m.scale, zoom: 1 };
          const content = { x: 0, y: 0, width: m.dw, height: m.dh };
          return { layoutViewport: layout, visualViewport: visual, contentSize: content,
            cssLayoutViewport: layout, cssVisualViewport: visual, cssContentSize: content };
        }
        case "Page.getFrameTree": {
          const m = await metrics(tabId);
          return { frameTree: { frame: { id: "main", loaderId: "", url: m.url, securityOrigin: m.origin, mimeType: "text/html" }, childFrames: [] } };
        }
        case "Page.addScriptToEvaluateOnNewDocument": return { identifier: "1" };
        case "Target.getTargetInfo": {
          const t = await c.tabs.get(tabId);
          return { targetInfo: { targetId: String(tabId), type: "page", title: t.title || "", url: t.url || "", attached: true } };
        }
        case "Browser.getVersion":
          return { protocolVersion: "1.3", product: "GeckoView", revision: "", userAgent: navigator.userAgent, jsVersion: "" };
        case "DOM.getDocument": case "DOM.querySelector": case "DOM.querySelectorAll": case "DOM.describeNode":
        case "DOM.getOuterHTML": case "DOM.focus": case "DOM.scrollIntoViewIfNeeded": case "DOM.getBoxModel":
        case "DOM.getContentQuads": case "DOM.resolveNode": case "DOM.getNodeForLocation":
          return dom(tabId, method.slice(4), p);
        case "Accessibility.getFullAXTree": return dom(tabId, "ax", p);
      }
      if (NOOP.test(method)) return {};
      throw new Error("'" + method + "' wasn't found");
    };

    // ---- events for attached tabs
    c.tabs.onUpdated.addListener((tabId, info, tab) => {
      if (!attached.has(tabId)) return;
      const src = { tabId: tabId };
      const ts = Date.now() / 1000;
      if (info.url) onEvent._emit(src, "Page.frameNavigated", { frame: { id: "main", loaderId: "", url: info.url, mimeType: "text/html" }, type: "Navigation" });
      if (info.status === "loading") onEvent._emit(src, "Page.frameStartedLoading", { frameId: "main" });
      if (info.status === "complete") {
        onEvent._emit(src, "Page.domContentEventFired", { timestamp: ts });
        onEvent._emit(src, "Page.loadEventFired", { timestamp: ts });
        onEvent._emit(src, "Page.frameStoppedLoading", { frameId: "main" });
      }
    });
    c.tabs.onRemoved.addListener((tabId) => {
      if (attached.delete(tabId)) onDetach._emit({ tabId: tabId }, "target_closed");
    });

    // Chrome-style callbacks with chrome.runtime.lastError, or promises.
    const withLastError = (err, fn) => {
      let set = false;
      try {
        Object.defineProperty(c.runtime, "lastError", { value: { message: err.message || String(err) }, configurable: true });
        set = true;
      } catch (e) {}
      try { fn(); } finally { if (set) { try { delete c.runtime.lastError; } catch (e) {} } }
    };
    const api = (fn) => function () {
      const args = Array.prototype.slice.call(arguments);
      const cb = typeof args[args.length - 1] === "function" ? args.pop() : null;
      const p = Promise.resolve().then(() => fn.apply(null, args));
      if (!cb) return p;
      p.then((r) => cb(r), (e) => { console.warn("chrome.debugger:", (e && e.message) || e); withLastError(e, () => cb()); });
      return undefined;
    };
    c.debugger = {
      attach: api(async (target) => { attached.add(tabOf(target)); }),
      detach: api(async (target) => {
        const id = tabOf(target);
        if (attached.delete(id)) onDetach._emit({ tabId: id }, "canceled_by_user");
      }),
      sendCommand: api((target, method, params) => command(tabOf(target), method, params || {})),
      getTargets: api(async () => (await c.tabs.query({})).map((t) => ({
        id: String(t.id), tabId: t.id, type: "page", title: t.title || "", url: t.url || "", attached: attached.has(t.id),
      }))),
      onEvent: onEvent,
      onDetach: onDetach,
      DetachReason: { CANCELED_BY_USER: "canceled_by_user", TARGET_CLOSED: "target_closed" },
      TargetInfoType: { PAGE: "page", BACKGROUND_PAGE: "background_page", WORKER: "worker", OTHER: "other" },
    };
  }

  // Service-worker leftovers when the worker runs as a background page.
  if (typeof g.importScripts !== "function") g.importScripts = () => {};
  if (typeof g.skipWaiting !== "function") g.skipWaiting = () => ok();
  if (!g.clients) g.clients = { claim: () => ok(), matchAll: () => ok([]) };
})();
""".trimStart()
}
