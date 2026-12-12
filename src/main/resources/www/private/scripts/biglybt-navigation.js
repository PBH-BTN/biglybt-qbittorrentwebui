/* Native navigation follows qBittorrent's filters and status table outside the desktop workspace. */
"use strict";

window.qBittorrent.BiglyNavigation = (() => {
    const qbt = window.qBittorrent;
    const { api, el, button, tr, ask, notice, modal } = qbt.BiglyBT;
    let navigation;
    const byId = id => document.getElementById(id);
    const fallback = {
        folder: "folder-documents", library: "filter-all", down: "downloading", up: "upload",
        complete: "checked-completed", unopened: "mail-inbox", device: "network-server",
        info: "mail-inbox", plugin: "network-server", settings: "network-server", rss: "application-rss",
        network: "connected", globe: "connected", disk: "folder-documents", warning: "dialog-warning",
        ratio: "view-statistics", shield: "task-complete", activity: "force-recheck", restore: "list-add"
    };
    let records = new Map(), snapshotRows = records, version = "", timer, active = false, again = false, popup, lastError = "";
    const setting = id => "bb.navigation." + id;
    const stored = (id, initial) => {
        try { return (localStorage.getItem(setting(id)) ?? String(initial)) === "true"; }
        catch { return initial; }
    };
    const save = (id, value) => {
        try { localStorage.setItem(setting(id), String(value)); }
        catch {}
    };
    const title = (element, text) => {
        element.title = text;
        element.setAttribute("aria-label", text);
        return element;
    };
    const attempt = async operation => {
        try { await operation(); }
        catch (e) { notice(e.message, true); refresh(); }
    };
    const image = (src, role) => {
        const img = el("img", "bn-icon");
        img.alt = "";
        img.src = src?.startsWith("data:image/png;base64,") ? src : "images/" + (fallback[role] || fallback.plugin) + ".svg";
        return img;
    };
    const icon = data => {
        const slot = el("span", "bn-icon-slot", image(data.image, data.icon));
        if (data.level) slot.dataset.level = data.level;
        return slot;
    };
    const actionFor = (item, kind) => item.actions.find(a => a.kind === kind);
    const warningAction = item => item?.zone === "status" && item.icon === "warning" && actionFor(item, "activate");
    const localAction = action => action.kind === "number" || action.kind === "toggle";
    // A previous snapshot or a late reply can still contain host-only commands
    // while the server switches back to its PIF library and status entries.
    function withoutDesktop(rows) {
        const local = new Map();
        for (const [id, item] of rows) {
            const actions = item.actions.filter(localAction);
            if (!item.open && !item.custom && item.actions.length === actions.length) local.set(id, item);
            else if (item.settings || item.filter || item.rate || actions.length || (item.zone === "status" && !item.custom))
                local.set(id, { ...item, open: false, custom: false, actions });
        }
        return local;
    }
    const control = async () => {
        const state = await api("desktop/status");
        if (state.forwarding === false || !state.control || !state.available || !state.signedIn) throw new Error(state.reason ||
            tr("Full desktop control is required for this action.", "使用此操作需要完整窗口控制权限。"));
        const lease = await qbt.BiglyDesktop.acquire();
        if (!lease?.control || !lease.owned) throw new Error(tr("Desktop control is unavailable.", "当前无法取得桌面控制权。"));
    };

    let menuGeneration = 0;
    function dismiss(data) {
        if (data?.popup && qbt.BiglyDesktop.forwarding)
            api("navigation/invoke", { ...data, dismiss: true }, true).catch(() => {});
    }

    function closeMenu(restore = false, selected = false) {
        ++menuGeneration;
        if (!popup) return;
        const old = popup;
        popup = null;
        clearTimeout(old.timer);
        old.controller?.abort();
        if (!selected) dismiss(old.live?.data);
        old.node.remove();
        if (restore && old.anchor.isConnected) old.anchor.focus({ preventScroll: true });
    }

    function menuItem(combo, cascade) {
        const mark = el("span", "bn-mark");
        mark.setAttribute("aria-hidden", "true");
        const picture = el("span", "bn-picture");
        const name = el("span", "bn-menu-text");
        const children = cascade ? el("div", "bn-sub") : null;
        const entry = button("", () => {
            if (entry.disabled || popup !== combo) return;
            if (children) {
                children.hidden = !children.hidden;
                entry.setAttribute("aria-expanded", !children.hidden);
                return;
            }
            const native = !!combo.live && !part.row.run;
            closeMenu(true, native);
            attempt(() => native ? combo.live.select(part.row.id) : part.row.run(combo.anchor));
        });
        entry.append(mark, picture, name);
        if (children) {
            children.hidden = true;
            children.setAttribute("role", "menu");
            entry.setAttribute("aria-expanded", "false");
            entry.append(el("span", "bn-caret", "›"));
        }
        const part = { node: el("div", "bn-choice", entry, children), entry, mark, picture, name, children };
        entry.addEventListener("contextmenu", event => {
            if (entry.disabled || !part.row.context || popup !== combo) return;
            event.preventDefault();
            part.row.context();
        });
        return part;
    }

    // Stable SWT keys include disabled rows and cascades. Patch in place so an
    // icon or check change doesn't steal focus, collapse a branch or lose a click.
    function branch(combo, parent, rows, enabled = true) {
        const prior = parent.parts || new Map(), next = new Map();
        for (const [index, row] of rows.entries()) {
            const cascade = Array.isArray(row.items);
            const kind = row.separator ? "separator" : cascade ? "submenu" : "action";
            const key = kind + ":" + (row.key || row.id || index);
            const part = prior.get(key) || (row.separator ? { node: el("hr") } : menuItem(combo, cascade));
            next.set(key, part);
            if (row.separator) continue;
            const { entry, name, picture, mark, children } = part;
            const checked = row.type === "check" || row.type === "radio" || typeof row.checked === "boolean";
            const disabled = !enabled || row.enabled === false || (cascade
                ? !row.items.length : !row.run && !(combo.live && row.id));
            if (entry.disabled !== disabled) entry.disabled = disabled;
            if (part.row?.label !== row.label) name.textContent = row.label;
            if (part.row?.tip !== row.tip) entry.title = row.tip || "";
            if (part.row?.image !== row.image) {
                picture.replaceChildren();
                if (row.image?.startsWith("data:image/png;base64,")) picture.append(image(row.image));
            }
            if (part.row?.checked !== row.checked || part.row?.type !== row.type || !part.row) {
                entry.setAttribute("role", checked ? row.type === "radio" ? "menuitemradio" : "menuitemcheckbox" : "menuitem");
                if (checked) entry.setAttribute("aria-checked", !!row.checked);
                else entry.removeAttribute("aria-checked");
                mark.textContent = row.type === "radio" ? row.checked ? "●" : "○" : row.checked ? "✓" : "";
            }
            part.row = row;
            if (children) {
                if (disabled && !children.hidden) {
                    children.hidden = true;
                    entry.setAttribute("aria-expanded", "false");
                }
                branch(combo, children, row.items, !disabled);
            }
        }
        if (!rows.length && parent === combo.node)
            next.set("empty", prior.get("empty") || { node: el("div", "bn-empty", tr("No available commands", "没有可用的操作")) });
        for (const [key, part] of prior) if (!next.has(key)) part.node.remove();
        let cursor = parent.firstElementChild;
        for (const { node } of next.values()) {
            if (cursor !== node) parent.insertBefore(node, cursor);
            cursor = node.nextElementSibling;
        }
        parent.parts = next;
    }

    // The host command list and the WebUI commands share one context menu.
    // Refresh only the host portion; preserve original cascades and local actions.
    function combined(rows, extra = []) {
        if (!extra.length) return rows;
        if (!rows.some(row => !row.separator)) return extra;
        return [...rows, ...(rows.at(-1).separator ? [] : [{ separator: true, key: "web-separator" }]), ...extra];
    }

    async function pollMenu(combo) {
        if (popup !== combo) return;
        if (!qbt.BiglyDesktop.forwarding || !combo.node.isConnected) return closeMenu();
        try {
            const result = await api("navigation/invoke", combo.live.data, true, combo.controller.signal);
            if (popup !== combo || !qbt.BiglyDesktop.forwarding) return;
            combo.live.data.version = result.version;
            const focused = combo.node.contains(document.activeElement) ? document.activeElement : null;
            if (result.menu) branch(combo, combo.node, combined(result.menu, combo.live.extra));
            if (focused && document.activeElement !== focused) {
                if (!focused.disabled && focused.getClientRects().length) focused.focus({ preventScroll: true });
                else combo.node.focus({ preventScroll: true });
            }
            combo.timer = setTimeout(() => pollMenu(combo), 500);
        }
        catch (error) {
            if (popup !== combo || combo.controller.signal.aborted) return;
            closeMenu(true);
            if (error.status !== 409) notice(error.message, true);
            refresh();
        }
    }

    function showMenu(anchor, item, entries, live = null) {
        closeMenu();
        closeNotification();
        const node = el("div", "bn-menu");
        const combo = { node, anchor, id: item?.id, live };
        popup = combo;
        node.tabIndex = -1;
        node.setAttribute("role", "menu");
        branch(combo, node, combined(entries, live?.extra));
        node.addEventListener("keydown", event => {
            event.stopPropagation();
            const choices = [...node.querySelectorAll("button:enabled")].filter(b => b.getClientRects().length);
            const pos = choices.indexOf(document.activeElement);
            let next;
            if (event.key === "ArrowDown") next = choices[(pos + 1) % choices.length];
            if (event.key === "ArrowUp") next = choices[(pos + choices.length - 1) % choices.length];
            if (event.key === "ArrowRight" && event.target.hasAttribute("aria-expanded")) {
                if (event.target.getAttribute("aria-expanded") === "false") event.target.click();
                next = event.target.nextElementSibling.querySelector("button:enabled");
            }
            if (event.key === "ArrowLeft") {
                next = event.target.closest(".bn-sub")?.previousElementSibling;
                next?.click();
            }
            if (event.key === "Escape") closeMenu(true);
            if (next) { event.preventDefault(); next.focus(); }
        });
        node.addEventListener("toggle", event => {
            if (event.target === node && event.newState === "closed" && popup === combo) closeMenu();
        });
        node.setAttribute("popover", "auto");
        (anchor.closest("dialog") || document.body).append(node);
        node.showPopover?.();
        const rect = anchor.getBoundingClientRect();
        node.style.left = Math.max(4, Math.min(innerWidth - node.offsetWidth - 5, rect.left)) + "px";
        if (rect.top > innerHeight / 2) node.style.bottom = Math.max(4, innerHeight - rect.top) + "px";
        else node.style.top = rect.bottom + "px";
        (node.querySelector("button:enabled") || node).focus({ preventScroll: true });
        if (live?.data.popup) {
            combo.controller = new AbortController();
            combo.timer = setTimeout(() => pollMenu(combo), 500);
        }
    }

    document.addEventListener("pointerdown", e => {
        if (!popup?.node.contains(e.target)) closeMenu();
        if (notification && !notification.node.contains(e.target) && !notification.anchor.contains(e.target))
            closeNotification();
    }, true);

    // The warning chip and its overflow entry share this non-modal reader.
    // Closing it never acknowledges a notification on the host.
    let notification;
    function closeNotification(restore = false) {
        if (!notification) return;
        const { node, resize, anchor } = notification;
        notification = null;
        resize.disconnect();
        node.remove();
        anchor.removeAttribute("aria-controls");
        anchor.removeAttribute("aria-expanded");
        if (restore && anchor.isConnected && !anchor.hidden) anchor.focus({ preventScroll: true });
    }

    document.addEventListener("keydown", event => {
        if (!notification || event.key !== "Escape") return;
        event.preventDefault();
        event.stopPropagation();
        closeNotification(true);
    }, true);

    function openNotification(item, action, anchor) {
        if (!qbt.BiglyDesktop.forwarding || byId("biglyDesktop")) return;
        if (notification?.id === item.id) return closeNotification(true);
        closeNotification();
        const heading = tr("BiglyBT notification", "BiglyBT 通知");
        const level = el("span", "bn-notification-level");
        const time = el("time");
        const text = el("div", "bn-notification-text", tr("Loading…", "正在加载…"));
        text.id = "biglyNotificationText";
        const details = el("div", "bn-notification-details");
        details.id = "biglyNotificationDetails";
        const count = el("span", "bn-notification-count");
        const command = (name, label, run) => {
            const btn = button(label, run);
            btn.dataset.notification = name;
            return btn;
        };
        const close = title(command("close", "×", () => closeNotification(true)), tr("Close", "关闭"));
        const previous = title(command("previous", "‹", () => request("previous")), tr("Previous notification", "上一条通知"));
        const next = title(command("next", "›", () => request("next")), tr("Next notification", "下一条通知"));
        const mark = command("mark", tr("Mark as read", "标记已读"), () => request("mark"));
        mark.title = tr("Mark this and all earlier notifications as read", "将当前及之前的通知标记为已读");
        const toggle = command("details", "", () => expand(details.hidden));
        toggle.setAttribute("aria-controls", details.id);
        function expand(open) {
            details.hidden = !open;
            toggle.setAttribute("aria-expanded", open);
            toggle.textContent = open ? tr("Hide details", "收起详情") : tr("Show details", "展开详情");
        }
        const body = el("div", "bn-notification-body", text, toggle, details);
        const footer = el("div", "bn-notification-footer", previous, count, next, mark);
        footer.hidden = toggle.hidden = details.hidden = true;
        const node = el("section", "bn-notification",
            el("div", "bn-notification-header", el("strong", "", heading), level, time, close), body, footer);
        node.id = "biglyNotification";
        node.setAttribute("role", "dialog");
        node.setAttribute("aria-label", heading);
        node.setAttribute("aria-describedby", text.id);
        node.addEventListener("keydown", event => event.stopPropagation());
        text.setAttribute("aria-live", "polite");
        anchor.setAttribute("aria-expanded", "true");
        anchor.setAttribute("aria-controls", node.id);
        const bar = byId("desktopFooter");
        const position = () => node.style.setProperty("--bn-bottom", (bar.offsetHeight + 8) + "px");
        const resize = new ResizeObserver(position);
        resize.observe(bar);
        position();
        const reader = notification = { node, resize, anchor, id: item.id, action: action.id };
        document.body.append(node);
        close.focus({ preventScroll: true });
        let token, pending = false;
        async function request(operation) {
            if (notification !== reader || pending || !qbt.BiglyDesktop.forwarding) return;
            pending = true;
            node.setAttribute("aria-busy", "true");
            const data = { id: reader.id, action: reader.action, notification: operation };
            if (operation !== "open") data.current = token;
            try {
                const { alert, ok } = await qbt.BiglyDesktop.runMenu(data, "navigation/invoke");
                if (operation === "mark") {
                    if (!ok) throw new Error(tr("Could not mark as read.", "未能标记为已读。"));
                    refresh();
                }
                // A delayed response must never reopen a dismissed or superseded reader.
                if (notification !== reader) return;
                if (operation === "mark") return closeNotification(true);
                token = alert.token;
                node.dataset.level = alert.level;
                level.textContent = alert.level === "error" ? tr("Error", "错误") :
                    alert.level === "warning" ? tr("Warning", "警告") : tr("Info", "提示");
                const when = new Date(alert.when);
                time.dateTime = when.toISOString();
                time.textContent = when.toLocaleTimeString(document.documentElement.lang || undefined);
                time.title = when.toLocaleString(document.documentElement.lang || undefined);
                text.replaceChildren(...qbt.BiglyBT.helpText(alert, "text"));
                toggle.hidden = !alert.details && !alert.detailsParts?.length;
                details.replaceChildren(...(toggle.hidden ? [] : qbt.BiglyBT.helpText(alert, "details")));
                expand(false);
                body.scrollTop = 0;
                count.textContent = (alert.index + 1) + " / " + alert.count;
                previous.disabled = alert.index <= 0;
                next.disabled = alert.index + 1 >= alert.count;
                footer.hidden = false;
                if (document.activeElement === document.body) close.focus({ preventScroll: true });
            }
            catch (error) {
                if (notification !== reader) return;
                closeNotification(true);
                notice(error.message, true);
                refresh();
            }
            finally {
                pending = false;
                node.removeAttribute("aria-busy");
            }
        }
        return request("open");
    }

    async function run(item, action, anchor, choice, token, extra) {
        const generation = menuGeneration;
        const desktop = !localAction(action);
        if (desktop && !qbt.BiglyDesktop.forwarding) return;
        const data = { id: item.id, action: action.id };
        const input = action.kind === "number" ? {
            label: tr("KiB/s (0 for unlimited)", "KiB/s（0 表示不限速）"), type: "int", min: 0,
            max: 2097151, value: String(action.value)
        } : null;
        if (action.confirm || input) {
            const value = await ask(action.label, action.confirm || "", input, tr("Apply", "应用"), desktop);
            if (value == null) return;
            if (input) data.value = value;
            if (action.confirm) data.confirmed = true;
        }
        const statusAction = desktop && item.zone === "status" && (choice || action.kind !== "menu");
        if (desktop && !statusAction) {
            await control();
            if (!qbt.BiglyDesktop.forwarding) return;
        }
        if (choice) data.choice = choice;
        if (token) data.popup = token;
        const result = statusAction ? await qbt.BiglyDesktop.runMenu(data, "navigation/invoke")
            : await api("navigation/invoke", data, true);
        if (result.menu && qbt.BiglyDesktop.forwarding) {
            if (result.popup) data.popup = result.popup;
            if (result.version != null) data.version = result.version;
            if (generation !== menuGeneration) return dismiss(data);
            showMenu(anchor, item, result.menu, {
                data, extra, select: id => run(item, action, anchor, id, result.popup)
            });
        }
        else {
            refresh();
            window.updateMainData?.();
        }
    }

    async function open(item, anchor) {
        const warning = warningAction(item);
        if (warning) return openNotification(item, warning, anchor);
        if (item.settings) return qbt.BiglyBT.settings();
        if (item.filter) return byId(item.filter + "_filter")?.querySelector(".link")?.click();
        const restore = actionFor(item, "restore");
        if (restore) return run(item, restore, anchor);
        if (item.open || item.custom) {
            if (!qbt.BiglyDesktop.forwarding) return;
            await control();
            if (!qbt.BiglyDesktop.forwarding) return;
            if (item.open) return qbt.BiglyDesktop.openView("navigation", item.id, item.label);
            const { dialog, body } = modal(item.label, "bb-desk-dialog");
            const dispose = qbt.BiglyDesktop.mount(body, { scope: "custom", id: item.id, label: item.label });
            dialog.addEventListener("close", dispose, { once: true });
            dialog.showModal();
            return;
        }
        const action = actionFor(item, "activate") || actionFor(item, "double");
        if (action) return run(item, action, anchor);
        if (item.actions.length) return context(item, anchor);
        if (item.reason) notice(item.reason);
    }

    function context(item, anchor) {
        const host = actionFor(item, "menu");
        const items = item.actions.filter(a => a !== host).map(a => ({
            key: a.id,
            label: a === warningAction(item) ? tr("Open in BiglyBT", "在 BiglyBT 中打开") : a.label,
            checked: a.checked, image: a.image,
            enabled: a.available !== false || a.checked,
            run: () => run(item, a, anchor)
        }));
        if (item.rate && anchor.closest("#desktopFooter")) {
            items.unshift({ label: tr("qBittorrent speed limits…", "qBittorrent 速度限制…"),
                run: () => byId(item.rate === "up" ? "UpInfos" : "DlInfos")?.click() });
        }
        if (item.custom || item.open)
            items.unshift({ label: tr("Open", "打开"), run: () => open(item, anchor) });
        if (!host || !qbt.BiglyDesktop.forwarding) return showMenu(anchor, item, items);
        closeMenu();
        closeNotification();
        const generation = menuGeneration;
        attempt(async () => {
            try {
                await run(item, host, anchor, undefined, undefined, items);
            }
            catch (error) {
                if (generation !== menuGeneration || !anchor.isConnected || !qbt.BiglyDesktop.forwarding) return;
                if (items.length) showMenu(anchor, item, items);
                if (!items.length || ![403, 409].includes(error.status)) throw error;
            }
        });
    }

    function treeRow(item, sub, depth, view) {
        const row = el("div", "bn-row");
        row.style.setProperty("--depth", Math.min(8, depth));
        row.classList.toggle("bn-group", Boolean(item.group));
        row.classList.toggle("bn-selected", Boolean(item.selected));
        const disclosure = button("", () => {
            save(item.layout, !stored(item.layout, item.expanded !== false));
            drawTree(view, true);
        }, "bn-fold");
        const expanded = sub && stored(item.layout, item.expanded !== false);
        const body = button("", () => {
            if (sub && !item.open) return disclosure.click();
            attempt(() => open(item, body));
        }, "bn-main");
        body.dataset.key = item.id;
        body.setAttribute("role", "treeitem");
        body.setAttribute("aria-level", depth + 1);
        body.setAttribute("aria-selected", !!item.selected);
        body.setAttribute("aria-label", item.label);
        body.setAttribute("aria-disabled", Boolean(item.reason));
        if (sub) {
            body.setAttribute("aria-expanded", !!expanded);
            disclosure.dataset.key = item.id + "-fold";
            disclosure.setAttribute("aria-expanded", !!expanded);
            title(disclosure, expanded ? tr("Collapse", "收起") : tr("Expand", "展开"));
            row.append(disclosure);
        } else row.append(el("span", "bn-indent"));
        row.title = [item.label, item.tip, item.reason].filter(Boolean).join("\n");
        if (item.image || !item.group) body.append(icon(item));
        body.append(el("span", "bn-caption", item.label));
        if (item.indicator) body.append(title(image(item.indicator, "info"), item.indicatorTip || item.label));
        if (item.badge != null && item.badge !== "") {
            const badge = el("span", "bn-badge", String(item.badge));
            if (item.color?.length === 3) badge.style.backgroundColor = "rgb(" + item.color.join(",") + ")";
            body.append(badge);
        }
        row.append(body);
        for (const a of item.actions) {
            if (!["extra", "add", "enable", "close"].includes(a.kind)) continue;
            const command = button("", () => attempt(() => run(item, a, command)), "bn-small bn-" + a.kind);
            command.dataset.key = a.id;
            if (a.kind === "extra" && a.image) command.append(image(a.image, "plugin"));
            else command.textContent = a.kind === "add" ? "+" : a.kind === "close" ? "×" : a.label;
            row.append(title(command, a.label));
        }
        if (item.actions.length) row.addEventListener("contextmenu", event => {
            event.preventDefault();
            context(item, body);
        });
        return { row, expanded };
    }

    function drawTree(view, force = false) {
        const rows = [...records.values()].filter(n => n.zone === "tree");
        if (!force && rows.length === view.rows?.length && rows.every((r, i) => r === view.rows[i])) return;
        view.rows = rows;
        const focused = view.tree.contains(document.activeElement) ? document.activeElement.dataset.key : null;
        const branches = new Map();
        for (const item of rows) {
            const parent = item.parent || "";
            if (!branches.has(parent)) branches.set(parent, []);
            branches.get(parent).push(item);
        }
        const fragment = document.createDocumentFragment();
        function add(parent, depth) {
            for (const item of branches.get(parent) || []) {
                const { row, expanded } = treeRow(item, branches.has(item.id), depth, view);
                fragment.append(row);
                if (expanded) add(item.id, depth + 1);
            }
        }
        add("", 0);
        view.tree.replaceChildren(fragment);
        if (focused) [...view.tree.querySelectorAll("[data-key]")].find(n => n.dataset.key === focused)
            ?.focus({ preventScroll: true });
    }

    function treeKeys(event) {
        event.stopPropagation();
        if (!event.target.matches(".bn-main")) return;
        const rows = [...event.currentTarget.querySelectorAll(".bn-main")];
        const i = rows.indexOf(event.target);
        const expanded = event.target.getAttribute("aria-expanded");
        let j;
        switch (event.key) {
            case "ArrowUp": j = i - 1; break;
            case "ArrowDown": j = i + 1; break;
            case "Home": j = 0; break;
            case "End": j = rows.length - 1; break;
            case "ArrowRight":
                if (expanded === "false") event.target.previousElementSibling.click();
                else if (expanded === "true") j = i + 1;
                break;
            case "ArrowLeft":
                if (expanded === "true") event.target.previousElementSibling.click();
                else j = rows.findLastIndex((n, index) => index < i && +n.getAttribute("aria-level") < +event.target.getAttribute("aria-level"));
                break;
            default: return;
        }
        event.preventDefault();
        if (rows[j]) rows[j].focus();
    }

    function drawStatus(view) {
        if (notification && warningAction(records.get(notification.id))?.id !== notification.action)
            closeNotification();
        const rows = [...records.values()].filter(n => n.zone === "status");
        const alive = new Set();
        for (const item of rows) {
            alive.add(item.id);
            if (item.rate) {
                const cell = view.rates[item.rate];
                cell.data = item;
                // qBittorrent owns the text, session totals, limit and click action. Append
                // only the extra information BiglyBT exposes, never a second speed reading.
                const indicators = [];
                if (item.auto) indicators.push("*");
                if (item.seedActive) {
                    const delta = (item.seedLimit - item.limit) / 1024;
                    indicators.push(item.seedLimit ? (delta >= 0 ? "+" : "") + delta + "K" : "+∞K");
                }
                if (item.protocol > 0) indicators.push("+" + qbt.Misc.friendlyUnit(item.protocol, true));
                cell.extra.textContent = indicators.join(" ");
                cell.extra.hidden = !indicators.length;
                const hint = item.label + "\n" + item.tip + "\n" +
                    tr("Click for qBittorrent limits · right-click for BiglyBT", "单击打开 qBittorrent 限速，右键打开 BiglyBT 菜单");
                cell.source.title = [cell.original, hint].filter(Boolean).join("\n");
                title(cell.extra, hint);
                continue;
            }
            let buttonNode = view.chips.get(item.id);
            if (!buttonNode) {
                const current = () => records.get(item.id);
                buttonNode = button("", event => {
                    const row = current();
                    if (!row || event.detail > 1) return;
                    // A single web button activation (including Enter/Space)
                    // dispatches the host's actual single- or double-click once.
                    attempt(() => open(row, buttonNode));
                }, "bn-chip");
                buttonNode.addEventListener("contextmenu", event => {
                    const row = current();
                    if (!row?.actions.length) return;
                    event.preventDefault();
                    context(row, buttonNode);
                });
                view.chips.set(item.id, buttonNode);
            }
            if (buttonNode.record !== item) {
                buttonNode.record = item;
                buttonNode.classList.toggle("bn-rate", !!item.rate);
                buttonNode.disabled = !item.actions.length && !item.custom;
                if (warningAction(item)) buttonNode.dataset.notification = "open";
                else delete buttonNode.dataset.notification;
                const hint = actionFor(item, "double") && !item.rate ? tr("Click for details", "单击打开详情") : "";
                title(buttonNode, [item.tip || item.label || tr("Plugin status", "插件状态"), hint].filter(Boolean).join("\n"));
                buttonNode.replaceChildren(icon(item), el("span", "bn-chip-copy", item.label));
            }
        }
        for (const [id, node] of view.chips) {
            if (!alive.has(id)) { node.remove(); view.chips.delete(id); }
        }
        let anchor = view.more;
        for (const item of [...rows].reverse()) {
            const chip = view.chips.get(item.id);
            if (!chip) continue;
            if (chip.nextElementSibling !== anchor) view.bar.insertBefore(chip, anchor);
            anchor = chip;
        }
        for (const cell of Object.values(view.rates)) {
            if (!alive.has(cell.data?.id)) {
                cell.data = null;
                cell.source.title = cell.original;
                cell.extra.hidden = true;
            }
        }
        fit(view);
    }

    function fit(view) {
        if (!view.bar.getClientRects().length) return;
        const buttons = [...view.bar.querySelectorAll(".bn-chip")];
        view.more.hidden = true;
        for (const b of buttons) b.hidden = false;
        const max = view.bar.clientWidth;
        if (view.bar.scrollWidth <= max) return;
        view.more.hidden = false;
        for (const b of buttons) {
            if (view.bar.scrollWidth <= max) break;
            b.hidden = true;
        }
    }

    function mergeRates(view) {
        for (const direction of ["up", "down"]) {
            const source = byId(direction === "up" ? "UpInfos" : "DlInfos");
            const extra = button("", () => { if (cell.data) context(cell.data, extra); }, "bn-rate-detail");
            const cell = { extra, source, original: source.title };
            const menu = event => {
                if (!cell.data) return;
                event.preventDefault();
                context(cell.data, source);
            };
            extra.hidden = true;
            view.bar.before(extra);
            source.parentElement.addEventListener("contextmenu", menu);
            view.rates[direction] = cell;
        }
    }

    const visible = view => view.side.getClientRects().length || view.status.getClientRects().length;
    async function refresh() {
        clearTimeout(timer);
        if (active) { again = true; return; }
        const view = navigation;
        if (document.hidden || !view || byId("biglyDesktop")) return;
        if (!visible(view)) { timer = setTimeout(refresh, 2000); return; }
        active = true;
        try {
            const snapshot = await api("navigation/list", { version });
            const updates = new Map(snapshot.items.map(item => [item.id, item]));
            const merged = new Map();
            for (const id of snapshot.order) {
                const row = updates.get(id) || (!snapshot.full && snapshotRows.get(id));
                if (!row) throw new Error(tr("Navigation changed", "导航已变化"));
                merged.set(id, row);
            }
            snapshotRows = merged;
            records = qbt.BiglyDesktop.forwarding ? merged : withoutDesktop(merged);
            version = snapshot.version;
            lastError = "";
            if (popup?.id && !records.has(popup.id)) closeMenu();
            view.error.hidden = true;
            drawTree(view);
            drawStatus(view);
        }
        catch (e) {
            version = "";
            lastError = e.message;
            if ([401, 403].includes(e.status)) { records.clear(); snapshotRows.clear(); closeMenu(); }
            view.error.hidden = false;
            view.error.textContent = lastError;
            if (!records.size) { drawTree(view); drawStatus(view); }
        }
        finally {
            active = false;
            timer = setTimeout(refresh, again ? 0 : lastError ? 5000 : 1500);
            again = false;
        }
    }

    function render(sideContainer, statusContainer) {
        const root = el("section", "bn-tree");
        const tree = el("div", "bn-items");
        tree.setAttribute("role", "tree");
        tree.setAttribute("aria-label", "BiglyBT");
        tree.addEventListener("keydown", treeKeys);
        const error = el("div", "bn-error");
        error.hidden = true;
        const heading = button("", () => {
            tree.hidden = !tree.hidden;
            save("root", !tree.hidden);
            heading.setAttribute("aria-expanded", !tree.hidden);
        }, "bn-title");
        heading.append(el("span", "bn-arrow"), el("span", "", "BiglyBT"));
        tree.hidden = !stored("root", true);
        heading.setAttribute("aria-expanded", !tree.hidden);
        root.append(heading, error, tree);
        sideContainer.append(root);
        const bar = el("div", "bn-status");
        statusContainer.append(bar);
        bar.setAttribute("role", "group");
        bar.setAttribute("aria-label", tr("BiglyBT status", "BiglyBT 状态"));
        const more = button("⋯", () => {
            const entries = [...bar.querySelectorAll(".bn-chip[hidden]")].map(chip => {
                const item = chip.record;
                return { label: item.label || item.tip || tr("Plugin status", "插件状态"), image: item.image,
                    context: warningAction(item) ? () => context(item, more) : null,
                    tip: item.tip, enabled: !chip.disabled, run: () => {
                        return open(item, more);
                    } };
            });
            showMenu(more, null, entries);
        }, "bn-more");
        title(more, tr("More BiglyBT status items", "更多 BiglyBT 状态项"));
        bar.append(more);
        more.hidden = true;
        const view = { side: sideContainer, status: statusContainer, tree, bar, more,
            chips: new Map(), rates: {}, error };
        mergeRates(view);
        navigation = view;
        const resize = new ResizeObserver(() => fit(view));
        resize.observe(bar);
        resize.observe(statusContainer.parentElement);
        refresh();
    }

    function attachTransfer() {
        if (navigation) return true;
        const filters = byId("Filters_pad"), footer = byId("desktopFooter");
        if (!filters || !footer || !byId("DlInfos") || !byId("UpInfos")
                || !["status", "category", "tag", "tracker"].every(key => byId(key + "FilterList"))) return false;
        const side = el("div"), status = el("div");
        side.id = "biglyNavigationTree";
        status.id = "biglyNavigationStatus";
        filters.append(side);
        footer.append(status);
        render(side, status);
        // Include native scrollbars when the qBittorrent table itself exceeds the viewport.
        let height = -1;
        const resize = new ResizeObserver(() => {
            if (height === footer.offsetHeight) return;
            height = footer.offsetHeight;
            window.MochaUI?.Desktop.setDesktopSize();
        });
        resize.observe(footer);
        // Keep qBittorrent's original controls in place so all delegated events,
        // active filters and scroll state survive a full-window control session.
        let controlling = !!byId("biglyDesktop");
        const workspace = new MutationObserver(() => {
            if (controlling === !!byId("biglyDesktop")) return;
            controlling = !controlling;
            if (controlling) { clearTimeout(timer); closeMenu(); closeNotification(); }
            else refresh();
        });
        workspace.observe(document.body, { childList: true });
        return true;
    }
    if (!attachTransfer()) {
        const observer = new MutationObserver(() => { if (attachTransfer()) observer.disconnect(); });
        observer.observe(document.documentElement, { childList: true, subtree: true });
    }
    document.addEventListener("visibilitychange", refresh);
    document.addEventListener("biglybt-forwarding-change", () => {
        closeMenu();
        closeNotification();
        if (!navigation) return;
        if (!qbt.BiglyDesktop.forwarding) {
            records = withoutDesktop(records);
            drawTree(navigation);
            drawStatus(navigation);
        }
        refresh();
    });
    window.addEventListener("pageshow", refresh);
    window.addEventListener("pagehide", () => { clearTimeout(timer); closeMenu(); closeNotification(); });
    return { refresh };
})();
