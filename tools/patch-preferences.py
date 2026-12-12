"""Adapt qBittorrent 5.3.1's options page after import-webui.py.

The desktop UI and WebUI share settings. Reuse upstream form population,
validation and unit conversions but submit only controls changed since this
dialog was opened. BiglyBT supplies the editable preference names at runtime.
ClientData controls and API key actions remain independent of that list.

Usage: py -3 tools/patch-preferences.py
"""
from pathlib import Path
import json
import re


ROOT = Path(__file__).resolve().parents[1] / "src/main/resources/www/private"
PAGE = ROOT / "views/preferences.html"
CACHE = ROOT / "scripts/cache.js"
STAMP = "// BiglyBT WebUI compatibility"
ADVANCED = {
    "networkInterface", "optionalIPAddressToBind", "confirmTorrentRecheck",
    "recheckTorrentsOnCompletion", "appInstanceName", "refreshInterval",
    "resolvePeerHostNames", "resolvePeerCountries", "confirmRemoveAllTags",
    "confirmRemoveTrackerFromAllTorrents",
}


def replace(text, original, replacement):
    if text.count(original) != 1:
        raise ValueError("Unexpected upstream template around " + repr(original[:60]))
    return text.replace(original, replacement)


def patch_advanced(html):
    """Keep the applicable Advanced rows and the corresponding upstream JS.

    This must run before extracting bindings. In particular, leaving upstream
    validation for a removed control would prevent saving *any* preferences.
    """
    start = html.index('<div id="AdvancedTab"')
    end = html.index('</div>\n\n<div style="text-align: center;', start)
    section = html[start:end]
    rows = re.findall(r'^ +<tr\b.*?</tr>\n', section, re.S | re.M)
    keep = [row for row in rows if any(f'id="{id_}"' in row for id_ in ADVANCED)]
    if len(keep) != len(ADVANCED):
        raise ValueError("Advanced preference controls changed upstream")
    header = section[:section.index(rows[0])]
    footer = section[section.index("            </tbody>"):].split("</fieldset>", 1)[0]
    trimmed = header + "".join(keep) + footer + "</fieldset>\n"
    html = html[:start] + trimmed + html[end:]

    for begin, finish in [
        ("                    // Advanced settings\n", "                }).catch((error) => {"),
        ("            // Update advanced settings\n", "            // Send data to qBT\n"),
    ]:
        start = html.index(begin)
        end = html.index(finish, start)
        lines = [line for line in html[start:end].splitlines()
                 if any(f'getElementById("{id_}")' in line for id_ in ADVANCED)]
        if begin.strip() == "// Advanced settings":
            # Interface options arrive asynchronously. Take the initial state
            # only after they have loaded so a normal save cannot rebind BiglyBT.
            lines += [
                "                    Promise.allSettled([",
                "                        updateNetworkInterfaces(pref.current_network_interface, pref.current_interface_name),",
                "                        updateInterfaceAddresses(pref.current_network_interface, pref.current_interface_address)",
                "                    ]).then(() => {",
                '                        if (button === document.getElementById("biglybtSave"))',
                "                            prepareBiglyBTControls(pref);",
                "                    });",
            ]
        html = html[:start] + begin + "\n".join(lines) + "\n" + html[end:]

    # qBittorrent's libtorrent/platform visibility tests reference Advanced
    # rows that no longer exist. Leave non-Advanced I2P controls in place.
    start = html.index("            const buildInfo =", html.index("        const setup = () => {"))
    end = html.index('            document.getElementById("networkInterface").addEventListener', start)
    html = html[:start] + html[end:]
    removed = set(re.findall(r'\bid="(\w+)"', section)) - set(re.findall(r'\bid="(\w+)"', trimmed))
    dangling = removed & set(re.findall(r'getElementById\("(\w+)"\)', html))
    if dangling:
        raise ValueError(f"Stale references to removed Advanced rows: {dangling}")
    return html


