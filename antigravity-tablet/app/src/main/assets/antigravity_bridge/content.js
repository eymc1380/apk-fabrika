(function () {
  "use strict";

  function isVisible(el) {
    if (!el) return false;
    const rect = el.getBoundingClientRect();
    if (rect.width < 20 || rect.height < 16) return false;
    const style = window.getComputedStyle(el);
    return style.display !== "none" && style.visibility !== "hidden" && style.opacity !== "0";
  }

  function isEditable(el) {
    if (!el || !isVisible(el)) return false;
    const tag = (el.tagName || "").toUpperCase();
    if (tag === "TEXTAREA" && !el.disabled && !el.readOnly) return true;
    if (el.isContentEditable) return true;
    if (el.getAttribute && el.getAttribute("role") === "textbox") return true;
    return false;
  }

  function collectEditables(root, out) {
    if (!root) return;
    const nodes = root.querySelectorAll('textarea, [contenteditable="true"], [role="textbox"]');
    for (let i = 0; i < nodes.length; i++) {
      if (isEditable(nodes[i])) out.push(nodes[i]);
    }
    const all = root.querySelectorAll("*");
    for (let i = 0; i < all.length; i++) {
      if (all[i].shadowRoot) {
        collectEditables(all[i].shadowRoot, out);
      }
    }
  }

  function findChatInput() {
    let active = document.activeElement;
    while (active && active.shadowRoot && active.shadowRoot.activeElement) {
      active = active.shadowRoot.activeElement;
    }
    if (isEditable(active)) return active;

    const list = [];
    collectEditables(document, list);
    if (list.length === 0) return null;
    // Sohbet giriş kutusu genellikle sayfanın en altındaki görünür giriş alanıdır.
    list.sort((a, b) => b.getBoundingClientRect().bottom - a.getBoundingClientRect().bottom);
    return list[0];
  }

  function insertIntoInput(el, text) {
    el.focus();
    const tag = (el.tagName || "").toUpperCase();
    if (tag === "TEXTAREA" || tag === "INPUT") {
      const start = typeof el.selectionStart === "number" ? el.selectionStart : el.value.length;
      const end = typeof el.selectionEnd === "number" ? el.selectionEnd : el.value.length;
      const before = el.value.slice(0, start);
      const after = el.value.slice(end);
      const sep = before.length > 0 && !/\s$/.test(before) ? " " : "";
      const nextVal = before + sep + text + after;
      const proto = tag === "TEXTAREA" ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
      const desc = Object.getOwnPropertyDescriptor(proto, "value");
      if (desc && desc.set) {
        desc.set.call(el, nextVal);
      } else {
        el.value = nextVal;
      }
      const pos = (before + sep + text).length;
      try { el.setSelectionRange(pos, pos); } catch (_) {}
      el.dispatchEvent(new InputEvent("input", { bubbles: true, inputType: "insertText", data: text }));
      el.dispatchEvent(new Event("change", { bubbles: true }));
      return true;
    }

    if (el.isContentEditable) {
      const sel = window.getSelection();
      const range = document.createRange();
      range.selectNodeContents(el);
      range.collapse(false);
      sel.removeAllRanges();
      sel.addRange(range);
      const existing = el.textContent || "";
      const prefix = existing.length > 0 && !/\s$/.test(existing) ? " " : "";
      const ok = document.execCommand("insertText", false, prefix + text);
      if (!ok) {
        el.textContent = existing + prefix + text;
        el.dispatchEvent(new InputEvent("input", { bubbles: true, inputType: "insertText", data: text }));
      }
      return true;
    }
    return false;
  }

  try {
    const port = browser.runtime.connectNative("antigravity_bridge");
    port.onMessage.addListener((msg) => {
      if (!msg || msg.action !== "insertText" || typeof msg.text !== "string") return;
      const target = findChatInput();
      if (!target) {
        port.postMessage({ action: "insertResult", ok: false });
        return;
      }
      const ok = insertIntoInput(target, msg.text);
      port.postMessage({ action: "insertResult", ok: !!ok });
    });
  } catch (_) {}
})();
