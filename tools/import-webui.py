"""Refresh the vendored UI and route manifest from a pinned qBittorrent checkout."""
import json
import re
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

root = Path(__file__).resolve().parents[1]
repo = Path(sys.argv[1]) if len(sys.argv) > 1 else root / ".upstream/qBittorrent"
if subprocess.check_output(["git", "-C", str(repo), "rev-parse", "HEAD"]).strip() != b"f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0":
    sys.exit("Expected qBittorrent release-5.3.1")
src = repo / "src/webui"
dest = root / "src/main/resources"
web = dest / "www"
web.mkdir(parents=True, exist_ok=True)
for item in ET.parse(src / "www/webui.qrc").iter("file"):
    out = web / item.text
    out.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(src / "www" / item.text, out)

licenses = dest / "META-INF"
licenses.mkdir(exist_ok=True)
shutil.copyfile(repo / "COPYING", licenses / "qBittorrent-COPYING")
for name in ["COPYING.GPLv2", "COPYING.GPLv3", "AUTHORS"]:
    shutil.copyfile(repo / name, licenses / name)
langs = dest / "i18n"
langs.mkdir(exist_ok=True)
locales = []
for ts in sorted((src / "www/translations").glob("webui_*.ts")):
    locale = ts.stem[6:]
    messages = {}
    for ctx in ET.parse(ts).iter("context"):
        for msg in ctx.findall("message"):
            tr = msg.find("translation")
            if tr is None or tr.get("type") or not tr.text:
                continue
            messages[ctx.findtext("name") + "\t" + msg.findtext("source")] = tr.text
    (langs / (locale + ".json")).write_text(json.dumps(messages, ensure_ascii=False, sort_keys=True, indent=1), encoding="utf-8")
    locales.append(locale)
(langs / "locales.txt").write_text("\n".join(locales), encoding="utf-8")

posts = set(re.findall(r'\{\{u"(\w+)"_s, u"(\w+)"_s\}, Http::HEADER_REQUEST_METHOD_POST', (src / "webapplication.h").read_text(encoding="utf-8")))
routes = []
for cpp in sorted((src / "api").glob("*controller.cpp")):
    scope = cpp.name.removesuffix("controller.cpp")
    for action in re.findall(r'^void \w+Controller::(\w+)Action\(', cpp.read_text(encoding="utf-8"), re.M):
        routes.append(scope + "/" + action + ("=POST" if (scope, action) in posts else "=ANY"))
(dest / "routes.properties").write_text("\n".join(sorted(routes)) + "\n", encoding="utf-8")
subprocess.run([sys.executable, str(root / "tools/patch-preferences.py")], check=True)
subprocess.run([sys.executable, str(root / "tools/patch-biglybt.py")], check=True)
subprocess.run([sys.executable, str(root / "tools/patch-branding.py"), str(repo)], check=True)
