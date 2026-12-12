/* BiglyBT configuration is read and edited by section. */
"use strict";

(() => {
    const bridge = window.qBittorrent.BiglyBT;
    const { tr, el, button, icon, field, modal, ask, api, browseButton, helpLink, helpText } = bridge;
    const modes = [tr("Beginner", "初级"), tr("Intermediate", "中级"), tr("Advanced", "高级")];
    const blank = tr("No matching settings", "没有匹配的设置");
    const search = (id, label) => {
        const input = field("search");
        input.id = id;
        input.placeholder = label;
        input.setAttribute("aria-label", label);
        return input;
    };
    const normalized = text => String(text ?? "").trim().toLocaleLowerCase();
    const readable = value => typeof value !== "boolean" ? String(value ?? "")
        : value ? tr("On", "开") : tr("Off", "关");
    const hasConflict = (p, draft) => draft && (draft.conflict || (p.type !== "password" && draft.old !== p.value));
    let instance;

    class Editor {
        constructor() {
            this.drafts = new Map();
            this.rows = new Map();
            this.sections = [];
            this.collapsed = new Set();
            this.current = null;
            this.layout = null;
            const ui = modal(tr("BiglyBT Settings", "BiglyBT 设置"), "bb-settings", () => this.dismiss());
            this.dialog = ui.dialog;
            this.dialog.id = "biglybtSettings";
            this.dialog.addEventListener("close", () => {
                this.clearRows();
                clearInterval(this.timer);
                this.read?.abort();
                this.stop?.abort();
                instance = null;
            });
            this.mode = el("select");
            this.mode.id = "biglybtMode";
            this.mode.title = tr("Filters this window only", "仅用于筛选此窗口的内容");
            modes.forEach((name, i) => this.mode.add(new Option(name, i)));
            this.mode.addEventListener("change", () => this.showMode());
            const modeLabel = el("label", "", tr("User mode", "用户模式"));
            modeLabel.htmlFor = this.mode.id;
            this.sectionSearch = search("biglybtSectionSearch", tr("Find a section", "查找设置章节"));
            this.sectionSearch.addEventListener("input", () => this.tree());
            this.treeBox = el("nav", "bb-tree");
            this.treeBox.setAttribute("aria-label", tr("Settings sections", "设置章节"));
            this.side = el("aside", "bb-side", this.sectionSearch, this.treeBox,
                el("div", "bb-line bb-mode", modeLabel, this.mode));
            this.heading = el("strong", "bb-heading", tr("Loading…", "正在加载…"));
            this.filter = search("biglybtParameterSearch", tr("Filter settings", "筛选设置项"));
            this.filter.addEventListener("input", () => this.display());
            this.refresh = button(icon("view-refresh"), () => this.reload(), "bb-refresh");
            this.refresh.id = "biglybtRefresh";
            this.refresh.title = tr("Refresh from BiglyBT", "从 BiglyBT 刷新");
            this.refresh.setAttribute("aria-label", this.refresh.title);
            this.fields = el("div", "bb-fields");
            this.error = el("div", "bb-error");
            this.error.setAttribute("role", "alert");
            this.status = el("span", "bb-status");
            this.status.setAttribute("role", "status");
            this.revert = button(tr("Revert", "撤销更改"), () => this.revertChanges());
            this.apply = button(tr("Apply section", "应用本节更改"), () => this.save(), "bb-primary");
            this.apply.id = "biglybtApply";
            this.apply.disabled = this.revert.disabled = true;
            const bar = el("div", "bb-line bb-toolbar", this.heading, this.filter, this.refresh);
            ui.body.append(this.side, el("div", "bb-main", bar, this.error, this.fields));
            ui.footer.append(this.status, this.revert, this.apply, button(tr("Close", "关闭"), () => this.dismiss()));
            this.dialog.showModal();
            this.sectionSearch.focus();
            this.reload();
            this.timer = setInterval(() => {
                if (!document.hidden && !this.pending && !this.busy && this.current && !this.current.client)
                    this.load(true);
            }, 4000);
        }

        get changes() { return this.drafts.get(this.current?.id); }
        get level() { return Number(this.mode.value); }
        get dirty() { return [...this.drafts.values()].some(set => set.size > 0); }
        get visibleSections() { return this.sections.filter(s => (s.mode ?? 0) <= this.level); }

        async dismiss(openPreferences = false) {
            if (this.busy || this.confirming) return;
            if (this.dirty) {
                this.confirming = true;
                const discard = await ask(tr("Unsaved changes", "尚未保存的更改"),
                    tr("Discard your changes in all sections?", "要放弃所有章节中未应用的更改吗？"), null, tr("Discard", "放弃"));
                this.confirming = false;
                if (!discard) return;
            }
            this.dialog.close();
            if (openPreferences) document.getElementById("preferencesLink").click();
        }

        async reload() {
            if (this.busy) return;
            this.stop?.abort();
            this.read?.abort();
            const token = this.stop = new AbortController();
            this.refresh.disabled = true;
            try {
                const data = await api("config/sections", {}, false, token.signal);
                if (token.signal.aborted) return;
                if (!this.sections.length) this.mode.value = String(data.mode ?? 0);
                this.sections = data.sections;
                this.error.textContent = "";
                this.showMode(true);
            }
            catch (error) {
                if (!token.signal.aborted) this.error.textContent = error.message;
            }
            finally {
                if (!token.signal.aborted) this.refresh.disabled = false;
            }
        }

        showMode(refresh = false) {
            const list = this.visibleSections;
            const selected = list.find(s => s.id === this.current?.id)
                || list.find(s => !s.client) || list[0];
            if (!selected) {
                this.current = null;
                this.clearRows();
                this.fields.replaceChildren();
                this.heading.textContent = blank;
                this.tree();
                this.display();
                return;
            }
            if (selected.id !== this.current?.id || selected.client) this.choose(selected);
            else {
                this.current = selected;
                this.tree();
                this.display();
                if (refresh) this.load(true);
            }
        }

        tree() {
            const visible = this.visibleSections;
            const byId = new Map(visible.map(s => [s.id, s]));
            const query = normalized(this.sectionSearch.value);
            const children = new Map(), matches = new Set();
            for (const s of visible) {
                const parent = s.parent && byId.has(s.parent) ? s.parent : "";
                if (!children.has(parent)) children.set(parent, []);
                children.get(parent).push(s);
                if (query && normalized(s.label).includes(query)) {
                    for (let node = s; node && !matches.has(node.id); node = byId.get(node.parent))
                        matches.add(node.id);
                }
            }
            const fragment = document.createDocumentFragment();
            const visit = (s, depth) => {
                if (query && !matches.has(s.id)) return;
                const nested = children.get(s.id);
                const expanded = !!query || !this.collapsed.has(s.id);
                const line = el("div", "bb-branch");
                line.style.paddingInlineStart = (depth * 13 + 3) + "px";
                const toggle = button(expanded ? "▾" : "▸", () => {
                    if (expanded) this.collapsed.add(s.id); else this.collapsed.delete(s.id);
                    this.tree();
                }, "bb-toggle");
                if (nested) {
                    toggle.setAttribute("aria-expanded", String(expanded));
                    toggle.setAttribute("aria-label", s.label);
                    toggle.disabled = !!query;
                }
                else toggle.style.visibility = "hidden";
                const item = button(s.label, () => this.choose(s), "bb-section");
                item.dataset.sectionId = s.id;
                item.title = s.label;
                if (s.client === "preferences") item.append(" …");
                if (s.id === this.current?.id) item.setAttribute("aria-current", "page");
                line.append(toggle, item);
                fragment.append(line);
                if (nested && expanded) nested.forEach(child => visit(child, depth + 1));
            };
            children.get("")?.forEach(s => visit(s, 0));
            if (!fragment.childNodes.length) fragment.append(el("p", "bb-empty", tr("No matching sections", "没有匹配的章节")));
            const top = this.treeBox.scrollTop;
            this.treeBox.replaceChildren(fragment);
            this.treeBox.scrollTop = top;
            this.markDrafts();
        }

        markDrafts() {
            for (const item of this.treeBox.querySelectorAll("[data-section-id]"))
                item.classList.toggle("bb-edited", !!this.drafts.get(item.dataset.sectionId)?.size);
        }

        choose(section) {
            if (this.busy) return;
            if (section.client === "preferences") return this.dismiss(true);
            this.read?.abort();
            this.current = section;
            if (!this.drafts.has(section.id)) this.drafts.set(section.id, new Map());
            this.layout = null;
            this.clearRows();
            this.filter.value = "";
            this.filter.disabled = !!section.client;
            this.apply.disabled = this.revert.disabled = true;
            this.heading.textContent = section.label;
            this.heading.title = section.label;
            this.error.textContent = this.status.textContent = "";
            this.fields.replaceChildren();
            this.fields.scrollTop = 0;
            this.tree();
            if (section.client === "group") {
                const children = this.visibleSections.filter(s => s.parent === section.id);
                for (const child of children)
                    this.fields.append(button(child.label, () => this.choose(child), "bb-child"));
                if (!children.length) this.fields.append(el("p", "bb-empty", blank));
                return;
            }
            this.load(false);
        }

        async load(quiet) {
            this.read?.abort();
            const token = this.read = new AbortController();
            this.pending = true;
            if (!quiet) this.status.textContent = tr("Loading…", "正在加载…");
            try {
                const result = await api("config/parameters", { section: this.current.id }, false, token.signal);
                if (token.signal.aborted) return;
                if (this.error.dataset.read) this.error.textContent = "";
                this.render(result.parameters);
            }
            catch (error) {
                if (token.signal.aborted) return;
                this.error.dataset.read = "true";
                this.error.textContent = error.message;
                this.status.textContent = "";
            }
            finally {
                if (!token.signal.aborted) this.pending = false;
            }
        }

        clearRows() {
            for (const row of this.rows.values()) row.unmount?.();
            this.rows.clear();
        }

        render(parameters) {
            // A password has no readable value. A changed opaque parameter id
            // represents a new revision of the same server-side field.
            for (const p of parameters) {
                if (p.type !== "password" || !p.fieldId) continue;
                for (const [prior, draft] of this.changes) {
                    if (draft.fieldId === p.fieldId && prior !== p.id) {
                        this.changes.delete(prior);
                        this.changes.set(p.id, { ...draft, conflict: true });
                        break;
                    }
                }
            }
            // Refresh values in place. Rebuilding fields during every poll would
            // interrupt typing, IME composition, selection and open select menus.
            const layout = JSON.stringify(parameters.map(({ value, enabled, resettable, reason, ...p }) => p));
            const rebuilt = layout !== this.layout;
            if (rebuilt) {
                this.layout = layout;
                const top = this.fields.scrollTop;
                this.clearRows();
                this.fields.replaceChildren();
                const groups = new Map([["", this.fields]]);
                for (const p of parameters) {
                    let key = "";
                    for (const part of (p.group || "").split(" / ").map(s => s.trim()).filter(Boolean)) {
                        const parent = groups.get(key);
                        key += "/" + part;
                        if (!groups.has(key)) {
                            const group = el("fieldset", "bb-group", el("legend", "", part));
                            groups.set(key, group);
                            parent.append(group);
                        }
                    }
                    const row = this.build(p);
                    this.rows.set(p.id, row);
                    groups.get(key).append(row.element);
                }
                this.empty = el("p", "bb-empty", blank);
                this.fields.append(this.empty);
                this.fields.scrollTop = top;
            }
            for (const p of parameters) {
                const row = this.rows.get(p.id);
                const draft = this.changes.get(p.id);
                const previous = row.p;
                row.p = p;
                if (draft && !draft.reset && p.type !== "password" && p.value === draft.value)
                    this.changes.delete(p.id);
                if (rebuilt || (!this.changes.has(p.id) && previous.value !== p.value))
                    row.write(draft?.reset ? (p.resetValue ?? p.value) : (this.changes.get(p.id)?.raw ?? p.value));
            }
            this.display();
        }

        build(p) {
            const element = el("div", "bb-param");
            element.dataset.paramId = p.id;
            const label = el("label", "bb-label", ...helpText(p, "label"));
            const editor = el("div", "bb-control");
            const row = { element, editor, p, write: () => {} };
            let control;
            const input = (type, multiline = false) => {
                control = multiline ? el("textarea") : field(type);
                if (p.hint) control.placeholder = p.hint;
                if (p.maxLength > 0) control.maxLength = p.maxLength;
                if (type === "number") {
                    control.required = true;
                    control.step = p.type === "float" ? "any" : "1";
                    if (p.min != null) control.min = p.min;
                    if (p.max != null) control.max = p.max;
                    row.read = () => control.valueAsNumber;
                    row.raw = () => control.value;
                }
                else row.read = () => control.value;
                row.write = v => { control.value = v ?? ""; };
            };
            switch (p.type) {
                case "swt":
                    element.classList.add("bb-embedded");
                    break;
                case "boolean":
                    control = field("checkbox");
                    row.read = () => control.checked;
                    row.write = v => { control.checked = !!v; };
                    break;
                case "select":
                    control = el("select");
                    for (const [i, option] of (p.options || []).entries())
                        control.add(new Option(option.label, String(i)));
                    row.read = () => p.options[control.selectedIndex]?.value;
                    row.write = v => { control.selectedIndex = p.options?.findIndex(item => item.value === v) ?? -1; };
                    break;
                case "int":
                case "float": input("number"); break;
                case "password":
                    input("password");
                    control.placeholder = tr("Enter a new password", "输入新密码");
                    break;
                case "color": input("color"); break;
                case "file":
                case "directory":
                    input("text");
                    row.browse = browseButton(control, p.type);
                    break;
                case "string": input("text", p.multiline); break;
                case "action":
                    control = button(p.button || p.label, () => this.invoke(row));
                    if (!p.button || p.button === p.label) label.textContent = "";
                    break;
                case "link":
                    if (p.url) {
                        const link = helpLink(p.url, p.button || p.label || p.url);
                        if (p.label && p.button && p.label !== p.button) label.append(" ", link);
                        else label.replaceChildren(link);
                    }
                    break;
                case "label": break;
                default: {
                    const text = el("span", "bb-info");
                    row.write = value => {
                        if (row.p.valueParts) text.replaceChildren(...helpText(row.p, "value"));
                        else text.textContent = readable(value);
                    };
                    editor.append(text);
                }
            }
            if (control) {
                row.control = control;
                control.id = "bb-param-" + this.rows.size;
                label.htmlFor = control.id;
                editor.append(control);
                if (row.browse) editor.append(row.browse);
                if (p.suffix) editor.append(el("span", "bb-suffix", ...helpText(p, "suffix")));
                if (row.read) control.addEventListener("input", () => this.edit(row));
            }
            if (["label", "link"].includes(p.type)) element.classList.add("bb-text-only");
            if (p.hint) element.title = p.hint;
            row.reason = el("small", "bb-reason");
            row.reset = button(tr("Reset", "重置"), () => this.reset(row), "bb-reset");
            row.reset.title = tr("Restore the default value when applying this section", "应用本节更改时恢复默认值");
            row.conflictText = el("span");
            row.conflict = el("div", "bb-conflict", row.conflictText,
                button(tr("Use server value", "采用服务器值"), () => this.undo(row)),
                button(tr("Keep my edit", "保留我的修改"), () => {
                    const draft = this.changes.get(row.p.id);
                    draft.old = row.p.value;
                    draft.conflict = false;
                    this.display();
                }));
            element.append(label, editor, row.reset, row.reason, row.conflict);
            return row;
        }

        edit(row) {
            const { id, type, value } = row.p;
            const next = row.read();
            if ((type === "password" && !next) || next === value) this.changes.delete(id);
            else {
                const before = this.changes.get(id);
                this.changes.set(id, {
                    old: before ? before.old : value, value: next, raw: row.raw ? row.raw() : next,
                    fieldId: row.p.fieldId, conflict: before?.conflict
                });
            }
            this.display();
        }

        undo(row) {
            this.changes.delete(row.p.id);
            row.write(row.p.value);
            this.display();
        }

        reset(row) {
            const p = row.p;
            if (this.changes.has(p.id)) return this.undo(row);
            this.changes.set(p.id, { old: p.value, reset: true, fieldId: p.fieldId });
            if (p.resetValue != null) row.write(p.resetValue);
            this.display();
        }

        enabled(p, seen = new Set()) {
            if (p.enabled === false || seen.has(p.id)) return false;
            seen.add(p.id);
            for (const condition of p.requires || []) {
                const source = this.rows.get(condition.id)?.p;
                if (!source || !this.enabled(source, new Set(seen))) return false;
                const draft = this.changes.get(source.id);
                const value = draft?.reset ? (source.resetValue ?? source.value) : (draft?.value ?? source.value);
                if (value !== condition.value) return false;
            }
            return true;
        }

        display() {
            const query = normalized(this.filter.value);
            let visible = 0, conflicts = 0, blocked = 0;
            for (const row of this.rows.values()) {
                const { p, element, control } = row;
                const draft = this.changes.get(p.id);
                const conflict = hasConflict(p, draft);
                const available = this.enabled(p);
                const matches = !query || normalized([p.group, p.label, p.hint, p.suffix, p.id, p.button,
                    p.type === "info" ? p.value : ""].join(" ")).includes(query);
                element.hidden = (p.mode ?? 0) > this.level || !matches;
                if (p.type === "swt") {
                    if (!window.qBittorrent.BiglyDesktop.forwarding) element.hidden = true;
                    if (available && !element.hidden && !row.unmount)
                        row.unmount = window.qBittorrent.BiglyDesktop.mount(row.editor,
                            { scope: "parameter", section: this.current.id, id: p.id, label: p.label });
                    if ((!available || element.hidden) && row.unmount) {
                        row.unmount();
                        row.unmount = null;
                    }
                }
                if (!element.hidden) ++visible;
                if (conflict) ++conflicts;
                if (draft && !available) ++blocked;
                const disabled = !available || !!draft?.reset;
                if (control) control.disabled = disabled;
                if (row.browse) row.browse.disabled = disabled;
                for (const link of element.querySelectorAll("a")) link.inert = disabled;
                row.reset.hidden = !row.read || (!p.resettable && !draft);
                row.reset.disabled = !available && !draft;
                row.reset.textContent = draft ? tr("Undo", "撤销") : tr("Reset", "重置");
                element.classList.toggle("bb-disabled", !available);
                element.classList.toggle("bb-dirty", !!draft);
                row.reason.textContent = p.reason || (draft?.reset ? tr("Will reset to default", "将恢复默认值")
                    : p.desktop ? tr("Desktop only", "桌面客户端") : "");
                row.conflict.hidden = !conflict;
                if (conflict) row.conflictText.textContent = p.type === "password"
                    ? tr("Password changed in BiglyBT", "BiglyBT 中的密码已更改")
                    : tr("Changed in BiglyBT · ", "BiglyBT 已修改 · ") + readable(p.value);
            }
            for (const group of this.fields.querySelectorAll(".bb-group"))
                group.hidden = !group.querySelector(".bb-param:not([hidden])");
            if (this.empty) this.empty.hidden = !!visible;
            this.markDrafts();
            const count = this.changes?.size || 0;
            const missing = [...(this.changes?.keys() || [])].some(id => !this.rows.has(id));
            this.apply.disabled = this.busy || !count || !!conflicts || !!blocked || missing;
            this.revert.disabled = this.busy || !count;
            if (missing) this.status.textContent = tr("A setting was removed. Revert to continue.", "设置项已移除，请撤销后重试。");
            else if (conflicts) this.status.textContent = tr("Review conflicts", "请处理冲突") + " (" + conflicts + ")";
            else if (blocked) this.status.textContent = tr("Undo or enable disabled edits", "请撤销或启用被禁用的修改项");
            else if (count) this.status.textContent = tr("Unsaved in this section", "本节待应用") + " (" + count + ")";
            else this.status.textContent = tr("Synced with BiglyBT", "已与 BiglyBT 同步");
        }

        revertChanges() {
            for (const id of this.changes.keys()) {
                const row = this.rows.get(id);
                if (row) row.write(row.p.value);
            }
            this.changes.clear();
            this.error.textContent = "";
            this.display();
        }

        async invoke(row) {
            const p = row.p;
            if (this.changes.size) {
                this.error.textContent = tr("Apply or revert this section before running an action.", "请先应用或撤销本节的修改，再执行操作。");
                return;
            }
            if (await ask(p.button || p.label, p.label, null, tr("Run", "执行")))
                this.send("config/action", { id: p.id, confirmed: true });
        }

        save() {
            const changes = [];
            for (const [id, draft] of this.changes) {
                const row = this.rows.get(id);
                if (!draft.reset && !row.control.checkValidity()) {
                    this.filter.value = "";
                    this.mode.value = String(Math.max(this.level, row.p.mode ?? 0));
                    this.display();
                    row.control.reportValidity();
                    return;
                }
                const edit = draft.reset ? { id, reset: true } : { id, value: draft.value };
                if (row.p.type !== "password") edit.old = draft.old;
                changes.push(edit);
            }
            this.send("config/update", { changes: JSON.stringify(changes) });
        }

        async send(route, params) {
            if (this.busy) return;
            this.busy = true;
            this.stop?.abort();
            this.read?.abort();
            this.pending = false;
            this.side.inert = this.fields.inert = true;
            this.refresh.disabled = this.apply.disabled = this.revert.disabled = true;
            this.error.textContent = "";
            delete this.error.dataset.read;
            this.status.textContent = tr("Applying…", "正在应用…");
            try {
                const payload = await api(route, { ...params, section: this.current.id }, true);
                this.changes.clear();
                this.layout = null;
                this.render(payload.parameters);
            }
            catch (error) {
                this.error.textContent = error.message;
                if (error.status === 409) await this.load(true);
            }
            finally {
                this.busy = this.side.inert = this.fields.inert = this.refresh.disabled = false;
                this.display();
            }
        }
    }

    bridge.settings = () => {
        if (instance) instance.dialog.focus();
        else instance = new Editor();
    };
    document.addEventListener("biglybt-forwarding-change", () => {
        if (!instance?.current || instance.current.client) return;
        instance.display();
        if (!instance.busy && !instance.pending) instance.load(true);
    });
})();
