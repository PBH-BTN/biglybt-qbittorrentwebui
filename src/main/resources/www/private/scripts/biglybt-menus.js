/* The native menu is a short-lived snapshot bound to the exact table selection. */
"use strict";

(() => {
    const qbt = window.qBittorrent;
    const { tr, api, el, ask, notice, icon, button, settings } = qbt.BiglyBT;
    const main = document.getElementById("biglybtMenu");
    const panels = [];
    let trigger, controller, hideTimer;

    function selection(scope) {
        const request = { scope };
        if (scope === "main") return request;
        const table = window.torrentsTable;
        if (scope === "download") request.hashes = table.selectedRowsIds().join("|");
        else {
            request.hashes = table.getCurrentTorrentID();
            if (scope === "file") {
                const selected = qbt.PropFiles.selectedFiles();
                if (selected.hash !== request.hashes)
                    throw new Error(tr("File list has changed", "文件列表已更改"));
                request.indexes = selected.indexes.join("|");
            }
            if (scope === "peer") request.peers = qbt.PropPeers.selectedPeers().join("|");
        }
        if (!request.hashes || request.indexes === "" || request.peers === "")
            throw new Error(tr("Select an item first", "请先选择一项"));
        return request;
    }

    function dismissFrom(index) {
        while (panels.length > index) {
            const { menu, anchor } = panels.pop();
            anchor.setAttribute("aria-expanded", "false");
            menu.remove();
        }
    }

    function hide(closeParent = false) {
        clearTimeout(hideTimer);
        controller?.abort();
        controller = null;
        dismissFrom(0);
        if (closeParent) trigger?.closest(".contextMenu")?.classList.remove("visible");
        trigger = null;
    }

    function leave() {
        clearTimeout(hideTimer);
        hideTimer = setTimeout(() => hide(), 320);
    }

    function place(menu, anchor) {
        const rect = anchor.getBoundingClientRect();
        const w = menu.offsetWidth, h = menu.offsetHeight;
        const maxX = document.documentElement.clientWidth - w - 3;
        const maxY = document.documentElement.clientHeight - h - 3;
        let x = anchor === main ? rect.left : rect.right - 1;
        const y = anchor === main ? rect.bottom : rect.top - 3;
        if (x > maxX && anchor !== main) x = rect.left - w + 1;
        menu.style.left = Math.max(3, Math.min(maxX, x)) + "px";
        menu.style.top = Math.max(3, Math.min(maxY, y)) + "px";
    }

    function popup(anchor) {
        const index = panels.length;
        const menu = el("div", "bb-menu");
        menu.setAttribute("role", "menu");
        menu.setAttribute("aria-label", anchor.textContent.trim());
        menu.addEventListener("mouseenter", () => clearTimeout(hideTimer));
        menu.addEventListener("mouseleave", leave);
        menu.addEventListener("click", event => event.stopPropagation());
        menu.addEventListener("scroll", () => dismissFrom(index + 1));
        menu.addEventListener("keydown", event => {
            event.stopPropagation();
            const choices = [...menu.querySelectorAll("button:not(:disabled)")];
            const pos = choices.indexOf(document.activeElement);
            switch (event.key) {
                case "ArrowDown":
                case "ArrowUp": {
                    const next = pos + (event.key === "ArrowDown" ? 1 : -1);
                    choices[(next + choices.length) % choices.length]?.focus();
                    break;
                }
                case "Home": choices[0]?.focus(); break;
                case "End": choices.at(-1)?.focus(); break;
                case "ArrowRight":
                    if (event.target.hasAttribute("aria-haspopup")) event.target.click();
                    break;
                case "ArrowLeft":
                    if (index === 0) hide();
                    else dismissFrom(index);
                    anchor.focus();
                    break;
                case "Escape": {
                    const target = trigger;
                    hide();
                    target?.focus();
                    break;
                }
                case "Tab": hide(); return;
                default: return;
            }
            event.preventDefault();
        });
        anchor.setAttribute("aria-expanded", "true");
        panels.push({ anchor, menu });
        document.body.append(menu);
        return menu;
    }

    function populate(menu, items, target, keyboard) {
        const index = panels.length;
        const anchor = panels[index - 1].anchor;
        menu.replaceChildren();
        for (const item of items || []) {
            if (item.type === "separator") {
                if (menu.lastChild?.nodeName === "BUTTON") menu.append(el("hr"));
                continue;
            }
            const submenu = item.type === "submenu";
            const openChild = focus => {
                if (panels[index]?.anchor !== entry) {
                    dismissFrom(index);
                    if (!entry.disabled && submenu)
                        populate(popup(entry), item.children, target, focus);
                }
                else if (focus) panels[index].menu.querySelector("button:not(:disabled)")?.focus();
            };
            const entry = button(null, () => submenu ? openChild(true) : invoke(item, target));
            const mark = el("span", "bb-menu-mark");
            if (item.client === "settings" || item.client === "preferences") mark.append(icon("configure"));
            const toggle = item.type === "check" || item.type === "radio";
            entry.setAttribute("role", toggle ? "menuitem" + (item.type === "check" ? "checkbox" : "radio") : "menuitem");
            if (toggle) {
                entry.setAttribute("aria-checked", String(!!item.checked));
                if (item.checked) mark.textContent = item.type === "check" ? "✓" : "●";
            }
            if (item.client) entry.dataset.client = item.client;
            const label = el("span", "bb-menu-copy", item.label);
            if (item.reason) {
                entry.title = item.reason;
                label.append(el("small", "", item.reason));
            }
            entry.disabled = item.enabled === false;
            entry.append(mark, label);
            if (submenu) {
                entry.setAttribute("aria-haspopup", "menu");
                entry.append(el("span", "bb-menu-arrow", "›"));
            }
            entry.addEventListener("mouseenter", () => openChild(false));
            menu.append(entry);
        }
        if (menu.lastChild?.nodeName === "HR") menu.lastChild.remove();
        if (!menu.childNodes.length)
            menu.append(el("div", "bb-empty", tr("No available actions", "没有可用操作")));
        place(menu, anchor);
        if (keyboard) menu.querySelector("button:not(:disabled)")?.focus();
    }

    async function invoke(item, target) {
        hide(true);
        if (item.client === "settings") return settings();
        if (item.client) {
            const actions = new Map([
                ["preferences", "preferencesLink"], ["add", "fileselectLink"],
                ["addLink", "downloadLink"], ["about", "aboutLink"], ["statistics", "StatisticsLink"]
            ]);
            const id = actions.get(item.client);
            if (id) document.getElementById(id)?.click();
            return;
        }
        const params = { ...target, id: item.id };
        if (item.input || item.confirm) {
            const value = await ask(item.label, item.confirm, item.input, tr("OK", "确定"));
            if (value === null) return;
            if (item.input) params.value = value;
            if (item.confirm) params.confirmed = true;
        }
        try {
            const result = await api("menus/invoke", params, true);
            if (result.message) notice(result.message);
            window.updateMainData?.();
            if (target.scope === "file") qbt.PropFiles?.updateData();
            if (target.scope === "peer") qbt.PropPeers?.updateData();
        }
        catch (error) { notice(error.message, true); }
    }

    async function show(anchor, keyboard = false) {
        clearTimeout(hideTimer);
        if (trigger === anchor) {
            if (keyboard) panels[0].menu.querySelector("button:not(:disabled)")?.focus();
            return;
        }
        hide();
        trigger = anchor;
        const abort = controller = new AbortController();
        const menu = popup(anchor);
        menu.append(el("div", "bb-empty", tr("Loading…", "正在加载…")));
        place(menu, anchor);
        try {
            const target = selection(anchor.dataset.biglyScope || "main");
            const data = await api("menus/list", target, false, abort.signal);
            if (!abort.signal.aborted) populate(menu, data.items, target, keyboard);
        }
        catch (error) {
            if (abort.signal.aborted) return;
            menu.replaceChildren(el("div", "bb-menu-error", error.message));
            place(menu, anchor);
        }
    }

    for (const anchor of [main, ...document.querySelectorAll("[data-bigly-scope]")]) {
        anchor.setAttribute("aria-expanded", "false");
        anchor.addEventListener("mouseenter", () => show(anchor));
        anchor.addEventListener("mouseleave", leave);
        anchor.addEventListener("click", event => {
            event.preventDefault();
            event.stopPropagation();
            show(anchor, event.detail === 0);
        });
        anchor.addEventListener("keydown", event => {
            if (["ArrowDown", "ArrowRight", "Enter", " "].includes(event.key)) {
                event.preventDefault();
                event.stopPropagation();
                show(anchor, true);
            }
        });
        const context = anchor.closest(".contextMenu");
        if (context) new MutationObserver(() => {
            if (trigger === anchor && !context.classList.contains("visible")) hide();
        }).observe(context, { attributes: true, attributeFilter: ["class"] });
    }
    document.addEventListener("pointerdown", event => {
        if (trigger && !trigger.contains(event.target) && !event.target.closest(".bb-menu")) hide();
    }, true);
    document.addEventListener("keydown", event => {
        if (trigger && event.key === "Escape") {
            event.preventDefault();
            event.stopPropagation();
            hide(true);
        }
    }, true);
    window.addEventListener("resize", () => hide());
    window.addEventListener("blur", () => hide());
    Object.freeze(qbt.BiglyBT);
})();