def patch_network(html):
    """Populate local bindings without resetting an existing selection."""
    html = replace(html, '            fetch("api/v2/app/networkInterfaceList", {',
                   '''            const select = document.getElementById("networkInterface");
            return fetch("api/v2/app/networkInterfaceList", {''')
    html = replace(html, '                    if (!Array.isArray(ifaces))',
                   '                    if (!select.isConnected || !Array.isArray(ifaces))')
    html = replace(html, '            fetch(url, {',
                   '''            const select = document.getElementById("optionalIPAddressToBind");
            const generation = ++addressGeneration;
            return fetch(url, {''')
    html = replace(html, '        const updateInterfaceAddresses = (iface, default_addr) => {',
                   '''        let addressGeneration = 0;
        const updateInterfaceAddresses = (iface, default_addr) => {''')
    html = replace(html, '                    if (!addresses)',
                   '                    if (!select.isConnected || generation !== addressGeneration || !Array.isArray(addresses))')
    # BiglyBT accepts one interface or a concrete address. Its bind setting
    # cannot express qBittorrent's IPv4-only and IPv6-only wildcards.
    start = html.index('                    document.getElementById("optionalIPAddressToBind").options.add(new Option("QBT_TR(All IPv4')
    end = html.index('                    for (const item of addresses)', start)
    html = html[:start] + '''                    if (default_addr && !addresses.includes(default_addr))
                        addresses.push(default_addr);
''' + html[end:]
    return html


def bindings(html):
    """Map DOM controls to API keys using the upstream serializer.

    Numeric fields using temporary variables and compound controls need
    explicit bindings. Each option may be affected by more than one input.
    """
    apply = html.split("const applyPreferences = () => {", 1)[1].split("// Send data to qBT", 1)[0]
    keys = {key: [control] for key, control in re.findall(
        r'settings\["(\w+)"\] = [^;\n]*?document\.getElementById\("(\w+)"\)', apply)}
    keys.update({
        "auto_delete_mode": ["deleteTorrentFileAfterCheckbox", "deleteCancelledTorrentFileCheckbox"],
        "scan_dirs": ["watched_folders_tab"],
        "listen_port": ["portValue"],
        "max_connec": ["maxConnectionsCheckbox", "maxConnectionsValue"],
        "max_connec_per_torrent": ["maxConnectionsPerTorrentCheckbox", "maxConnectionsPerTorrentValue"],
        "max_uploads": ["maxUploadsCheckbox", "max_uploads_value"],
        "max_uploads_per_torrent": ["maxUploadsPerTorrentCheckbox", "maxUploadsPerTorrentValue"],
        "up_limit": ["upLimitValue"],
        "dl_limit": ["dlLimitValue"],
        "alt_up_limit": ["altUpLimitValue"],
        "alt_dl_limit": ["altDlLimitValue"],
        "scheduler_enabled": ["limitSchedulingCheckbox"],
        "max_active_downloads": ["maxActiveDlValue"],
        "max_active_uploads": ["maxActiveUpValue"],
        "max_active_torrents": ["maxActiveToValue"],
        "slow_torrent_dl_rate_threshold": ["dlRateThresholdValue"],
        "slow_torrent_ul_rate_threshold": ["ulRateThresholdValue"],
        "slow_torrent_inactive_timer": ["torrentInactiveTimerValue"],
        "max_ratio": ["maxRatioCheckbox", "maxRatioValue"],
        "max_seeding_time": ["maxSeedingTimeCheckbox", "maxSeedingTimeValue"],
        "max_inactive_seeding_time": ["maxInactiveSeedingTimeCheckbox", "maxInactiveSeedingTimeValue"],
        "share_limits_mode": ["shareLimitModeAny", "shareLimitModeAll"],
        "web_ui_address": ["webuiAddressValue"],
        "web_ui_port": ["webuiPortValue"],
        "web_ui_username": ["webui_username_text"],
        "web_ui_password": ["webui_password_text"],
        "use_https": ["use_https_checkbox"],
        "web_ui_https_cert_path": ["ssl_cert_text"],
        "web_ui_https_key_path": ["ssl_key_text"],
        "alternative_webui_enabled": ["use_alt_webui_checkbox"],
        "alternative_webui_path": ["webui_files_location_textarea"],
    })
    client = {key: [control] for key, control in re.findall(
        r'clientData\.(\w+) = document\.getElementById\("(\w+)"\)', apply)}
    client.update({"color_scheme": ["colorSchemeSelect"], "display_density": ["displayDensitySelect"]})
    unknown = set(re.findall(r'settings\["(\w+)"\] = ', apply)) - keys.keys()
    controls = {id_ for ids in (*keys.values(), *client.values()) for id_ in ids}
    missing = controls - set(re.findall(r'\bid="(\w+)"', html))
    if unknown or missing:
        raise ValueError(f"Unbound preferences: {unknown}, missing controls: {missing}")
    return keys, client


