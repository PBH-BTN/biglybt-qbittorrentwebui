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
patch("index.html", '''                    <li>
                        <a class="returnFalse">QBT_TR(Help)''',
      '''                    <li><a id="biglybtMenu" role="button" tabindex="0" aria-haspopup="menu">BiglyBT</a></li>
''')
for menu, scope in [("torrentsTableMenu", "download"), ("torrentFilesMenu", "file"), ("torrentPeersMenu", "peer")]:
    page = (UI / "index.html").read_text(encoding="utf-8")
    marker = f'    <ul id="{menu}" class="contextMenu">'
    # Keep the entry within reach on short screens, before qBt's first separator.
    first_group = page[page.index(marker):].split('        <li class="separator"', 1)[0]
    patch("index.html", first_group,
          f'''        <li class="separator"><a class="arrow-right" href="#biglybt-{scope}" data-bigly-scope="{scope}" aria-haspopup="menu"><img src="images/network-server.svg" alt=""> BiglyBT</a></li>
''', after=True)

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
