"""Read a fresh isolated SWT profile before changing any desktop preference.

Use tools/start-host.ps1 -Name defaults. Only the plugin is reloaded, never
the host. The fixture's reset command is restricted to this profile.
"""
import json
from pathlib import Path
import time

from playwright.sync_api import expect, sync_playwright

from check_navigation import bridge
from test_torrents import Client


ROOT = Path(".verification/defaults").resolve()
PORT = 29838
ORIGIN = f"http://127.0.0.1:{PORT}"


def native(action):
    command, result = ROOT / "cmd", ROOT / "result"
    before = result.stat().st_mtime_ns if result.exists() else -1
    with command.open("x", encoding="utf-8") as stream:
        stream.write(action)
    end = time.monotonic() + 25
    while time.monotonic() < end:
        if not command.exists():
            if action == "reload":
                return  # The next queued PIF read executes once Host.java finishes reloading.
            if result.exists() and result.stat().st_mtime_ns != before:
                value = result.read_text().strip()
                if value:
                    return value
        time.sleep(.04)
    raise AssertionError("No host response for " + action)


def inspect(report, name, maximum, mode, forwarding):
    values = {key: native("get desktop." + key) for key in ("maximum", "mode", "forwarding")}
    client = Client(ROOT, PORT)
    state = bridge(client).call("desktop/status", get=True)
    report[name] = {"pif": values, "status": state}
    print(name, values, state, flush=True)
    assert values == {"maximum": str(maximum), "mode": str(mode), "forwarding": str(forwarding).lower()}
    assert state["available"] and state["signedIn"] and not state["owned"] and not state["busy"]
    assert state["maximum"] == maximum and state["configuredLevel"] == mode
    level = mode if forwarding else 0
    assert state["forwarding"] is forwarding and state["level"] == level
    assert [state[key] for key in ("view", "input", "control")] == [level >= n for n in (1, 2, 3)]
    return client, state


def chinese_dialog(output):
    with sync_playwright() as ctx:
        browser = ctx.chromium.launch(headless=True)
        page = browser.new_page(viewport={"width": 1440, "height": 940})
        page.set_default_timeout(10000)
        try:
            page.goto(ORIGIN + "/")
            page.fill("#username", "admin")
            page.fill("#password", (ROOT / "pass").read_text(encoding="utf-8-sig").strip())
            page.click("#loginButton")
            expect(page.locator("#biglyDesktopTabLink")).to_be_visible()
            page.click("#biglybtMenu")
            expect(page.locator('.bb-menu [data-swt="true"]').filter(has_text="Fixture")).to_be_visible()
            page.locator(".bb-menu [data-client=desktop]").click()
            dialog = page.locator("dialog.bb-access")
            expect(dialog.locator("#biglyAllowForwarding")).to_be_checked()
            expect(dialog.locator("select")).to_have_value("3")
            expect(dialog.locator("option:checked")).to_have_text("完整窗口控制")
            expect(dialog).to_contain_text("本机授权上限为完整窗口控制")
            expect(dialog.locator("#biglyIncludeBackground")).not_to_be_checked()
            page.screenshot(path=output / "defaults-zh.png")
            dialog.locator("select").select_option("1")
            with page.expect_response(lambda r: r.url.endswith("/desktop/configure")) as sent:
                dialog.locator(".bb-primary").click()
            assert sent.value.status == 200 and sent.value.json()["level"] == 1
        except Exception:
            page.screenshot(path=output / "failure.png")
            raise
        finally:
            browser.close()


def main():
    assert ROOT.name == "defaults" and ROOT.parent == Path(".verification").resolve()
    assert (ROOT / "isolated").is_file()
    report = {}
    client, initial = inspect(report, "initial", 3, 3, True)
    language = client.call("app/preferences", get=True)["locale"]
    output = ROOT / "desktop-checks" / str(time.time_ns())
    output.mkdir(parents=True)
    print("Evidence", output, flush=True)
    try:
        assert not initial["background"] and initial["timeout"] == 300
        client.call("app/setPreferences", json=json.dumps({"locale": "zh_CN"}))
        chinese_dialog(output)
        native("reload")
        client, state = inspect(report, "lowered", 3, 1, True)
        api = bridge(client)
        api.call("desktop/acquire", expected=(403,))
        api.call("desktop/configure", revision=state["revision"], forwarding="false")
        native("reload")
        client, state = inspect(report, "disabled", 3, 1, False)
        api = bridge(client)
        api.call("desktop/views", scope="global", get=True, expected=(403,))
        api.call("desktop/configure", revision=state["revision"], forwarding="true")
        api.call("desktop/revoke")
        native("reload")
        client, state = inspect(report, "revoked", 0, 0, True)
        bridge(client).call("desktop/configure", revision=state["revision"], level=3, expected=(403,))
    finally:
        try:
            assert native("desktop-defaults") == "ok"
            client, state = inspect(report, "restored", 3, 3, True)
            client.call("app/setPreferences", json=json.dumps({"locale": language}))
            client.call("auth/logout")
        finally:
            (output / "report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
    print("PASS full control in PIF, API and Chinese WebUI, three plugin reloads and reset")


if __name__ == "__main__":
    main()