def patch_page(html):
    if STAMP in html:
        return html
    html = patch_network(patch_advanced(html))
    keys, client = bindings(html)
    def as_js(mapping):
        return "{\n" + ",\n".join(
            f"            {json.dumps(k)}: {json.dumps(v)}" for k, v in mapping.items()
        ) + "\n        }"

    preamble = r'''
        // BiglyBT WebUI compatibility
        // Use the opening form values rather than the raw preferences as the
        // baseline. The form converts units and can display fallback values.
        const preferenceControls = __CONTROLS__;
        const clientControls = __CLIENT__;
        let openingValues = null;
        let editable = new Set();

        const controlValue = (id) => {
            if (id === "watched_folders_tab")
                return JSON.stringify(getWatchedFolders());
            const element = document.getElementById(id);
            if (!element)
                return undefined;
            return ["radio", "checkbox"].includes(element.type) ? element.checked : element.value;
        };

        const changed = (ids = []) => ids.some((id) => controlValue(id) !== openingValues.get(id));

        const prepareBiglyBTControls = (pref) => {
            editable = new Set(pref.biglybt_editable);
            const available = new Set(Object.values(clientControls).flat());
            for (const key of editable) {
                for (const id of preferenceControls[key] ?? [])
                    available.add(id);
            }
            const note = document.getElementById("biglybtReadOnly");
            note.textContent = pref.locale.startsWith("zh")
                ? "BiglyBT 暂不支持的选项已禁用。"
                : "Options unavailable in BiglyBT are disabled.";

            // Upstream checkbox handlers may enable their dependent controls.
            // Keep unsupported inputs disabled even after the parent is toggled.
            const observer = new MutationObserver((records) => {
                for (const { target } of records) {
                    if (!target.disabled)
                        target.disabled = true;
                }
            });
            for (const element of document.querySelectorAll(".PrefTab input, .PrefTab textarea, .PrefTab select")) {
                if (editable.has("scan_dirs") && element.closest("#watched_folders_tab"))
                    continue;
                if (available.has(element.id) || ["mail_test_button", "WebUIAPIKeyText"].includes(element.id))
                    continue;
                element.disabled = true;
                element.title = note.textContent;
                element.setAttribute("aria-describedby", "biglybtReadOnly");
                observer.observe(element, { attributes: true, attributeFilter: ["disabled"] });
            }
            if (!editable.has("scan_dirs"))
                document.getElementById("watched_folders_tab").inert = true;
            // MooTools replaces Array.from with a helper that ignores both
            // Set iteration and the optional mapper.
            openingValues = new Map([...available].map((id) => [id, controlValue(id)]));
            document.getElementById("biglybtSave").disabled = false;
        };

        const loadPreferences = () => {
            openingValues = null;
            const button = document.getElementById("biglybtSave");
            button.disabled = true;
            Promise.all([
                window.parent.qBittorrent.Cache.preferences.init(),
                window.parent.qBittorrent.ClientData.refresh(Object.keys(clientControls))
            ]).then(([pref]) => {
                    if (button !== document.getElementById("biglybtSave"))
                        return; // The dialog was closed or reopened while loading.
                    if (!Array.isArray(pref?.biglybt_editable))
                        throw new Error("Missing BiglyBT preference metadata");
'''.replace("__CONTROLS__", as_js(keys))
    preamble = preamble.replace("__CLIENT__", as_js(client))
    html = replace(html, '''        const loadPreferences = () => {
            window.parent.qBittorrent.Cache.preferences.init()
                .then((pref) => {
''', preamble)
    html = replace(html, '''<div style="text-align: center; margin-top: 1em;"><input type="button" value="QBT_TR(Save)''',
                   '''<div style="text-align: center; margin-top: 1em;">
    <div id="biglybtReadOnly" style="margin-bottom: .4em;"></div>
    <input id="biglybtSave" disabled type="button" value="QBT_TR(Save)''')
    html = replace(html, '''        const applyPreferences = () => {
            const settings = {};''',
                   '''        const applyPreferences = () => {
            const button = document.getElementById("biglybtSave");
            if (!openingValues || button.disabled)
                return;
            const settings = {};''')
    html = replace(html, '''            // Send data to qBT
            Promise.allSettled([
                window.parent.qBittorrent.ClientData.set(clientData),
                window.parent.qBittorrent.Cache.preferences.set(settings)
            ]).then((results) => {''',
                   '''            for (const key of Object.keys(settings)) {
                if (!editable.has(key) || !changed(preferenceControls[key]))
                    delete settings[key];
            }
            for (const key of Object.keys(clientData)) {
                if (!changed(clientControls[key]))
                    delete clientData[key];
            }
            button.disabled = true;
            const saves = [];
            if (Object.keys(clientData).length)
                saves.push(window.parent.qBittorrent.ClientData.set(clientData));
            if (Object.keys(settings).length)
                saves.push(window.parent.qBittorrent.Cache.preferences.set(settings));
            Promise.allSettled(saves).then((results) => {
                if (button !== document.getElementById("biglybtSave"))
                    return;
                button.disabled = false;''')
    html = replace(html, '''                    // keep window open so user can reattempt saving
                    if (error.name === "ServerError")''',
                   '''                    // Show the rejected request's message and preserve the draft.
                    const error = results.find((result) => result.status === "rejected").reason;
                    if (error?.name === "ServerError")''')
    return html


