"""Apply BiglyBT login and About branding after importing the pinned WebUI."""
import json
import shutil
import sys
from pathlib import Path

root = Path(__file__).resolve().parents[1]
repo = Path(sys.argv[1]) if len(sys.argv) > 1 else root / ".upstream/qBittorrent"
templates = root / "tools/branding"
resources = root / "src/main/resources"
web = resources / "www"


def read(path):
    return path.read_text(encoding="utf-8")


def write(path, data):
    path.write_bytes(data.encode("utf-8"))


def replace(text, old, new):
    if new in text and old not in text:
        return text
    if text.count(old) != 1:
        raise ValueError(f"Unexpected WebUI template around {old!r}")
    return text.replace(old, new)


# Private requests fall back to public resources, so one copy serves both pages.
icon = root / ".upstream/BiglyBT/assets/linux/biglybt.svg"
dest = web / "public/images/biglybt.svg"
if icon.exists() or not dest.exists():
    shutil.copyfile(icon, dest)
shutil.copyfile(templates / "login.css", web / "public/css/login.css")
shutil.copyfile(templates / "about.css", web / "private/css/about.css")

login = web / "public/index.html"
page = read(repo / "src/webui/www/public/index.html")
page = replace(page, '    <link rel="icon" type="image/png" href="images/qbittorrent32.png">\n', "")
page = page.replace("images/qbittorrent-tray.svg", "images/biglybt.svg")
page = page.replace("QBT_TR(qBittorrent WebUI)QBT_TR[CONTEXT=Login]", "BiglyBT WebUI")
page = page.replace("qBittorrent WebUI", "BiglyBT WebUI")
page = replace(page, '        <h1>BiglyBT WebUI</h1>\n', "")
page = replace(page, 'alt="qBittorrent logo"', 'alt="BiglyBT" width="88" height="92"')
page = replace(page, '<div id="formplace"', '<h1>BiglyBT WebUI</h1>\n        <div id="formplace"')
page = replace(page, '<div id="error_msg">', '<div id="error_msg" role="alert">')
write(login, page)

# Keep other modules' changes in the private page, including menu order.
index = web / "private/index.html"
page = read(index)
page = replace(page, '    <link rel="icon" type="image/png" href="images/qbittorrent32.png" sizes="32x32">\n', "")
page = page.replace('content="qBittorrent"', 'content="BiglyBT"').replace("qBittorrent WebUI", "BiglyBT WebUI")
page = page.replace("images/qbittorrent-tray.svg", "images/biglybt.svg")
page = page.replace("https://wiki.qbittorrent.org/", "https://wiki.biglybt.com/")
page = page.replace("https://www.qbittorrent.org/donate", "https://www.biglybt.com/donation/donate.php")
page = page.replace('id="aboutLink"><img class="MyMenuIcon" src="images/help-about.svg"',
                    'id="aboutLink"><img class="MyMenuIcon" src="images/biglybt.svg"')
page = page.replace("QBT_TR(Exit qBittorrent)QBT_TR[CONTEXT=HttpServer]", "QBT_TR(Exit BiglyBT)QBT_TR[CONTEXT=BiglyWebUI]")
css = '    <link rel="stylesheet" href="css/about.css?v=${CACHEID}">\n'
if css not in page:
    page = replace(page, "</head>", css + "</head>")
write(index, page)

mocha = web / "private/scripts/mocha-init.js"
page = read(mocha)
page = replace(page, 'icon: "images/qbittorrent-tray.svg",\n            title: "QBT_TR(About qBittorrent)QBT_TR[CONTEXT=AboutDialog]"',
               'icon: "images/biglybt.svg",\n            title: "QBT_TR(About BiglyBT)QBT_TR[CONTEXT=BiglyWebUI]"')
page = page.replace("QBT_TR(Are you sure you want to quit qBittorrent?)QBT_TR[CONTEXT=MainWindow]",
                    "QBT_TR(Are you sure you want to quit BiglyBT?)QBT_TR[CONTEXT=BiglyWebUI]")
write(mocha, page)

# app/version deliberately reports the compatibility target. Only buildInfo
# provides the actual BiglyBT version for display in the browser title.
client = web / "private/scripts/client.js"
page = read(client)
page = replace(page, "const qbtVersion = window.qBittorrent.Cache.qbtVersion.get();",
               "const version = window.qBittorrent.Cache.buildInfo.get().biglybt;")
