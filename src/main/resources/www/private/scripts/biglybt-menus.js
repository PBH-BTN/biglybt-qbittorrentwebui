/* Mirror the host menu bar when available. Table menus stay bound to their selection. */
"use strict";

(() => {
    const qbt = window.qBittorrent;
    const { tr, api, el, ask, notice, icon, button, settings } = qbt.BiglyBT;
    const main = document.getElementById("biglybtMenu");
    const panels = [];
    let trigger, controller, hideTimer, refreshTimer;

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
            const { menu, anchor, close } = panels.pop();
            close?.();
            anchor.setAttribute("aria-expanded", "false");
            menu.remove();
        }
    }

    function hide(closeParent = false) {
        clearTimeout(hideTimer);
        clearTimeout(refreshTimer);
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

    function popup(anchor, keyboard) {
        const index = panels.length;
        const menu = el("div", "bb-menu");
        menu.setAttribute("role", "menu");
        menu.setAttribute("aria-label", anchor.textContent.trim());
        menu.addEventListener("mouseenter", () => clearTimeout(hideTimer));
        menu.addEventListener("mouseleave", leave);
        menu.addEventListener("click", event => event.stopPropagation());
        menu.addEventListener("scroll", () => {
            if (menu.isConnected) dismissFrom(index + 1);
        });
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
                case "Tab": hide(); return;
                default: return;
            }
            event.preventDefault();
        });
        anchor.setAttribute("aria-expanded", "true");
        const panel = { anchor, menu, index, keyboard, entries: new Map() };
        panels.push(panel);
        menu.append(el("div", "bb-empty", tr("Loading…", "正在加载…")));
        document.body.append(menu);
        place(menu, anchor);
        return panel;
    }

    function focusFirst(panel) {
        const first = panel.menu.querySelector("button:enabled");
        panel.keyboard = !first;
        first?.focus({ preventScroll: true });
    }

    function createRow(panel) {
        const row = {};
        const open = focus => {
            const { entry, item, target } = row;
            if (!entry.isConnected) return;
            const index = panel.index + 1;
            if (panels[index]?.anchor === entry) {
                if (focus) focusFirst(panels[index]);
                return;
            }
            dismissFrom(index);
            if (entry.disabled || item.type !== "submenu") return;
            const child = popup(entry, focus);
            if (target.mainBar && !target.popup) openBar(child, { ...target, menuId: item.id });
            else populate(child, item.items || item.children, target);
        };
        row.entry = button(null, () => row.item.type === "submenu" ? open(true) : invoke(row.item, row.target));
        row.entry.addEventListener("mouseenter", () => open(false));
        row.entry.addEventListener("focus", () => {
            if (panels[panel.index + 1]?.anchor !== row.entry) dismissFrom(panel.index + 1);
        });
        return row;
    }

    function drawRow({ entry, item, target }) {
        const mark = el("span", "bb-menu-mark");
        if (item.image?.startsWith("data:image/png;base64,")) {
            const image = el("img", "bb-icon bb-swt-icon");
            image.alt = "";
            image.draggable = false;
            image.src = item.image;
            mark.append(image);
        }
        else if (["settings", "preferences", "desktop"].includes(item.client)) mark.append(icon("configure"));
        if (item.swt || target.mainBar) entry.dataset.swt = "true";
        else delete entry.dataset.swt;
        if (item.client) entry.dataset.client = item.client;
        const toggle = item.type === "check" || item.type === "radio";
        entry.setAttribute("role", toggle ? "menuitem" + (item.type === "check" ? "checkbox" : "radio") : "menuitem");
        if (toggle) {
            entry.setAttribute("aria-checked", String(!!item.checked));
            if (item.checked) mark.append(el("span", "bb-menu-check", item.type === "check" ? "✓" : "●"));
        }
        const [text, shortcut] = item.label.split("\t", 2);
        const label = el("span", "bb-menu-copy", text);
        entry.title = item.tip || item.reason || "";
        if (item.reason) {
            if (!item.swt) label.append(el("small", "", item.reason));
            entry.setAttribute("aria-description", item.reason);
        }
        else entry.removeAttribute("aria-description");
        entry.disabled = item.enabled === false;
        entry.setAttribute("aria-disabled", String(entry.disabled));
        entry.replaceChildren(mark, label);
        if (item.shortcut || shortcut) entry.append(el("span", "bb-menu-shortcut", item.shortcut || shortcut));
        if (item.type === "submenu") {
            entry.setAttribute("aria-haspopup", "menu");
            if (!entry.hasAttribute("aria-expanded")) entry.setAttribute("aria-expanded", "false");
            entry.append(el("span", "bb-menu-arrow", "›"));
        }
    }

    // Keep live rows and their open children attached while labels, icons or
    // checked states change. PIF action IDs rotate independently of the text.
    function populate(panel, items, target) {
        const { menu, anchor, index } = panel;
        const child = panels[index + 1];
        const entries = new Map();
        const nodes = [];
        let branch;
        for (const [i, item] of (items || []).entries()) {
            if (item.separator || item.type === "separator") {
                if (nodes.at(-1)?.nodeName === "BUTTON")
                    nodes.push(menu.children[nodes.length]?.nodeName === "HR" ? menu.children[nodes.length] : el("hr"));
                continue;
            }
            const native = target.mainBar && !item.client;
            const key = item.type + ":" + (native ? target.id + ":" + (item.key || item.id)
                : item.client || i + ":" + item.label);
            const row = panel.entries.get(key) || createRow(panel);
            row.item = item;
            row.target = item.client ? { scope: "main" } : target;
            const signature = JSON.stringify([item.label, item.enabled, item.checked, item.image, item.tip,
                item.reason, item.shortcut, item.swt]);
            if (row.signature !== signature) {
                row.signature = signature;
                drawRow(row);
            }
            entries.set(key, row);
            nodes.push(row.entry);
            if (child?.anchor === row.entry && !row.entry.disabled) branch = row;
        }
        if (child && !branch) dismissFrom(index + 1);
        if (nodes.at(-1)?.nodeName === "HR") nodes.pop();
        if (!nodes.length) nodes.push(el("div", "bb-empty", tr("No available actions", "没有可用操作")));
        panel.entries = entries;
        const focused = document.activeElement;
        for (const [i, node] of nodes.entries()) {
            if (menu.children[i] !== node) menu.insertBefore(node, menu.children[i] || null);
        }
        while (menu.children.length > nodes.length) menu.lastChild.remove();
        place(menu, anchor);
        if (panel.keyboard) focusFirst(panel);
        else if (menu.contains(focused) && focused !== document.activeElement) focused.focus({ preventScroll: true });
        if (!branch) return;
        if (target.mainBar && !target.popup) {
            for (const p of panels.slice(index + 1)) place(p.menu, p.anchor);
        }
        else populate(child, branch.item.items || branch.item.children, target);
    }

    async function invoke(item, target) {
        // A choice consumes the popup. Never race it with the dismiss request.
        if (target.popup) panels[1].selecting = true;
        hide(true);
        if (item.client === "settings") return settings();
        if (item.client === "desktop") return qbt.BiglyDesktopSettings.open();
        if (item.client) {
            const actions = new Map([
                ["preferences", "preferencesLink"], ["add", "fileselectLink"],
                ["addLink", "downloadLink"], ["about", "aboutLink"], ["statistics", "StatisticsLink"]
            ]);
            const id = actions.get(item.client);
            if (id) document.getElementById(id)?.click();
            return;
        }
        if (target.mainBar) {
            const action = target.popup ? { choice: item.id } : { menuId: item.id };
            try {
                await qbt.BiglyDesktop.runMenu({ ...target, ...action }, "desktop/window");
                window.updateMainData?.();
            }
            catch (error) {
                if (target.popup) dismissBar(target);
                notice(error.message, true);
            }
            return;
        }
        const params = { ...target, id: item.id };
        if (item.input || item.confirm) {
            const value = await ask(item.label, item.confirm, item.input, tr("OK", "确定"), !!item.swt);
            if (value === null) return;
            if (item.input) params.value = value;
            if (item.confirm) params.confirmed = true;
        }
        try {
            const result = item.swt ? await qbt.BiglyDesktop.runMenu(params) : await api("menus/invoke", params, true);
            if (result.message) notice(result.message);
            window.updateMainData?.();
            if (target.scope === "file") qbt.PropFiles?.updateData();
            if (target.scope === "peer") qbt.PropPeers?.updateData();
        }
        catch (error) { notice(error.message, true); }
    }

    // A Shell has a single open menu. Serialize Show/Hide when the pointer
    // crosses multiple entries before the first response has arrived.
    let opening = Promise.resolve();
    const dismissBar = command => api("desktop/window", { ...command, dismiss: true }, true).catch(() => {});
    function openBar(panel, command) {
        const { menu, anchor } = panel;
        opening = opening.then(async () => {
            if (!menu.isConnected) return;
            const data = await api("desktop/window", command, true);
            const target = { ...command, popup: data.popup };
            if (!menu.isConnected) return dismissBar(target);
            const abort = new AbortController();
            let timer, version = data.version || 0;
            panel.close = () => {
                abort.abort();
                clearTimeout(timer);
                if (!panel.selecting) opening = opening.then(() => dismissBar(target));
            };
            async function update() {
                try {
                    const next = await api("desktop/menu", { id: target.id, bar: true, mainBar: true,
                        popup: target.popup, version }, false, abort.signal);
                    if (abort.signal.aborted) return;
                    version = next.version;
                    if (next.menu) populate(panel, next.menu, target);
                    timer = setTimeout(update, 500);
                }
                catch {
                    if (menu.isConnected) dismissFrom(panel.index);
                }
            }
            populate(panel, data.menu, target);
            timer = setTimeout(update, 500);
        }).catch(error => {
            if (!menu.isConnected) return;
            menu.replaceChildren(el("div", "bb-menu-error", error.message));
            place(menu, anchor);
        });
    }

    async function show(anchor, keyboard = false) {
        clearTimeout(hideTimer);
        if (trigger === anchor) {
            if (keyboard) focusFirst(panels[0]);
            return;
        }
        hide();
        trigger = anchor;
        const abort = controller = new AbortController();
        const root = popup(anchor, keyboard);
        let target;
        const hasSwt = items => items.some(item => item.swt || (item.children && hasSwt(item.children)));
        async function refresh() {
            try {
                const selected = selection(anchor.dataset.biglyScope || "main");
                if (target && JSON.stringify(selected) !== JSON.stringify(target)) return hide();
                target = selected;
                // No graphical host, permission, or menu bar: keep the WebUI
                // shortcuts and plugin actions that can run without SWT.
                const host = anchor === main && await qbt.BiglyDesktop?.mainMenu(abort.signal).catch(() => null);
                if (abort.signal.aborted) return;
                let interval = 500;
                if (host) {
                    const items = host.blocked ? host.menus.map(item => ({ ...item, enabled: false })) : host.menus;
                    populate(root, [...items, { type: "separator" },
                        { client: "settings", label: tr("BiglyBT settings", "BiglyBT 设置") },
                        { client: "desktop", label: tr("Desktop access and rendering", "窗口控制与渲染设置") },
                        { client: "preferences", label: tr("WebUI preferences", "WebUI 首选项") }
                    ], { id: host.id, action: "menu", mainBar: true });
                }
                else {
                    const data = await api("menus/list", target, false, abort.signal);
                    if (abort.signal.aborted) return;
                    populate(root, data.items, target);
                    if (!hasSwt(data.items)) interval = 2500;
                }
                refreshTimer = setTimeout(refresh, interval);
            }
            catch (error) {
                if (abort.signal.aborted) return;
                if (root.entries.size) return hide();
                root.menu.replaceChildren(el("div", "bb-menu-error", error.message));
                place(root.menu, anchor);
            }
        }
        await refresh();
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
    document.addEventListener("biglybt-forwarding-change", event => {
        if (!event.detail && trigger) hide();
    });
    document.addEventListener("pointerdown", event => {
        if (trigger && !trigger.contains(event.target) && !event.target.closest(".bb-menu")) hide();
    }, true);
    document.addEventListener("keydown", event => {
        if (trigger && event.key === "Escape") {
            event.preventDefault();
            event.stopPropagation();
            const anchor = trigger;
            hide(true);
            anchor.focus({ preventScroll: true });
        }
    }, true);
    document.addEventListener("visibilitychange", () => { if (document.hidden) hide(); });
    window.addEventListener("resize", () => hide());
    window.addEventListener("blur", () => hide());
    Object.freeze(qbt.BiglyBT);
})();
