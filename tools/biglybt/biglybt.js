/* Shared UI for the BiglyBT bridge. Server strings are always plain text. */
"use strict";

window.qBittorrent.BiglyBT = (() => {
    const chinese = document.documentElement.lang.toLowerCase().startsWith("zh");
    const tr = (en, zh) => chinese ? zh : en;
    const el = (tag, cls = "", ...children) => {
        const element = document.createElement(tag);
        if (cls) element.className = cls;
        for (const child of children)
            if (child != null) element.append(child);
        return element;
    };
    // Both standalone links and links embedded in PIF help text use the same
    // policy. Host strings are never assigned to innerHTML.
    function helpLink(url, text) {
        if (!/^https?:\/\//i.test(url || "")) return text;
        const link = el("a", "", text);
        link.href = url;
        if (!link.hostname || link.username || link.password) return text;
        link.target = "_blank";
        link.rel = "noopener noreferrer";
        return link;
    }
    function helpText(p, key) {
        const parts = p[key + "Parts"];
        if (!parts) return [p[key] ?? ""];
        return parts.map(part => typeof part === "string" ? part : helpLink(part.url, part.text));
    }
    const button = (label, click, cls = "") => {
        const b = el("button", cls, label);
        b.type = "button";
        b.addEventListener("click", click);
        return b;
    };
    const icon = name => {
        const image = el("img", "bb-icon");
        image.alt = "";
        image.src = "images/" + name + ".svg";
        return image;
    };
    const field = (type, value = "") => {
        const control = el("input");
        control.type = type;
        control.value = value ?? "";
        control.autocomplete = type === "password" ? "new-password" : "off";
        return control;
    };

    async function request(url, params = {}, post = false, signal) {
        const data = new URLSearchParams(params);
        const response = await fetch(post ? url : url + "?" + data, {
            method: post ? "POST" : "GET",
            body: post ? data : undefined,
            cache: "no-store", signal
        });
        if (!response.ok) {
            const message = (await response.text()).trim();
            const fallback = response.status === 403
                ? tr("Permission denied. Check the session and plugin settings.", "拒绝访问，请检查登录状态和插件设置。")
                : response.statusText;
            const error = new Error(response.status + " · " + (message || fallback));
            error.status = response.status;
            throw error;
        }
        return response.json();
    }
    const api = (route, ...args) => request("api/biglybt/v1/" + route, ...args);

    // Native modal focus containment also works above qBt's floating windows.
    function modal(title, cls, close) {
        const dialog = el("dialog", "bb-dialog " + cls);
        dialog.setAttribute("aria-label", title);
        const cancel = () => close ? close() : dialog.close();
        const x = button("×", cancel, "bb-x");
        x.title = tr("Close", "关闭");
        x.setAttribute("aria-label", x.title);
        const header = el("header", "bb-title", icon("network-server"), el("strong", "", title), x);
        const body = el("div", "bb-body");
        const footer = el("footer", "bb-footer");
        dialog.append(header, body, footer);
        dialog.addEventListener("cancel", event => {
            event.preventDefault();
            cancel();
        });
        // Keep Delete, Escape and Ctrl+A away from qBt's torrent list.
        dialog.addEventListener("keydown", event => event.stopPropagation());
        dialog.addEventListener("close", () => dialog.remove(), { once: true });
        document.body.append(dialog);
        return { dialog, body, footer };
    }

    function notice(message, error = false) {
        document.getElementById("biglybtNotice")?.remove();
        const toast = el("div", "bb-notice" + (error ? " bb-error" : ""), message);
        toast.id = "biglybtNotice";
        toast.setAttribute("role", error ? "alert" : "status");
        const dismiss = button("×", () => toast.remove(), "bb-x");
        dismiss.title = tr("Close", "关闭");
        toast.append(dismiss);
        document.body.append(toast);
        setTimeout(() => toast.remove(), error ? 10000 : 4500);
    }

    function browseButton(control, type) {
        const browse = button(icon("folder-documents"), async () => {
            const selected = await browsePath(type, control.value);
            if (selected === null || !control.isConnected || control.disabled) return;
            control.value = selected;
            control.dispatchEvent(new InputEvent("input", { bubbles: true }));
            control.focus();
        }, "bb-browse");
        browse.title = tr("Browse on the server…", "浏览服务器路径…");
        browse.setAttribute("aria-label", browse.title);
        return browse;
    }

    function browsePath(type, initial) {
        return new Promise(resolve => {
            const file = type === "file";
            const title = file ? tr("Select a server file", "选择服务器文件") : tr("Select a server folder", "选择服务器文件夹");
            const { dialog, body, footer } = modal(title, "bb-path-dialog");
            const sep = window.qBittorrent.Filesystem.getServerPathSeparator();
            const normalize = path => sep === "\\" ? path.replaceAll("/", sep) : path;
            const parent = path => {
                const root = sep === "\\" ? path.match(/^(?:[A-Za-z]:\\|\\\\[^\\]+\\[^\\]+\\?)/)?.[0] : "/";
                if (!path || path === root) return path;
                const clean = path.endsWith(sep) ? path.slice(0, -1) : path;
                return clean.slice(0, Math.max(root?.length || 0, clean.lastIndexOf(sep)));
            };
            const fallback = window.qBittorrent.Cache.preferences.get()?.save_path;
            const start = normalize(initial || fallback || (sep === "\\" ? "C:\\" : "/"));
            const path = field("text", file && initial ? parent(start) : start);
            const up = button(icon("go-up"), () => load(parent(current)));
            up.title = tr("Parent folder", "上级目录");
            const go = button(tr("Go", "前往"), () => load(path.value));
            path.setAttribute("aria-label", tr("Server path", "服务器路径"));
            const filter = field("search");
            filter.placeholder = tr("Filter this folder", "筛选此目录");
            const rows = el("div", "bb-path-list");
            const status = el("div", "bb-path-status");
            status.setAttribute("role", "status");
            let current = "", selected = "", result = null, entries = [], abort;
            const accept = button(tr("Select", "选择"), () => {
                result = selected;
                dialog.close();
            }, "bb-primary");
            const select = value => {
                selected = value;
                accept.disabled = !value;
                status.textContent = value;
            };
            function render() {
                const query = filter.value.toLowerCase();
                const fragment = document.createDocumentFragment();
                for (const entry of entries) {
                    if (!entry.name.toLowerCase().includes(query)) continue;
                    const dir = entry.type === "dir";
                    const full = current + (current.endsWith(sep) ? "" : sep) + entry.name;
                    const row = button(entry.name, () => {
                        if (dir) return load(full);
                        rows.querySelector(".bb-selected")?.classList.remove("bb-selected");
                        row.classList.add("bb-selected");
                        select(full);
                    });
                    row.prepend(icon(dir ? "folder-documents" : "name"));
                    if (selected === full) row.classList.add("bb-selected");
                    fragment.append(row);
                }
                if (!fragment.childNodes.length) fragment.append(el("p", "bb-empty", tr("No entries", "无匹配项")));
                rows.replaceChildren(fragment);
                rows.scrollTop = 0;
            }
            async function load(raw) {
                const dirPath = normalize(raw);
                path.value = dirPath;
                abort?.abort();
                const token = abort = new AbortController();
                up.disabled = filter.disabled = true;
                select("");
                status.classList.remove("bb-error");
                rows.replaceChildren(el("p", "bb-empty", tr("Loading…", "正在加载…")));
                try {
                    const data = await request("api/v2/app/getDirectoryContent",
                        { dirPath, withMetadata: true, mode: file ? "all" : "dirs" }, false, token.signal);
                    if (token.signal.aborted) return;
                    entries = data.sort((a, b) => (b.type === "dir") - (a.type === "dir") || a.name.localeCompare(b.name));
                    current = dirPath;
                    select(file ? "" : current);
                    filter.value = "";
                    filter.disabled = false;
                    render();
                }
                catch (error) {
                    if (token.signal.aborted) return;
                    rows.replaceChildren();
                    status.classList.add("bb-error");
                    status.textContent = error.message;
                    current = dirPath;
                }
                up.disabled = !current || current === parent(current);
            }
            path.addEventListener("keydown", event => {
                if (event.key === "Enter") load(path.value);
            });
            path.addEventListener("input", () => {
                abort?.abort();
                select("");
                rows.replaceChildren();
                filter.disabled = true;
            });
            filter.addEventListener("input", render);
            body.append(el("div", "bb-line", up, path, go), filter, rows, status);
            footer.append(button(tr("Cancel", "取消"), () => dialog.close()), accept);
            dialog.addEventListener("close", () => {
                abort?.abort();
                resolve(result);
            });
            dialog.showModal();
            load(path.value);
        });
    }

    // Both config actions and plugin menu items can request confirmation.
    function ask(title, message, input, ok = tr("Continue", "继续"), desktop = false) {
        return new Promise(resolve => {
            const { dialog, body, footer } = modal(title, "bb-prompt");
            if (desktop) dialog.classList.add("bb-desk-confirm");
            if (message) body.append(el("p", "bb-message", message));
            let control, result = null;
            const submit = () => {
                if (control && !control.reportValidity()) return;
                result = control?.value ?? true;
                dialog.close();
            };
            if (input) {
                control = field(input.type === "int" ? "number" : "text", input.value ?? "");
                control.required = true;
                if (input.min != null) control.min = input.min;
                if (input.max != null) control.max = input.max;
                const line = el("div", "bb-line", control);
                if (["directory", "file"].includes(input.type)) line.append(browseButton(control, input.type));
                const label = el("label", "", input.label);
                control.id = "biglybtPromptInput";
                label.htmlFor = control.id;
                control.addEventListener("keydown", e => {
                    if (e.key === "Enter" && !e.isComposing) submit();
                });
                body.append(label, line);
            }
            const cancel = button(tr("Cancel", "取消"), () => dialog.close());
            footer.append(cancel, button(ok, submit, "bb-primary"));
            dialog.addEventListener("close", () => resolve(result), { once: true });
            dialog.showModal();
            (control || cancel).focus();
        });
    }

    return { tr, el, button, icon, field, modal, ask, notice, api, browseButton, helpLink, helpText };
})();