page = replace(page, 'const title = `qBittorrent ${qbtVersion} QBT_TR(WebUI)QBT_TR[CONTEXT=OptionsDialog]${suffix}`;',
               'const title = `BiglyBT${version ? " " + version : ""} WebUI${suffix}`;')
write(client, page)

# WebUI.java supplies credits, licenses and versions from the installed JAR.
source = read(repo / "src/webui/www/private/views/about.html")
about = read(templates / "about.html")
for tab in ("SpecialThanks", "Translators"):
    start = source.index("\n", source.index(f'<div id="about{tab}Content"')) + 1
    block = source[start:source.index("\n</div>", start)]
    about = replace(about, f"    <!-- upstream:{tab} -->", block)
write(web / "private/views/about.html", about)

messages = {
    "About BiglyBT": ("关于 BiglyBT", "關於 BiglyBT"),
    "Exit BiglyBT": ("退出 BiglyBT", "結束 BiglyBT"),
    "Are you sure you want to quit BiglyBT?": ("确定要退出 BiglyBT 吗？", "確定要結束 BiglyBT 嗎？"),
    "BiglyBT is a free, open-source BitTorrent client.": ("BiglyBT 是一款免费开源的 BitTorrent 客户端。", "BiglyBT 是一款免費開源的 BitTorrent 用戶端。"),
    "Website": ("官方网站", "官方網站"),
    "Report a bug": ("报告问题", "回報問題"),
    "Forums": ("论坛", "論壇"),
    "This WebUI is a modified version of the qBittorrent WebUI.": ("本 WebUI 基于 qBittorrent WebUI 修改而来。", "本 WebUI 基於 qBittorrent WebUI 修改而來。"),
    "BiglyBT contributors": ("BiglyBT 贡献者", "BiglyBT 貢獻者"),
    "WebUI port and Web API compatibility": ("WebUI 移植与 Web API 兼容适配", "WebUI 移植與 Web API 相容性調整"),
    "Original WebUI by the qBittorrent project and its contributors.": ("原版 WebUI 由 qBittorrent 项目及其贡献者开发。", "原版 WebUI 由 qBittorrent 專案及其貢獻者開發。"),
    "Upstream authors and credits": ("上游作者与致谢", "上游作者與誌謝"),
    "The BiglyBT core is distributed under GNU GPL v2 or later.": ("BiglyBT 核心采用 GNU GPL v2 或更高版本。", "BiglyBT 核心採用 GNU GPL v2 或更新版本。"),
    "Project license": ("项目许可证", "專案授權條款"),
    "Full text": ("查看全文", "檢視全文"),
    "Upstream source code is licensed under GNU GPL v2 or later. Some assets are licensed under GNU GPL v3 or later.": ("上游源码采用 GNU GPL v2 或更高版本，部分资源采用 GNU GPL v3 或更高版本。", "上游原始碼採用 GNU GPL v2 或更新版本，部分資源採用 GNU GPL v3 或更新版本。"),
    "Upstream license notice and OpenSSL exception": ("上游许可声明与 OpenSSL 例外条款", "上游授權聲明與 OpenSSL 例外條款"),
    "Thank you to the BiglyBT and qBittorrent communities.": ("感谢 BiglyBT 与 qBittorrent 社区的支持。", "感謝 BiglyBT 與 qBittorrent 社群的支持。"),
    "Help translate BiglyBT": ("参与翻译 BiglyBT", "參與翻譯 BiglyBT"),
    "Platform": ("平台", "平台"),
    "Web server": ("Web 服务器", "網頁伺服器"),
    "Email": ("电子邮件", "電子郵件"),
    "Web interface": ("网页界面", "網頁介面"),
    "Desktop forwarding": ("桌面转发", "桌面轉送"),
}
for locale in ("zh_CN", "zh_HK", "zh_TW"):
    path = resources / "i18n" / f"{locale}.json"
    catalog = json.loads(read(path))
    for english, translations in messages.items():
        catalog["BiglyWebUI\t" + english] = translations[0 if locale == "zh_CN" else 1]
    write(path, json.dumps(catalog, ensure_ascii=False, sort_keys=True, indent=1))
