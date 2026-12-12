"""Install the native BiglyBT controls into a fresh or previously patched qBt UI."""
from pathlib import Path
from shutil import copyfile


TOOLS = Path(__file__).resolve().parent
UI = TOOLS.parent / "src/main/resources/www/private"


def patch(relative, anchor, addition, after=False):
    page = UI / relative
    text = page.read_text(encoding="utf-8")
    if addition in text:
        return
    if text.count(anchor) != 1:
        raise ValueError(f"Unexpected upstream template in {relative}: {anchor!r}")
    replacement = anchor + addition if after else addition + anchor
    page.write_bytes(text.replace(anchor, replacement).encode("utf-8"))


scripts = ("biglybt.js", "biglybt-settings.js", "biglybt-menus.js")
for name in scripts:
    copyfile(TOOLS / "biglybt" / name, UI / "scripts" / name)
copyfile(TOOLS / "biglybt/biglybt.css", UI / "css/biglybt.css")

patch("index.html", "</head>", '    <link rel="stylesheet" href="css/biglybt.css?v=${CACHEID}">\n'
      + "".join('    <script defer src="scripts/' + name + '?v=${CACHEID}"></script>\n' for name in scripts))
for module in ("biglybt-access", "biglybt-desktop", "biglybt-navigation"):
    for folder, extension in (("scripts", "js"), ("css", "css")):
        file = module + "." + extension
        copyfile(TOOLS / "biglybt" / file, UI / folder / file)
    patch("index.html", "</head>", '    <link rel="stylesheet" href="css/' + module + '.css?v=${CACHEID}">\n'
          + '    <script defer src="scripts/' + module + '.js?v=${CACHEID}"></script>\n')
patch("scripts/prop-trackers.js", "            updateData: updateData,",
      "            selectedTrackers: () => torrentTrackersTable.selectedRowsIds().slice(),\n")
# On both upgrades and fresh imports keep qBittorrent's entire menu before the extension.
def append_menu(page, marker, end, entry):
    page = page.replace(entry, "")
    offset = page.index(end, page.index(marker))
    return page[:offset] + entry + page[offset:]


page = (UI / "index.html").read_text(encoding="utf-8")
page = append_menu(page, 'id="aboutLink"', '\n                </ul>',
                   '\n                    <li><a id="biglybtMenu" role="button" tabindex="0" aria-haspopup="menu">BiglyBT</a></li>')
for menu, scope in [("torrentsTableMenu", "download"), ("torrentFilesMenu", "file"), ("torrentPeersMenu", "peer")]:
    marker = f'    <ul id="{menu}" class="contextMenu">'
    page = append_menu(page, marker, '\n    </ul>',
          f'\n        <li class="separator"><a class="arrow-right" href="#biglybt-{scope}" data-bigly-scope="{scope}" aria-haspopup="menu"><img src="images/network-server.svg" alt=""> BiglyBT</a></li>')
(UI / "index.html").write_bytes(page.encode("utf-8"))

# These two tables live in closures. Export only their selected ids, preserving
# qBittorrent's peer keys and expanding selected folders to real file indices.
patch("scripts/prop-peers.js", "            updateData: updateData,",
      "            selectedPeers: () => torrentPeersTable.selectedRowsIds().slice(),\n")
patch("scripts/prop-files.js", "            updateData: updateData,",
      """            selectedFiles: () => {
                const ids = new Set();
                const visit = node => {
                    if (node?.isFolder)
                        node.children.forEach(visit);
                    else if (node && node.fileId >= 0)
                        ids.add(node.fileId);
                };
                torrentFilesTable.selectedRowsIds().forEach(id => visit(torrentFilesTable.getNode(id)));
                return { hash: current_hash, indexes: [...ids] };
            },
""")