def patch_cache(js):
    if STAMP in js:
        return js
    # Cache.init already uses cache:no-store. Do not expose a newly entered
    # password to the rest of the application, or merge unrelated settings.
    js = replace(js, '''    class PreferencesCache {
        #m_store = {};''', '''    class PreferencesCache {
        // BiglyBT WebUI compatibility
        #m_store = {};''')
    return replace(js, '''                        if (!Object.hasOwn(data, key))
                            continue;''', '''                        if (!Object.hasOwn(data, key) || key.endsWith("_password"))
                            continue;''')


def patch_client(js):
    if STAMP in js:
        return js
    return replace(js, '        async fetch(keys = []) {', '''        // BiglyBT WebUI compatibility
        // An open browser may have cached values changed by the native settings page.
        async refresh(keys) {
            const fresh = await this.#fetch(keys);
            for (const key of keys) {
                if (Object.hasOwn(fresh, key))
                    this.#cache.set(key, fresh[key]);
                else
                    this.#cache.delete(key);
            }
        }

        async fetch(keys = []) {''')


for file, patch in ((PAGE, patch_page), (CACHE, patch_cache), (ROOT / 'scripts/client-data.js', patch_client)):
    original = file.read_text(encoding="utf-8")
    adapted = patch(original)
    if adapted != original:
        file.write_bytes(adapted.encode("utf-8"))
