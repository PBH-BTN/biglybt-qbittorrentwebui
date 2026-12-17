/* Native tabs and window chrome around individually bound SWT client areas. */
"use strict";

window.qBittorrent.BiglyDesktop = (() => {
    const qbt = window.qBittorrent;
    const { api, el, button, icon, tr, modal, ask, notice } = qbt.BiglyBT;
    const byId = id => document.getElementById(id);
    const get = (name, params, signal) => api("desktop/" + name, params, false, signal);
    const post = (name, params) => api("desktop/" + name, params, true);
    const loading = tr("Loading…", "正在加载…");
    const settings = () => qbt.BiglyDesktopSettings.open();
    const denied = error => [401, 403, 404, 410].includes(error.status);
    const clamp = (n, min, max) => Math.max(min, Math.min(n, max));
    const namedButton = (symbol, title, click, cls) => {
        const node = button(symbol, click, cls);
        node.title = title;
        node.setAttribute("aria-label", title);
        return node;
    };
    const message = text => el("div", "bb-desk-message", text);
    // Wait for the first status response before exposing the optional controls.
    // A missing forwarding field on an older host means enabled, even headless.
    let forwarding = false, exitWorkspace;
    document.body.classList.add("bb-swt-off");
    const onScreen = (node, change) => {
        let visible = false, shown = false;
        const update = () => {
            const next = forwarding && visible && node.isConnected && !document.hidden;
            if (shown !== next) change(shown = next);
        };
        const observer = new IntersectionObserver(entries => {
            const entry = entries.at(-1);
            visible = entry.isIntersecting && entry.intersectionRect.width > 0 && entry.intersectionRect.height > 0;
            update();
        }, { threshold: [0, 0.000001] });
        observer.observe(node);
        document.addEventListener("visibilitychange", update);
        document.addEventListener("biglybt-forwarding-change", update);
        return () => {
            observer.disconnect();
            document.removeEventListener("visibilitychange", update);
            document.removeEventListener("biglybt-forwarding-change", update);
            if (shown) change(false);
        };
    };

    // One lease per web session. Polling must never reacquire a revoked or idle lease.
    const listeners = new Set();
    const surfaces = new Set();
    let status, statusTimer, statusVersion = 0, acquiring, releasing, loggedOut = false;
    let acquiredHere = false, idleTimer, pendingMenus = 0;
    const needsControl = scope => ["navigation", "custom", "search", "rss"].includes(scope);
    const controlRequired = tr("Enable full window control in the BiglyBT plugin settings.",
        "请在 BiglyBT 插件设置中允许完整窗口控制。");
    let sequence = Date.now();
    function publish(value) {
        const enabled = !loggedOut && value.forwarding !== false;
        const backgroundChanged = status?.view && value.view && value.background !== status.background;
        statusVersion++;
        status = value;
        const previous = [...listeners];
        if (forwarding !== enabled) {
            forwarding = enabled;
            document.body.classList.toggle("bb-swt-off", !enabled);
            if (!enabled) {
                watching?.abort();
                clearTimeout(retryPaint);
                retryPaint = null;
                for (const surface of surfaces) surface.clear();
                for (const dialog of document.querySelectorAll("dialog[open]:is(.bb-desk-dialog, .bb-desk-confirm)")) dialog.close();
                exitWorkspace?.();
                release();
            }
            document.dispatchEvent(new CustomEvent("biglybt-forwarding-change", { detail: enabled }));
            window.MochaUI?.Desktop?.setDesktopSize?.();
        }
        for (const listener of previous) if (listeners.has(listener)) listener(value);
        if (forwarding && backgroundChanged) for (const surface of surfaces) surface.refresh(true);
        return value;
    }
    async function checkStatus() {
        clearTimeout(statusTimer);
        if (loggedOut || document.hidden) return;
        const version = ++statusVersion;
        try {
            const value = await get("status");
            if (version === statusVersion) publish(value);
        }
        catch (error) {
            if (version === statusVersion)
                publish({ forwarding, reason: error.message, offline: !denied(error) });
        }
        finally {
            clearTimeout(statusTimer);
            // Keep watching even when the last SWT pane has been removed. The
            // native plugin settings can re-enable forwarding at any time.
            if (!loggedOut && !document.hidden) statusTimer = setTimeout(checkStatus, 2500);
        }
    }
    function watch(listener) {
        listeners.add(listener);
        if (status) listener(status);
        return () => {
            listeners.delete(listener);
            if (!listeners.size && !pendingMenus) release();
        };
    }
    async function acquire() {
        clearTimeout(idleTimer);
        if (releasing) await releasing;
        if (!forwarding || loggedOut || (listeners.size && (status?.owned || status?.busy))) return status;
        acquiring ??= post("acquire", {}).then(value => {
            acquiredHere = !!value.owned;
            if (!forwarding || value.revision < status?.revision) return status;
            return publish(value);
        }).finally(() => { acquiring = null; });
        return acquiring;
    }
    async function release() {
        if (acquiring) await acquiring.catch(() => {});
        if (loggedOut || !acquiredHere || (forwarding && !status?.owned) || releasing) return;
        acquiredHere = false;
        releasing = post("release", {}).then(value => {
            if (value.revision < status?.revision || !forwarding) return;
            publish(value);
        }).catch(error => {
            if (forwarding) publish({ forwarding, reason: error.message, offline: true });
        }).finally(() => { releasing = null; });
        return releasing;
    }
    function releaseIdle() {
        clearTimeout(idleTimer);
        idleTimer = setTimeout(() => {
            if (!pendingMenus && !surfaces.size && !byId("biglyDesktop")) release();
        }, 250);
    }
    // Reading the menu bar and browsing cascades must not claim the input lease.
    // Commands, including direct actions on the bar, go through runMenu below.
    async function mainMenu(signal) {
        await initialStatus;
        if (signal.aborted || !forwarding || !status?.available || !status.control
            || status.signedIn === false || status.busy) return null;
        const windows = await get("windows", {}, signal);
        return windows.find(w => w.main && w.menus?.length);
    }
    async function runMenu(params, route = "menus/invoke") {
        if (!forwarding) throw new Error(controlRequired);
        // The previous workspace can still have a delayed release queued.
        // Keep this lease between acquire and attaching the next workspace.
        pendingMenus++;
        try {
            const lease = await acquire();
            if (!lease?.owned || !lease.control)
                throw new Error(lease?.busy ? readOnly(lease) : controlRequired);
            const result = await api(route, params, true);
            if (result.desktop && forwarding) byId("biglyDesktopTabLink").click();
            return result;
        }
        finally {
            // A stale command can be rejected after acquiring the lease.
            pendingMenus--;
            releaseIdle();
        }
    }
    function unavailable(state) {
        if (state.signedIn === false) return tr("Sign in with a password.", "请使用密码登录。");
        if (state.available === false) return tr("No SWT interface attached.", "尚未连接 SWT 图形界面。");
        if (state.level === 0) return tr("Enable desktop access in the BiglyBT plugin settings.", "请在 BiglyBT 插件设置中允许桌面访问。");
        return state.reason || tr("SWT viewing is unavailable. Check the desktop settings.", "暂时无法查看 SWT 画面，请检查桌面设置。");
    }
    const readOnly = state => state?.busy ? tr("Read only · In use by another session", "只读 · 其他会话正在控制")
        : tr("Read only", "只读");
    document.addEventListener("biglybt-desktop-change", async event => {
        const previous = status?.background;
        if (event.detail?.revision != null && !(event.detail.revision < status?.revision)) publish(event.detail);
        else await checkStatus();
        if (forwarding && status?.background === previous) for (const surface of surfaces) surface.refresh(true);
    });
    document.addEventListener("visibilitychange", () => {
        if (!document.hidden) checkStatus();
    });
    function leave() {
        for (const surface of surfaces) surface.clear();
        if (acquiredHere && status?.owned) navigator.sendBeacon("api/biglybt/v1/desktop/release", new URLSearchParams());
    }
    byId("logoutLink").addEventListener("click", () => {
        loggedOut = true;
        leave();
        publish({ reason: tr("Signed out", "已注销") });
    }, true);
    window.addEventListener("pagehide", leave);
    window.addEventListener("pageshow", e => { if (e.persisted) checkStatus(); });

    // A focused menu belongs to one frame. No label, index or handler name is sent back.
    function hostIcon(source) {
        if (!source?.startsWith("data:image/png;base64,")) return null;
        const img = el("img", "bb-icon bb-swt-icon");
        img.alt = "";
        img.draggable = false;
        img.src = source;
        return img;
    }
    function contextMenu(anchor, point, items, choose, target, token, bar = false) {
        const popup = el("div", "bb-menu bb-desk-menu");
        const controller = new AbortController();
        const history = [];
        let timer, version = 0;
        const close = (restore = false) => {
            clearTimeout(timer);
            controller.abort();
            popup.remove();
            if (restore && anchor.isConnected) anchor.focus({ preventScroll: true });
        };
        function back() {
            history.pop();
            draw();
        }
        function draw(keep = false) {
            let list = items;
            for (const [depth, key] of history.entries()) {
                const branch = list.find(row => (row.key || row) === key);
                if (!branch?.items?.length || branch.enabled === false) {
                    history.length = depth;
                    break;
                }
                list = branch.items;
            }
            const active = keep && popup.contains(document.activeElement) && document.activeElement.dataset.key;
            const scroll = keep ? popup.scrollTop : 0;
            popup.replaceChildren();
            if (history.length) popup.append(button(tr("‹ Back", "‹ 返回"), back));
            for (const item of list) {
                if (item.separator) {
                    popup.append(el("hr"));
                    continue;
                }
                const [label, shortcut] = item.label.split("\t", 2);
                const row = button(el("span", "bb-menu-copy", label), () => {
                    if (item.items?.length) {
                        history.push(item.key || item);
                        draw();
                    }
                    else {
                        choose(item.id);
                        close(true);
                    }
                });
                const mark = el("span", "bb-menu-mark");
                const image = hostIcon(item.image);
                if (image) mark.append(image);
                if (item.checked) mark.append(el("span", "bb-menu-check", item.type === "radio" ? "●" : "✓"));
                row.prepend(mark);
                if (item.shortcut || shortcut) row.append(el("span", "bb-menu-shortcut", item.shortcut || shortcut));
                if (item.items?.length) row.append(el("span", "bb-menu-arrow", "›"));
                row.disabled = item.enabled === false || (!item.id && !item.items?.length);
                row.setAttribute("aria-disabled", String(row.disabled));
                row.dataset.key = item.key || item.id || "";
                if (item.tip) row.title = item.tip;
                if (typeof item.checked === "boolean") {
                    row.setAttribute("role", item.type === "radio" ? "menuitemradio" : "menuitemcheckbox");
                    row.setAttribute("aria-checked", String(item.checked));
                }
                else row.setAttribute("role", "menuitem");
                popup.append(row);
            }
            popup.style.left = Math.max(0, Math.min(point.x, innerWidth - popup.offsetWidth - 4)) + "px";
            popup.style.top = Math.max(0, Math.min(point.y, innerHeight - popup.offsetHeight - 4)) + "px";
            const selected = active && [...popup.querySelectorAll("button:enabled")].find(b => b.dataset.key === active);
            (selected || popup.querySelector("button:enabled") || popup).focus({ preventScroll: true });
            popup.scrollTop = scroll;
        }
        async function update() {
            if (controller.signal.aborted || !anchor.isConnected || document.hidden || !forwarding) return close();
            try {
                const result = await get("menu", { id: target, popup: token, bar, version }, controller.signal);
                if (controller.signal.aborted) return;
                version = result.version;
                if (result.menu) {
                    items = result.menu;
                    if (!items.length) return close();
                    draw(true);
                }
                timer = setTimeout(update, 500);
            }
            catch { close(); }
        }
        popup.tabIndex = -1;
        popup.setAttribute("role", "menu");
        popup.addEventListener("keydown", e => {
            e.stopPropagation();
            const buttons = [...popup.querySelectorAll("button:enabled")];
            const i = buttons.indexOf(e.target);
            if (e.key === "Escape" || e.key === "Tab") close(true);
            else if (e.key === "ArrowLeft" && history.length) back();
            else if (e.key === "ArrowDown" || e.key === "ArrowUp")
                buttons[(i + buttons.length + (e.key === "ArrowDown" ? 1 : -1)) % buttons.length]?.focus();
            else return;
            e.preventDefault();
        });
        document.addEventListener("pointerdown", e => {
            if (!popup.contains(e.target)) close();
        }, { capture: true, signal: controller.signal });
        (anchor.closest("dialog") || document.fullscreenElement || document.body).append(popup);
        draw();
        if (token) timer = setTimeout(update, 500);
        return close;
    }

    // One pending notification per page. Revision numbers cover paints between
    // polls and paints that arrive while the previous WebP is being decoded.
    const frameInterval = 200;
    let watching, retryPaint, paintOffset = 0;
    async function watchPaint() {
        if (!forwarding || watching || retryPaint || document.hidden || loggedOut) return;
        // Bundle windows opened together on first entry instead of starting a
        // long poll for whichever small dialog decoded first.
        if ([...surfaces].some(s => s.starting)) return;
        const all = [...surfaces].filter(s => s.paint);
        if (!all.length) return;
        const start = paintOffset % all.length;
        const batch = all.slice(start).concat(all.slice(0, start)).slice(0, 64);
        paintOffset = start + batch.length;
        const snapshot = new Map(batch.map(s => [s.id, s.paint]));
        const since = batch.map(s => s.id + ":" + s.paint).join(",");
        const token = watching = new AbortController();
        const started = performance.now();
        let delay = 0;
        try {
            const { ids } = await get("changes", { since }, token.signal);
            if (!token.signal.aborted) {
                // Keep busy windows in the same subscription as idle ones.
                // Leaving one out during decode would strand it for a whole
                // long-poll timeout while waiting on an unrelated idle window.
                if (ids.length) delay = Math.max(0, Math.ceil(started + frameInterval - performance.now()));
                for (const surface of batch)
                    if (ids.includes(surface.id) && !surface.refreshing && surface.paint === snapshot.get(surface.id))
                        surface.refresh(false, true);
            }
        }
        catch (error) {
            // The five-second refresh remains independent of this optional channel.
            if (!token.signal.aborted) delay = error.status === 429 ? 600 : 1200;
        }
        finally {
            watching = null;
            retryPaint = setTimeout(() => { retryPaint = null; watchPaint(); }, delay);
        }
    }
    document.addEventListener("visibilitychange", () => {
        if (document.hidden) watching?.abort();
        else watchPaint();
    });

    // The input target survives image replacement. Only the decoded picture bounds count,
    // even when zoom, the host DPI or the available client area changes.
    function picture(parent, id, label, { windowMode = false, afterInput, stale } = {}) {
        const box = el("div", "bb-swt-picture");
        const editor = el("textarea", "bb-swt-input");
        editor.autocomplete = "off";
        editor.spellcheck = false;
        editor.autocapitalize = "off";
        editor.setAttribute("aria-label", label + tr(" · Shift+Escape releases input", " · Shift+Esc 退出输入"));
        const note = el("div", "bb-swt-note", loading);
        note.setAttribute("role", "status");
        const manual = namedButton(icon("view-refresh"), tr("Refresh image", "刷新图像"),
            () => refresh(true), "bb-swt-refresh");
        box.append(editor, manual, note);
        parent.append(box);
        let image, frame, width, height, last, pending, timer, scheduled, paint;
        let requested = 0, nextRequest = 0, nextSwap = 0, needFull = true;
        let batchLimit = 1;
        let visible = false, blocked = false, disposed = false, pointer, menu;
        let focused = false, editing = false, sending = false, composing = false, restoreFocus = false;
        let focusVersion = 0;
        const keys = new Set(), queue = [];
        const allowed = () => forwarding && !disposed && visible && !loggedOut && !document.hidden && box.isConnected;
        const writable = () => !blocked && status?.available && status.view && status.input &&
            (!windowMode || (status.control && status.owned)) && !status.busy;
        const active = () => allowed() && writable() && image && document.activeElement === editor;
        function permissions() {
            editor.disabled = !writable() || !image;
            box.classList.toggle("bb-swt-interactive", !editor.disabled);
            box.title = !writable() ? readOnly(status) : "";
            if (!writable() || (editing && !status?.owned)) suspend();
        }
        function clear() {
            blur();
            pending?.abort();
            clearTimeout(scheduled);
            requested = 0;
            paint = null;
            needFull = true;
            if (image) {
                if (image.src) URL.revokeObjectURL(image.src);
                image.remove();
                image = last = null;
            }
            editor.disabled = true;
            note.textContent = "";
        }
        // Combine all causes, including a manual refresh, into one trailing
        // request. The first request after an idle period starts immediately.
        function refresh(force = false, repaint = false) {
            if (!allowed()) return;
            requested = Math.max(requested, force ? 3 : repaint ? 1 : 2);
            pump();
        }
        function pump() {
            if (!requested || pending || !allowed()) return;
            clearTimeout(scheduled);
            const wait = nextRequest - performance.now();
            if (wait > 0) {
                scheduled = setTimeout(pump, Math.ceil(wait));
                return;
            }
            const kind = requested;
            requested = 0;
            nextRequest = performance.now() + frameInterval;
            fetchFrame(kind);
        }
        function swapReady(signal) {
            return new Promise(resolve => {
                let handle;
                function finish() {
                    cancelAnimationFrame(handle);
                    signal.removeEventListener("abort", finish);
                    resolve();
                }
                function check() {
                    if (performance.now() >= nextSwap || signal.aborted) finish();
                    else handle = requestAnimationFrame(check);
                }
                signal.addEventListener("abort", finish, { once: true });
                handle = requestAnimationFrame(check);
            });
        }
        function changeImage(next) {
            if (image) {
                image.replaceWith(next);
                if (image.src) URL.revokeObjectURL(image.src);
            }
            else box.prepend(next);
            image = next;
        }
        function patchImage(tile, x, y) {
            const canvas = image instanceof HTMLCanvasElement ? image : el("canvas");
            if (canvas !== image) {
                canvas.width = width;
                canvas.height = height;
                canvas.setAttribute("aria-label", label);
                canvas.getContext("2d").drawImage(image, 0, 0);
            }
            // The patch replaces every pixel, including transparent ones. A
            // clipped copy needs only one draw on the existing backing store.
            const ctx = canvas.getContext("2d");
            ctx.save();
            try {
                ctx.beginPath();
                ctx.rect(x, y, tile.width, tile.height);
                ctx.clip();
                ctx.globalCompositeOperation = "copy";
                ctx.drawImage(tile, x, y);
            }
            finally { ctx.restore(); }
            if (canvas !== image) changeImage(canvas);
        }
        async function fetchFrame(kind) {
            const controller = pending = new AbortController();
            const base = image && !needFull ? frame : "0";
            let url, tile;
            try {
                const query = new URLSearchParams({ id, base });
                if (kind === 3) query.set("force", "true");
                if (kind === 1) query.set("repaint", "true");
                const response = await fetch("api/biglybt/v1/desktop/frame?" + query, {
                    cache: "no-store", signal: controller.signal
                });
                if (!response.ok)
                    throw Object.assign(new Error((await response.text()).trim() || response.statusText),
                        { status: response.status });
                const version = response.headers.get("X-Frame");
                const w = Number(response.headers.get("X-Width")), h = Number(response.headers.get("X-Height"));
                const reference = response.headers.get("X-Base") || "0";
                const partial = reference !== "0";
                const invalid = tr("Invalid WebP frame", "WebP 画面无效");
                if (!version || !(w > 0 && h > 0) || (partial && (reference !== base ||
                        reference !== frame || width !== w || height !== h || !image))) throw new Error(invalid);
                if (response.status === 204) {
                    if (!partial) throw new Error(invalid);
                }
                else {
                    const blob = await response.blob();
                    if (!blob.type.startsWith("image/webp")) throw new Error(invalid);
                    let next, left, top;
                    if (partial) {
                        left = Number(response.headers.get("X-Left") ?? -1);
                        top = Number(response.headers.get("X-Top") ?? -1);
                        tile = await createImageBitmap(blob);
                        if (!Number.isInteger(left) || !Number.isInteger(top) || left < 0 || top < 0 ||
                            left + tile.width > w || top + tile.height > h) throw new Error(invalid);
                    }
                    else {
                        next = new Image();
                        next.draggable = false;
                        next.alt = label;
                        next.src = url = URL.createObjectURL(blob);
                        await next.decode();
                        if (response.headers.has("X-Base") && (next.naturalWidth !== w || next.naturalHeight !== h))
                            throw new Error(invalid);
                    }
                    if (controller.signal.aborted || !allowed()) return;
                    // Only swap on a browser paint tick, after the entire image has decoded.
                    await swapReady(controller.signal);
                    if (controller.signal.aborted || !allowed()) return;
                    if (partial) patchImage(tile, left, top);
                    else { changeImage(next); url = null; }
                    nextSwap = performance.now() + frameInterval;
                }
                if (controller.signal.aborted || !allowed()) return;
                needFull = !window.createImageBitmap;
                batchLimit = Math.min(16, Number(response.headers.get("X-Input-Batch")) || 1);
                frame = version;
                const revision = response.headers.get("X-Paint");
                if (revision && !paint) watching?.abort();
                paint = revision;
                width = w;
                height = h;
                box.style.setProperty("--bb-ratio", String(w / h));
                last = new Date().toLocaleTimeString();
                note.textContent = "";
                permissions();
                if (restoreFocus && document.hasFocus() && document.activeElement === document.body)
                    editor.focus({ preventScroll: true });
                restoreFocus = false;
            }
            catch (error) {
                if (controller.signal.aborted || !allowed()) return;
                if (denied(error)) {
                    clear();
                    note.textContent = error.message;
                    stale?.(error);
                    checkStatus();
                }
                else if (error.status === 429) refresh(false, true);
                else if (base !== "0" && !error.status) {
                    needFull = true;
                    refresh(true);
                }
                else note.textContent = [error.message, last && tr("Last frame ", "上次更新 ") + last,
                    tr("Retrying…", "正在重试…")].filter(Boolean).join(" · ");
            }
            finally {
                if (url) URL.revokeObjectURL(url);
                tile?.close();
                pending = null;
                pump();
                watchPaint();
            }
        }

        async function send() {
            if (sending) return;
            sending = true;
            try {
                while (forwarding && queue.length) {
                    let event = queue.shift();
                    if (event.type !== "blur" && (!status?.owned || !allowed())) continue;
                    const batch = [{ ...event, seq: ++sequence }];
                    while (batch.length < batchLimit && queue.length &&
                        !["context", "menu", "blur"].includes(event.type) && queue[0].type !== "blur") {
                        event = queue.shift();
                        batch.push({ ...event, seq: ++sequence });
                    }
                    const result = await post("input", batch.length === 1 ? { id, ...batch[0] }
                        : { id, batch: JSON.stringify(batch) });
                    if (disposed || !allowed()) continue;
                    if (result.url && batch.some(e => e.type === "up" && e.button === 0)) {
                        // The link was hit-tested by SWT. Open it here, never via
                        // the server's default browser. Slow responses can outlive
                        // transient user activation, so retain a clickable fallback.
                        const links = (result.urls || [result.url]).map(url => qbt.BiglyBT.helpLink(url, url))
                            .filter(link => link instanceof HTMLAnchorElement);
                        if (links.length === 1 && navigator.userActivation?.isActive) links[0].click();
                        if (links.length) notice(el("div", "bb-swt-links", ...links));
                    }
                    if (result.menu?.length && focused && active()) {
                        const rect = box.getBoundingClientRect();
                        const origin = { x: rect.left + rect.width * event.x / width, y: rect.top + rect.height * event.y / height };
                        menu?.();
                        menu = contextMenu(editor, origin, result.menu, item => enqueue("menu", { item }), id, result.popup);
                    }
                    refresh(true);
                    if (!queue.length && event.type !== "move") afterInput?.();
                }
            }
            catch (error) {
                queue.length = 0;
                if (!disposed) {
                    blur();
                    if (denied(error)) {
                        clear();
                        stale?.(error);
                        checkStatus();
                    }
                    else refresh(true);
                    note.textContent = error.message;
                }
            }
            finally {
                sending = false;
                if (queue.length) send();
            }
        }
        function enqueue(type, data = {}) {
            if (!focused && type !== "blur" && type !== "menu") return;
            const event = { frame, type, ...data };
            if (type === "move" && queue.at(-1)?.type === "move") queue.pop();
            queue.push(event);
            if (editing || type === "blur" || type === "menu") send();
        }
        async function focus() {
            if (!active() || focused) return;
            const token = ++focusVersion;
            focused = true;
            enqueue("focus");
            try {
                const lease = await acquire();
                if (token !== focusVersion || !active()) return;
                if (!lease?.owned) {
                    note.textContent = readOnly(lease);
                    blur();
                    return;
                }
                editing = true;
                send();
            }
            catch (error) {
                if (token !== focusVersion) return;
                note.textContent = error.message;
                blur();
                checkStatus();
            }
        }
        function blur() {
            if (pointer != null && box.hasPointerCapture(pointer)) box.releasePointerCapture(pointer);
            pointer = null;
            composing = false;
            keys.clear();
            editor.value = "";
            if (focused) {
                focused = false;
                focusVersion++;
                queue.length = 0;
                if (editing) enqueue("blur");
                editing = false;
            }
            if (document.activeElement === editor) editor.blur();
        }
        const modifiers = e => ({ ctrl: e.ctrlKey, shift: e.shiftKey, alt: e.altKey, meta: e.metaKey });
        function coordinates(e) {
            const rect = image.getBoundingClientRect();
            return {
                x: clamp(Math.floor((e.clientX - rect.left) * width / rect.width), 0, width - 1),
                y: clamp(Math.floor((e.clientY - rect.top) * height / rect.height), 0, height - 1),
                button: e.button, buttons: e.buttons, ...modifiers(e)
            };
        }
        editor.addEventListener("focus", focus);
        editor.addEventListener("blur", blur);
        box.addEventListener("pointerdown", e => {
            if (e.target !== box || editor.disabled || pointer != null || !e.isPrimary) return;
            e.preventDefault();
            editor.focus({ preventScroll: true });
            if (!active()) return;
            pointer = e.pointerId;
            box.setPointerCapture(pointer);
            enqueue("down", coordinates(e));
        });
        box.addEventListener("pointermove", e => {
            if (active() && e.target === box && (pointer == null || pointer === e.pointerId))
                enqueue("move", coordinates(e));
        });
        box.addEventListener("pointerup", e => {
            if (pointer !== e.pointerId) return;
            pointer = null;
            if (active()) enqueue("up", coordinates(e));
        });
        box.addEventListener("lostpointercapture", e => { if (pointer === e.pointerId) blur(); });
        box.addEventListener("pointercancel", blur);
        for (const [name, type] of [["dblclick", "double"], ["contextmenu", "context"]])
            box.addEventListener(name, e => {
                if (e.target !== box || !active()) return;
                e.preventDefault();
                e.stopPropagation();
                enqueue(type, coordinates(e));
            });
        box.addEventListener("wheel", e => {
            if (!active() || e.target !== box || e.ctrlKey || e.metaKey) return;
            e.preventDefault();
            const factor = [1, 16, height][e.deltaMode] || 1;
            enqueue("wheel", { ...coordinates(e), deltaX: Math.round(e.deltaX * factor), deltaY: Math.round(e.deltaY * factor) });
        }, { passive: false });

        // Let the browser's text engine handle printable characters and IME pre-edit.
        // Physical key events are for navigation, shortcuts and non-printable keys only.
        editor.addEventListener("keydown", e => {
            e.stopPropagation();
            if (!active() || composing || e.isComposing || e.keyCode === 229 || e.key === "Dead") return;
            if (e.key === "Escape" && e.shiftKey) {
                e.preventDefault();
                blur();
                return;
            }
            const command = e.ctrlKey || e.metaKey;
            if ((command && ["l", "r", "w", "t", "n", "+", "=", "-", "0"].includes(e.key.toLowerCase())) ||
                ["F5", "F11", "F12"].includes(e.key) || (e.altKey && ["ArrowLeft", "ArrowRight"].includes(e.key))) return;
            if ([...e.key].length === 1 && ((!command && !e.altKey) || e.getModifierState("AltGraph"))) return;
            e.preventDefault();
            keys.add(e.code);
            enqueue("keydown", { key: e.key, code: e.code, ...modifiers(e) });
        });
        editor.addEventListener("keyup", e => {
            e.stopPropagation();
            if (keys.delete(e.code) && active()) enqueue("keyup", { key: e.key, code: e.code, ...modifiers(e) });
        });
        editor.addEventListener("compositionstart", () => { composing = true; });
        editor.addEventListener("compositionend", e => {
            composing = false;
            if (active() && e.data) enqueue("text", { text: e.data });
            editor.value = "";
        });
        editor.addEventListener("input", e => {
            if (composing || e.isComposing) return;
            if (active() && e.inputType === "insertText" && e.data) enqueue("text", { text: e.data });
            editor.value = "";
        });
        for (const type of ["paste", "copy", "cut", "drop"]) editor.addEventListener(type, e => e.preventDefault());
        function suspend() { restoreFocus = false; blur(); menu?.(); }
        window.addEventListener("blur", suspend);
        window.addEventListener("offline", suspend);
        const stop = onScreen(box, show => {
            visible = show;
            clearInterval(timer);
            if (show) {
                refresh(!!pending);
                timer = setInterval(refresh, 5000);
            }
            else {
                suspend();
                pending?.abort();
                clearTimeout(scheduled);
                requested = 0;
                if (![...surfaces].some(s => s.paint)) watching?.abort();
            }
        });
        const surface = {
            id, refresh, clear, permissions,
            get paint() { return allowed() && image ? paint : null; },
            get starting() { return allowed() && !image && !!pending; },
            get refreshing() { return pending || requested; },
            get focused() { return focused; },
            focus() {
                if (image) editor.focus({ preventScroll: true });
                else restoreFocus = true;
            },
            block(value) {
                blocked = value;
                if (value) suspend();
                permissions();
            },
            destroy() {
                disposed = true;
                stop();
                clear();
                menu?.();
                window.removeEventListener("blur", suspend);
                window.removeEventListener("offline", suspend);
                surfaces.delete(surface);
                releaseIdle();
                box.remove();
            }
        };
        surfaces.add(surface);
        permissions();
        return surface;
    }

    // A successful open allocates a server object. Even late replies must be closed.
    function mount(parent, options) {
        if (!forwarding) return () => {};
        const { label = "BiglyBT", ...target } = options;
        const holder = el("div", "bb-swt-holder");
        parent.append(holder);
        let child, id, version = 0, unsubscribe, opening, failed = false, owned = false;
        function drop() {
            version++;
            child?.destroy();
            child = null;
            if (id && forwarding) post("close", { id }).catch(() => {});
            id = null;
            holder.replaceChildren();
        }
        function fail(error) {
            drop();
            failed = true;
            const retry = button(tr("Retry", "重试"), () => {
                failed = false;
                checkStatus();
            });
            holder.append(message(error.message), retry);
        }
        async function show(state) {
            if (state.offline) {
                child?.permissions();
                if (!child) holder.replaceChildren(message(state.reason));
                return;
            }
            const lost = owned && !state.owned;
            if (lost) drop();
            owned = state.owned;
            const full = needsControl(target.scope);
            if (!state.available || !state.view || (full && (!state.control || state.busy))) {
                drop();
                failed = false;
                holder.append(message(full && state.view ? (state.busy ? readOnly(state) : controlRequired) : unavailable(state)));
                return;
            }
            if (full && lost) {
                fail(new Error(tr("Control session ended.", "控制会话已结束。")));
                return;
            }
            if (child) {
                child.permissions();
                return;
            }
            if (failed || opening === version) return;
            const token = opening = version;
            holder.replaceChildren(message(loading));
            try {
                if (full && !state.owned) {
                    const lease = await acquire();
                    if (token !== version || !holder.isConnected) return;
                    if (!lease.owned) throw new Error(readOnly(lease));
                }
                const width = clamp(holder.clientWidth, 1, 4096);
                const result = await post("open", { ...target,
                    width, height: clamp(holder.clientHeight, 1, Math.min(4096, Math.floor(8388608 / width))) });
                if (token !== version || !holder.isConnected) {
                    if (forwarding) post("close", { id: result.id }).catch(() => {});
                    return;
                }
                holder.replaceChildren();
                id = result.id;
                child = picture(holder, id, label, { stale: fail });
            }
            catch (error) {
                if (token === version) fail(error);
            }
        }
        const stop = onScreen(holder, visible => {
            if (visible) {
                failed = false;
                unsubscribe = watch(show);
            }
            else {
                unsubscribe?.();
                drop();
            }
        });
        return () => { stop(); holder.remove(); };
    }

    const objectScopes = new Set(["download", "peer", "file", "tracker"]);
    function context(scope) {
        if (!objectScopes.has(scope)) return { scope };
        const selection = window.torrentsTable.selectedRowsIds();
        if (selection.length !== 1) return null;
        const hash = selection[0];
        if (scope === "file") {
            const files = qbt.PropFiles?.selectedFiles();
            if (files?.hash !== hash || files.indexes.length !== 1) return null;
            return { scope, hash, index: files.indexes[0] };
        }
        if (scope === "peer") {
            const peers = qbt.PropPeers?.selectedPeers();
            if (peers?.length !== 1) return null;
            return { scope, hash, peer: peers[0] };
        }
        if (scope === "tracker") {
            const trackers = qbt.PropTrackers?.selectedTrackers();
            if (trackers?.length !== 1 || /^(endpoint\||\*\* \[)/.test(trackers[0])) return null;
            return { scope, hash, tracker: trackers[0] };
        }
        return { scope, hash };
    }
    const pick = {
        download: tr("Select one torrent to view its details.", "请选择一个任务查看详情。"),
        peer: tr("Select one peer in qBittorrent.", "请在 qBittorrent 中选择一个 Peer。"),
        file: tr("Select one file in qBittorrent.", "请在 qBittorrent 中选择一个文件。"),
        tracker: tr("Select one tracker in qBittorrent.", "请在 qBittorrent 中选择一个 Tracker。")
    };

    // Keep the active child alive across registry refreshes. A re-registered view
    // with the same title has a new id and must not inherit the old instance.
    function viewTabs(parent, scope, available = () => {}) {
        const list = el("div", "bb-desk-tabs");
        list.setAttribute("role", "tablist");
        list.setAttribute("aria-label", "BiglyBT");
        const more = button(tr("Show hidden tabs", "显示隐藏页签"), () => {
            expanded = !expanded;
            draw();
        });
        more.hidden = true;
        const config = namedButton(icon("configure"), tr("Desktop settings", "桌面设置"), settings);
        const body = el("div", "bb-desk-body", message(loading));
        const pane = el("div", "bb-desk-pane", el("div", "bb-desk-strip", list, more, config), body);
        body.setAttribute("role", "tabpanel");
        parent.append(pane);
        let views = [], current, selected, dispose, bound, serialized, request, unsubscribe;
        let expanded = false, visible = false, lastCheck = 0, monitor, auto = false;
        const discard = () => {
            dispose?.();
            dispose = null;
            bound = null;
            body.replaceChildren();
        };
        function draw() {
            const choices = views.filter(item => expanded || !item.hidden);
            const item = choices.find(view => view.id === selected && !view.disabled) ||
                choices.find(view => !view.disabled);
            selected = item?.id;
            more.hidden = !views.some(view => view.hidden);
            more.textContent = expanded ? tr("Hide extra tabs", "收起隐藏页签") : tr("Show hidden tabs", "显示隐藏页签");
            list.replaceChildren();
            for (const view of choices) {
                const tab = button(view.label, () => {
                    if (selected === view.id) return;
                    selected = view.id;
                    draw();
                    const active = list.querySelector('[aria-selected="true"]');
                    active?.focus({ preventScroll: true });
                    active?.scrollIntoView({ block: "nearest", inline: "nearest" });
                });
                tab.setAttribute("role", "tab");
                tab.setAttribute("aria-selected", String(view.id === selected));
                tab.disabled = !!view.disabled;
                tab.title = view.reason || view.label;
                list.append(tab);
            }
            if (bound && bound === selected && current) return;
            discard();
            if (!current) body.append(message(pick[scope]));
            else if (!item) body.append(message(choices.find(view => view.reason)?.reason ||
                tr("No views are currently available.", "当前没有可用视图。")));
            else {
                bound = item.id;
                dispose = mount(body, { ...current, id: item.id, label: item.label });
            }
        }
        async function discover() {
            const controller = request = new AbortController();
            lastCheck = Date.now();
            try {
                if (auto) {
                    auto = false;
                    if (status?.control && !status.owned && !status.busy) await acquire();
                    if (controller.signal.aborted) return;
                }
                const params = { scope };
                if (current?.hash) params.hash = current.hash;
                const data = await get("views", params, controller.signal);
                if (controller.signal.aborted || !visible) return;
                available(data.length > 0);
                const signature = JSON.stringify(data);
                if (signature === serialized) return;
                serialized = signature;
                views = data;
                draw();
            }
            catch (error) {
                if (controller.signal.aborted) return;
                if (denied(error) || !bound) {
                    serialized = null;
                    discard();
                    body.append(message(error.message));
                }
            }
            finally {
                if (request === controller) request = null;
            }
        }
        function invalidate() {
            request?.abort();
            request = null;
            serialized = null;
            lastCheck = 0;
            more.hidden = true;
            discard();
            list.replaceChildren();
        }
        function update() {
            if (!visible || !status?.available || !status.view) return;
            const next = context(scope);
            if (JSON.stringify(next) !== JSON.stringify(current)) {
                current = next;
                invalidate();
                body.append(message(current ? loading : pick[scope]));
            }
            if (!request && Date.now() - lastCheck >= 5000) discover();
        }
        const stop = onScreen(pane, show => {
            visible = show;
            if (show) {
                auto = needsControl(scope);
                unsubscribe = watch(state => {
                    if (state.offline) return;
                    if (state.available && state.view) update();
                    else {
                        invalidate();
                        body.append(message(unavailable(state)));
                    }
                });
                if (objectScopes.has(scope)) {
                    // DynamicTable also reselects and drops rows without a click event.
                    monitor = new MutationObserver(update);
                    for (const id of ["torrentsTableDiv", "torrentPeersTableDiv", "torrentFilesTableDiv", "torrentTrackersTableDiv"]) {
                        const table = byId(id);
                        if (table) monitor.observe(table, { subtree: true, childList: true, attributes: true, attributeFilter: ["class"] });
                    }
                }
            }
            else {
                monitor?.disconnect();
                unsubscribe?.();
                invalidate();
            }
        });
        list.addEventListener("keydown", e => {
            if (!["ArrowRight", "ArrowLeft", "Home", "End"].includes(e.key)) return;
            e.preventDefault();
            const tabs = [...list.querySelectorAll("button:enabled")];
            const pos = tabs.indexOf(e.target);
            const next = e.key === "Home" ? 0 : e.key === "End" ? tabs.length - 1 :
                (pos + tabs.length + (e.key === "ArrowRight" ? 1 : -1)) % tabs.length;
            tabs[next]?.click();
        });
        return () => { stop(); pane.remove(); };
    }
    function openView(scope, id, label = "BiglyBT", hash) {
        if (!forwarding) return;
        const { dialog, body, footer } = modal(label, "bb-desk-dialog");
        const releaseView = id ? mount(body, { scope, id, label, ...(hash ? { hash } : {}) }) : viewTabs(body, scope);
        footer.append(button(tr("Desktop settings", "桌面设置"), settings),
            button(tr("Close", "关闭"), () => dialog.close()));
        dialog.addEventListener("close", releaseView, { once: true });
        dialog.showModal();
    }

    // Preserve the original tables, their selection and scroll offsets. MochaUI owns
    // its persisted tab names, so the optional dynamic tab never enters that list.
    function installDetails(tabs) {
        const link = el("li", "", el("a", "", icon("network-server"), "BiglyBT"));
        link.id = "propBiglyLink";
        link.tabIndex = 0;
        const panel = el("div", "propertiesTabContent invisible");
        panel.id = "propBigly";
        const panels = byId("propGeneral").parentElement;
        let previous;
        tabs.append(link);
        panels.append(panel);
        link.addEventListener("mousedown", e => e.stopPropagation());
        link.addEventListener("keydown", e => { if (["Enter", " "].includes(e.key)) link.click(); });
        link.addEventListener("click", e => {
            e.stopPropagation();
            if (!forwarding) return;
            const active = link.classList.contains("selected");
            if (!active) {
                previous = tabs.querySelector("li.selected");
                for (const child of tabs.children) child.classList.toggle("selected", child === link);
                for (const child of panels.children) child.classList.toggle("invisible", child !== panel);
                byId("torrentFilesFilterToolbar").classList.add("invisible");
            }
            const toggle = byId("propertiesPanel_collapseToggle");
            if (active || toggle.classList.contains("panel-expand")) toggle.click();
        });
        document.addEventListener("biglybt-forwarding-change", () => {
            if (forwarding || !link.classList.contains("selected")) return;
            // A synthetic tab click would expand a previously collapsed panel.
            const active = previous?.isConnected ? previous : byId("propGeneralLink");
            for (const child of tabs.children) child.classList.toggle("selected", child === active);
            for (const child of panels.children) child.classList.toggle("invisible", child.id + "Link" !== active.id);
            const collapsed = byId("propertiesPanel_collapseToggle").classList.contains("panel-expand");
            byId("torrentFilesFilterToolbar").classList.toggle("invisible", collapsed || active.id !== "propFilesLink");
        });
        viewTabs(panel, "download");
    }

    function installRegion(original, scope) {
        const root = el("div", "bb-desk-region");
        const strip = el("div", "bb-desk-tabs bb-desk-parents");
        const host = el("div", "bb-desk-host");
        const local = button("qBittorrent", () => select(false));
        const remote = button("BiglyBT", () => select(true));
        strip.setAttribute("role", "tablist");
        local.setAttribute("role", "tab");
        remote.setAttribute("role", "tab");
        strip.append(local, remote);
        strip.hidden = true;
        original.before(root);
        root.append(strip, original, host);
        function select(enabled) {
            local.setAttribute("aria-selected", String(!enabled));
            remote.setAttribute("aria-selected", String(enabled));
            original.classList.toggle("bb-desk-hidden", enabled);
            host.hidden = !enabled;
        }
        select(false);
        const available = found => {
            strip.hidden = !forwarding || !found;
            if (strip.hidden) select(false);
        };
        document.addEventListener("biglybt-forwarding-change", () => {
            if (!forwarding) available(false);
        });
        viewTabs(host, scope, available);
        let unsubscribe, request, next = 0;
        onScreen(root, visible => {
            if (visible) unsubscribe = watch(async state => {
                if (state.offline || !host.hidden) return;
                if (!state.available || !state.view) {
                    request?.abort();
                    available(false);
                    return;
                }
                if (request || next > Date.now()) return;
                const token = request = new AbortController();
                next = Date.now() + 5000;
                try {
                    const data = await get("views", { scope }, token.signal);
                    if (!token.signal.aborted) available(data.length > 0);
                }
                catch (error) { if (denied(error)) available(false); }
                finally { if (request === token) request = null; }
            });
            else {
                unsubscribe?.();
                request?.abort();
                next = 0;
            }
        });
    }

    function workspace(parent, exit) {
        const canvas = el("div", "bb-desk-canvas");
        const info = message(loading);
        const viewport = el("div", "bb-desk-viewport", canvas, info);
        const tasks = el("div", "bb-desk-tasks");
        tasks.setAttribute("role", "group");
        tasks.setAttribute("aria-label", tr("BiglyBT windows", "BiglyBT 窗口"));
        const zoom = el("select");
        zoom.setAttribute("aria-label", tr("Display scale", "画面缩放"));
        for (const value of [0, 0.5, 0.75, 1, 1.25, 1.5, 2])
            zoom.add(new Option(value ? value * 100 + "%" : tr("Fit to view", "适应窗口"), value));
        const full = namedButton("⛶", tr("Full screen", "全屏"), async () => {
            try {
                if (document.fullscreenElement) await document.exitFullscreen();
                else await parent.requestFullscreen();
            }
            catch (error) { notice(error.message, true); }
        });
        const access = el("span", "bb-desk-access");
        access.setAttribute("role", "status");
        const take = button(tr("Take control", "获取控制权"), () => acquire().catch(report));
        take.hidden = true;
        const back = button(tr("Exit control", "退出控制"), exit, "bb-desk-exit");
        back.title = tr("Return to the WebUI", "返回 WebUI");
        const globalTitle = tr("Global views", "全局视图");
        // Exit at the right so the pointer does not open qBt's menus on return.
        const toolbar = el("div", "bb-desk-tools", tasks, access, take, zoom, full,
            namedButton(icon("view-statistics"), globalTitle, () => openView("global", null, globalTitle)),
            namedButton(icon("configure"), tr("Desktop settings", "桌面设置"), settings), back);
        parent.append(toolbar, viewport);
        back.focus({ preventScroll: true });
        const windows = new Map();
        let controller, poll, stopped = false, auto = true, scale = 1, layer = 1, owned = false;
        let grabbing, front, needsUpdate = false;
        const modalParents = new Map();
        const writable = () => !stopped && status?.owned && status.control;
        function report(error) {
            if (!stopped) {
                access.textContent = error.message;
                checkStatus();
            }
        }
        function clear() {
            clearTimeout(poll);
            controller?.abort();
            for (const win of windows.values()) win.destroy();
            windows.clear();
            modalParents.clear();
            grabbing = front = null;
        }

        // Zoom only affects browser geometry. Drag commits use the original SWT units.
        // Measure the viewport border box rather than clientWidth/clientHeight so
        // scrollbars can never feed back into fit-to-view scaling and oscillate.
        function layout() {
            if (grabbing || stopped) return;
            const visible = [...windows.values()].filter(win => !win.data.minimized);
            if (!visible.length) {
                canvas.style.width = canvas.style.height = "";
                return;
            }
            const rect = viewport.getBoundingClientRect();
            const viewW = Math.floor(rect.width);
            const viewH = Math.floor(rect.height);
            if (viewW <= 0 || viewH <= 0) return;
            const minX = Math.min(...visible.map(w => w.data.x));
            const minY = Math.min(...visible.map(w => w.data.y));
            const width = Math.max(1, Math.max(...visible.map(w => w.data.x + w.data.width)) - minX);
            const availableW = Math.max(120, viewW - 8);
            const availableH = Math.max(100, viewH - 8);
            // The host reports outer bounds. The HTML title and optional menu
            // stay at native CSS height even when the SWT area is scaled.
            const metrics = visible.map(({ data: w, node }) => {
                const menu = node.querySelector(".bb-win-menubar");
                const trim = 2 + node.querySelector(".bb-win-title").offsetHeight + (menu?.offsetHeight || 0);
                return { node, w, trim, body: Math.max(1, w.height - trim) };
            });
            const fit = Math.min(availableW / width, ...metrics.map(({ w, body, trim }) =>
                Math.max(1, availableH - trim) / (w.y - minY + body)));
            const fixed = Number(zoom.value);
            scale = fixed || fit;
            const snap = fixed ? Math.round : Math.floor;
            let maxRight = 0, maxBottom = 0;
            for (const { w, node, body, trim } of metrics) {
                const left = 4 + snap((w.x - minX) * scale);
                const top = 4 + snap((w.y - minY) * scale);
                const boxW = Math.max(140, snap(w.width * scale));
                const boxH = Math.max(70, snap(body * scale) + trim);
                maxRight = Math.max(maxRight, left + boxW);
                maxBottom = Math.max(maxBottom, top + boxH);
                Object.assign(node.style, {
                    left: left + "px",
                    top: top + "px",
                    width: boxW + "px",
                    height: boxH + "px"
                });
            }
            canvas.style.width = (maxRight + 4) + "px";
            canvas.style.height = (maxBottom + 4) + "px";
        }
        const observer = new ResizeObserver(layout);
        observer.observe(viewport, { box: "border-box" });
        zoom.addEventListener("change", layout);
        function raise(win, reveal = false) {
            if (win.data.blocked) return;
            if (front !== win) {
                front?.node.classList.remove("bb-front");
                front?.task.removeAttribute("aria-current");
                front = win;
                win.node.classList.add("bb-front");
                win.task.setAttribute("aria-current", "true");
                win.node.style.zIndex = ++layer;
            }
            if (reveal) win.node.scrollIntoView({ block: "nearest", inline: "nearest" });
        }
        async function action(win, operation, params = {}) {
            if (!writable() || win.data.blocked || win.saving) return;
            if (operation === "close" && win.data.main) {
                const confirm = await ask(tr("Close the BiglyBT main window?", "关闭 BiglyBT 主窗口？"),
                    tr("BiglyBT and its WebUI may exit. To leave this page, use Exit control instead.",
                        "这可能退出 BiglyBT 并断开 WebUI。只需离开此页时，请使用“退出控制”。"),
                    null, tr("Close main window", "关闭主窗口"), true);
                if (!confirm || !writable() || win.data.blocked) return;
                params.confirmed = true;
            }
            win.saving = true;
            try {
                await post("window", { id: win.data.id, action: operation, ...params });
                if (operation === "resize" || operation === "restore" || operation === "maximize")
                    win.surface?.refresh(true);
            }
            catch (error) { report(error); }
            finally {
                win.saving = false;
                sync();
            }
        }
        function drag(win, handle, edges = "") {
            let origin;
            function end(e) {
                if (!origin || (e.pointerId != null && origin.pointer !== e.pointerId)) return;
                const start = origin;
                origin = null;
                grabbing = null;
                window.removeEventListener("blur", end);
                win.cancelDrag = null;
                win.node.classList.remove("bb-moving");
                if (e.type === "pointerup" && start.change) action(win, edges ? "resize" : "move", start.change);
                else {
                    layout();
                    if (e.type === "pointerup" && !edges && !win.data.active) action(win, "activate");
                }
            }
            handle.addEventListener("pointerdown", e => {
                if (grabbing || !writable() || e.button || e.target.closest("button") || win.data.blocked ||
                    win.data.maximized || win.saving) return;
                e.preventDefault();
                raise(win);
                handle.setPointerCapture(e.pointerId);
                grabbing = win;
                origin = { pointer: e.pointerId, x: e.clientX, y: e.clientY, scale,
                    left: win.node.offsetLeft, top: win.node.offsetTop, height: win.node.offsetHeight, data: win.data };
                win.node.classList.add("bb-moving");
                window.addEventListener("blur", end);
                win.cancelDrag = () => end({ type: "cancel" });
            });
            handle.addEventListener("pointermove", e => {
                if (!origin || origin.pointer !== e.pointerId || !writable()) return;
                const w = origin.data, zoom = origin.scale;
                const dx = Math.round((e.clientX - origin.x) / zoom);
                const dy = Math.round((e.clientY - origin.y) / zoom);
                const width = clamp(w.width + (edges.includes("w") ? -dx : edges.includes("e") ? dx : 0), 140, 8192);
                const height = clamp(w.height + (edges.includes("n") ? -dy : edges.includes("s") ? dy : 0), 70, 8192);
                const x = w.x + (!edges ? dx : edges.includes("w") ? w.width - width : 0);
                const y = w.y + (!edges ? dy : edges.includes("n") ? w.height - height : 0);
                origin.change = edges ? { x, y, width, height } : { x, y };
                Object.assign(win.node.style, {
                    left: origin.left + (x - w.x) * zoom + "px",
                    top: origin.top + (y - w.y) * zoom + "px",
                    width: Math.round(width * zoom) + "px",
                    height: origin.height + Math.round((height - w.height) * zoom) + "px"
                });
            });
            for (const type of ["pointerup", "pointercancel", "lostpointercapture"]) handle.addEventListener(type, end);
        }
        function createWindow(data) {
            const title = el("strong");
            const min = namedButton("−", tr("Minimize", "最小化"), () => action(win, "minimize"));
            const toggle = () => action(win, win.data.maximized ? "restore" : "maximize");
            const max = namedButton("□", tr("Maximize", "最大化"), toggle);
            const close = namedButton("×", tr("Close", "关闭"), () => action(win, "close"), "bb-win-close");
            const bar = el("div", "bb-win-title", hostIcon(data.image) || icon("network-server"), title, min, max, close);
            const menus = el("div", "bb-win-menubar");
            menus.setAttribute("role", "group");
            menus.setAttribute("aria-label", tr("Application menu", "应用菜单"));
            const content = el("div", "bb-win-content");
            const node = el("section", "bb-desk-window", bar, menus, content);
            const task = button("", () => {
                if (win.data.blocked) return;
                raise(win, true);
                if (writable()) action(win, win.data.minimized ? "restore" : "activate");
            });
            const win = { node, task, data, update, destroy };
            let menuSignature, closeMenu, menuVersion = 0;
            async function openMenu(anchor, menuId, choice) {
                if (!writable() || win.data.blocked || win.data.minimized) return;
                closeMenu?.();
                const version = ++menuVersion;
                try {
                    const result = await post("window", { id: data.id, action: "menu", menuId,
                        ...(choice ? { choice } : {}) });
                    if (version !== menuVersion || !anchor.isConnected || anchor.disabled) return;
                    if (result.menu?.length) {
                        const box = anchor.getBoundingClientRect();
                        closeMenu = contextMenu(anchor, { x: box.left, y: box.bottom }, result.menu,
                            id => openMenu(anchor, menuId, id), data.id, result.popup, true);
                    }
                    else {
                        sync();
                        win.surface?.refresh(true);
                    }
                }
                catch (error) { report(error); }
            }
            function updateMenus(w) {
                const disabled = !writable() || w.blocked || w.minimized;
                const signature = JSON.stringify([disabled, w.menus]);
                if (signature === menuSignature) return;
                menuSignature = signature;
                ++menuVersion;
                closeMenu?.();
                menus.replaceChildren();
                for (const item of w.menus || []) {
                    const anchor = button(item.label, () => openMenu(anchor, item.id));
                    const image = hostIcon(item.image);
                    if (image) anchor.prepend(image);
                    if (item.tip) anchor.title = item.tip;
                    anchor.disabled = disabled || !item.enabled;
                    menus.append(anchor);
                }
            }
            bar.addEventListener("dblclick", e => {
                if (!e.target.closest("button") && !max.hidden && !max.disabled) toggle();
            });
            node.addEventListener("pointerdown", e => {
                raise(win);
                if (e.target.classList.contains("bb-swt-picture") && !win.data.active) action(win, "activate");
            }, true);
            drag(win, bar);
            for (const edges of ["nw", "n", "ne", "e", "se", "s", "sw", "w"]) {
                const grip = el("i", "bb-win-grip bb-win-" + edges);
                drag(win, grip, edges);
                node.append(grip);
            }
            canvas.append(node);
            tasks.append(task);
            function update(w) {
                const old = win.data;
                win.data = w;
                updateMenus(w);
                const name = w.title || (w.main ? "BiglyBT" : tr("Untitled window", "未命名窗口"));
                if (old.image !== w.image) bar.firstElementChild.replaceWith(hostIcon(w.image) || icon("network-server"));
                title.textContent = name;
                task.textContent = (w.minimized ? "− " : w.modal ? "◇ " : "") + name;
                const image = hostIcon(w.image);
                if (image) task.prepend(image);
                task.title = w.blocked ? tr("Blocked by a dialog", "请先处理对话框") : name;
                task.disabled = w.blocked || (w.minimized && !writable());
                node.hidden = !!w.minimized;
                node.classList.toggle("bb-blocked", !!w.blocked);
                node.classList.toggle("bb-resizable", !!(writable() && !w.blocked && !w.maximized && w.resizable));
                node.classList.toggle("bb-movable", !!(writable() && !w.blocked && !w.maximized));
                min.hidden = w.minimizable === false;
                max.hidden = w.maximizable === false;
                close.hidden = !w.closable;
                max.title = w.maximized ? tr("Restore", "还原") : tr("Maximize", "最大化");
                max.setAttribute("aria-label", max.title);
                max.textContent = w.maximized ? "❐" : "□";
                min.disabled = max.disabled = close.disabled = !writable() || w.blocked;
                if (w.minimized) {
                    win.surface?.destroy();
                    win.surface = null;
                    return;
                }
                win.surface ??= picture(content, w.id, name, { windowMode: true, afterInput: sync, stale: sync });
                win.surface.block(!!w.blocked);
                if (old.width !== w.width || old.height !== w.height) win.surface.refresh(true);
            }
            function destroy() {
                ++menuVersion;
                closeMenu?.();
                win.cancelDrag?.();
                win.surface?.destroy();
                if (grabbing === win) grabbing = null;
                if (front === win) front = null;
                node.remove();
                task.remove();
            }
            return win;
        }
        function reconcile(rows) {
            const ids = new Set(rows.map(row => row.id));
            const prior = [...windows.values()].find(win => win.surface?.focused);
            const active = rows.find(w => w.active && !w.blocked && !w.minimized) ||
                rows.findLast(w => w.modal && !w.blocked && !w.minimized);
            for (const [id, win] of windows) {
                if (ids.has(id)) continue;
                win.destroy();
                windows.delete(id);
            }
            for (const data of rows) {
                if (!windows.has(data.id)) windows.set(data.id, createWindow(data));
                windows.get(data.id).update(data);
            }
            if (active) {
                const target = windows.get(active.id);
                const restore = prior && !ids.has(prior.data.id) && modalParents.get(prior.data.id) === active.id;
                const modal = active.modal && prior && prior !== target && prior.data.blocked;
                if (modal) modalParents.set(active.id, prior.data.id);
                if (front !== target && (writable() || !front || front.data.blocked || active.modal)) raise(target);
                if ((modal || restore) && document.hasFocus() && document.activeElement === document.body)
                    target.surface?.focus();
            }
            for (const id of modalParents.keys()) if (!ids.has(id)) modalParents.delete(id);
            layout();
            info.textContent = rows.length ? tr("All windows are minimized", "所有窗口均已最小化") :
                tr("No BiglyBT windows are open.", "当前没有打开的 BiglyBT 窗口。");
            info.hidden = rows.some(w => !w.minimized);
        }
        async function sync() {
            clearTimeout(poll);
            if (stopped || document.hidden || !status?.control || !status.available) return;
            if (controller) {
                needsUpdate = true;
                return;
            }
            const token = controller = new AbortController();
            try {
                const data = await get("windows", {}, token.signal);
                if (!token.signal.aborted && !stopped) reconcile(data);
            }
            catch (error) {
                if (token.signal.aborted) return;
                if (denied(error)) clear();
                report(error);
            }
            finally {
                controller = null;
                if (!stopped && !document.hidden && status?.control)
                    poll = setTimeout(sync, needsUpdate ? 0 : 1600);
                needsUpdate = false;
            }
        }
        const unsubscribe = watch(state => {
            const enabled = state.available && state.control;
            take.hidden = !enabled || state.owned || state.busy;
            if (state.offline) {
                access.textContent = state.reason;
                for (const win of windows.values()) win.surface?.permissions();
                return;
            }
            if (owned && !state.owned) clear();
            owned = state.owned;
            if (!enabled) {
                clear();
                access.classList.remove("bb-owned");
                access.textContent = state.view ? tr("View access only", "仅可访问视图") : tr("Control unavailable", "无法控制");
                info.hidden = false;
                info.textContent = state.available && state.view ? controlRequired : unavailable(state);
                return;
            }
            if (auto) {
                auto = false;
                if (!state.owned && !state.busy) acquire().catch(report);
            }
            access.textContent = state.owned ? tr("In control · Shift+Esc releases input", "控制中 · Shift+Esc 退出输入")
                : readOnly(state);
            access.title = access.textContent;
            access.classList.toggle("bb-owned", !!state.owned);
            for (const win of windows.values()) win.update(win.data);
            if (!controller && !windows.size) sync();
        });
        function visibility() {
            if (document.hidden) clearTimeout(poll);
            else sync();
        }
        document.addEventListener("visibilitychange", visibility);
        // A click in the padding or Shift+Escape may return focus to the body.
        // In control mode a subsequent Delete must not affect the hidden qBt list.
        function shield(e) {
            if (e.target === document.body || parent.contains(e.target)) e.stopPropagation();
        }
        document.addEventListener("keydown", shield);
        return () => {
            stopped = true;
            if (document.fullscreenElement === parent) document.exitFullscreen().catch(() => {});
            document.removeEventListener("visibilitychange", visibility);
            document.removeEventListener("keydown", shield);
            observer.disconnect();
            clear();
            unsubscribe();
            release();
            parent.remove();
        };
    }

    function entryPoints() {
        const list = byId("mainWindowTabsList");
        const link = el("li", "", el("a", "", icon("network-server"), tr("Control BiglyBT", "控制 BiglyBT")));
        link.id = "biglyDesktopTabLink";
        link.tabIndex = 0;
        link.addEventListener("keydown", e => { if (["Enter", " "].includes(e.key)) link.click(); });
        list.append(link);
        // Do not let MochaUI select or persist this temporary workspace. The
        // original tab, table selection and filters stay mounted while hidden.
        link.addEventListener("click", e => {
            e.preventDefault();
            e.stopImmediatePropagation();
            if (!forwarding || byId("biglyDesktop")) return;
            const page = el("main", "bb-desk");
            page.id = "biglyDesktop";
            page.setAttribute("aria-label", tr("Control BiglyBT", "控制 BiglyBT"));
            document.body.append(page);
            exitWorkspace = () => {
                exitWorkspace = null;
                leave();
                window.MochaUI?.Desktop.setDesktopSize();
                if (forwarding) link.focus({ preventScroll: true });
            };
            const leave = workspace(page, exitWorkspace);
        }, true);

        // MochaUI loads panel headers and bodies independently over XHR.
        const regions = new Map([["searchResults", "search"], ["rssView", "rss"], ["logView", "log"],
            ["propPeers", "peer"], ["propTrackers", "tracker"], ["propFiles", "file"]]);
        const observer = new MutationObserver(install);
        function install() {
            if (byId("propertiesTabs") && byId("propGeneral") && !byId("propBiglyLink"))
                installDetails(byId("propertiesTabs"));
            for (const [id, scope] of regions) {
                const panel = byId(id);
                if (!panel) continue;
                installRegion(objectScopes.has(scope) ? panel.firstElementChild : panel, scope);
                regions.delete(id);
            }
            if (!regions.size && byId("propBiglyLink")) observer.disconnect();
        }
        observer.observe(byId("pageWrapper"), { subtree: true, childList: true });
        install();
    }
    entryPoints();
    const initialStatus = checkStatus();
    return Object.freeze({ mount, openView, acquire, runMenu, mainMenu, get forwarding() { return forwarding; } });
})();
