"use strict";

window.qBittorrent.BiglyDesktopSettings = (() => {
    const { tr, el, button, field, api, modal, notice } = window.qBittorrent.BiglyBT;
    let active;
    function open() {
        if (active?.open) return active.focus();
        const { dialog, body, footer } = modal(tr("Desktop access and rendering", "窗口控制与渲染设置"), "bb-access");
        active = dialog;
        const modes = [tr("Disabled", "关闭"), tr("View only", "只读视图"),
            tr("Interactive views", "交互式视图"), tr("Full window control", "完整窗口控制")];
        const status = el("strong");
        const owner = el("span");
        const prompt = el("p");
        const error = el("div", "bb-error");
        error.setAttribute("role", "alert");
        const forwarding = field("checkbox");
        forwarding.id = "biglyAllowForwarding";
        forwarding.checked = true;
        forwarding.disabled = true;
        const mode = el("select");
        const timeout = field("number");
        timeout.min = 30;
        timeout.max = 3600;
        timeout.required = true;
        const background = field("checkbox");
        background.id = "biglyIncludeBackground";
        const row = (title, control) => el("label", "bb-access-row", title, control);
        const apply = button(tr("Apply", "应用"), () => save(false), "bb-primary");
        const revoke = button(tr("Revoke access", "撤销控制授权"), () => save(true));
        let dirty = false, busy = false, current, loading = false;
        const options = el("div", "bb-access-options", prompt,
            row(tr("Access mode", "访问模式"), mode),
            row(tr("Idle timeout (seconds)", "空闲超时（秒）"), timeout),
            el("label", "bb-line", background, tr("Include background when forwarding SWT", "转发 SWT 时包含背景")),
            el("small", "", tr("Leave unchecked to transmit transparent WebP images.", "不勾选时传递透明背景的 WebP 图片。")));
        const off = el("small", "", tr("Turning this off ends control sessions and hides SWT views. Access settings are kept.",
            "关闭后将结束控制会话并隐藏 SWT 视图，保留原访问设置。"));
        const visibility = () => {
            options.hidden = !forwarding.checked;
            off.hidden = forwarding.checked;
        };
        forwarding.addEventListener("change", visibility);
        body.append(status, el("label", "bb-line", forwarding, tr("Allow SWT forwarding", "允许 SWT 转发")), off, options,
            el("div", "bb-access-row", owner, revoke), error);
        footer.append(button(tr("Reload", "重新读取"), () => { dirty = false; current = null; refresh(); }),
            button(tr("Close", "关闭"), () => dialog.close()), apply);
        body.addEventListener("input", () => { dirty = true; });
        function render(state) {
            status.textContent = !state.signedIn ? tr("Password login required", "需要使用密码登录")
                : state.forwarding === false ? tr("SWT forwarding is off", "SWT 转发已关闭")
                : !state.available ? tr("No SWT interface attached", "尚未连接 SWT 图形界面")
                : tr("SWT connected", "SWT 已连接");
            owner.textContent = state.controller
                ? (state.owned ? tr("This session", "本会话") : tr("Controlling session", "控制会话")) + " · " + state.controller
                : tr("No active controller", "当前无控制会话");
            revoke.disabled = busy || !state.signedIn || !state.maximum;
            const changed = !current || state.revision !== current.revision || state.forwarding !== current.forwarding;
            if (dirty && changed) {
                error.textContent = tr("Settings have changed. Reload before saving.", "设置已在另一端修改，请重新读取后再保存。");
                apply.disabled = true;
                return;
            }
            if (!dirty && changed) {
                forwarding.checked = state.forwarding !== false;
                visibility();
                mode.replaceChildren();
                const level = state.configuredLevel ?? state.level;
                modes.forEach((name, i) => mode.add(new Option(name, i, false, i === level)));
                for (const option of mode.options) option.disabled = Number(option.value) > state.maximum;
                timeout.value = state.timeout;
                background.checked = state.background;
                prompt.textContent = tr("Local limit: ", "本机授权上限为") + modes[state.maximum]
                    + tr(". Change this in the BiglyBT plugin settings.", "。如需提高权限，请在 BiglyBT 插件设置中调整。");
            }
            current = state;
            for (const input of [forwarding, mode, timeout, background, apply]) input.disabled = !state.signedIn || busy;
            error.textContent = "";
        }
        async function refresh() {
            if (busy || loading || document.hidden) return;
            loading = true;
            try {
                const state = await api("desktop/status");
                if (!busy && dialog.open && (!current || current.revision <= state.revision)) render(state);
            }
            catch (e) { error.textContent = e.message; }
            finally { loading = false; }
        }
        async function save(remove) {
            if (busy || !current || (!remove && forwarding.checked && !timeout.reportValidity())) return;
            if (remove && !confirm(tr("Disable desktop access for all sessions until reauthorized locally?",
                "撤销所有会话的窗口权限？恢复访问需要在本机重新授权。"))) return;
            busy = true;
            apply.disabled = revoke.disabled = true;
            body.inert = true;
            try {
                const params = { revision: current.revision, forwarding: forwarding.checked };
                if (forwarding.checked)
                    Object.assign(params, { level: mode.value, timeout: timeout.value, background: background.checked });
                const state = await api(remove ? "desktop/revoke" : "desktop/configure",
                    remove ? {} : params, true);
                dirty = false;
                current = null;
                busy = false;
                render(state);
                document.dispatchEvent(new CustomEvent("biglybt-desktop-change", { detail: state }));
                notice(tr("Desktop settings updated", "窗口设置已同步"));
            }
            catch (e) { error.textContent = e.message; apply.disabled = false; }
            finally { busy = false; body.inert = false; }
        }
        dialog.showModal();
        apply.disabled = revoke.disabled = true;
        off.hidden = options.hidden = true;
        refresh();
        const timer = setInterval(refresh, 2000);
        dialog.addEventListener("close", () => { clearInterval(timer); active = null; }, { once: true });
    }
    return { open };
})();
