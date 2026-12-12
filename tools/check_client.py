"""Uses the separate qbittorrent-api package, see README."""
from check_primary import ROOT,PASS,PORT
from test_torrents import fixture
import sys
import uuid
import time
from pathlib import Path

sys.path.insert(0,str(Path(".deps/python").resolve()))
import qbittorrentapi

api=qbittorrentapi.Client(host="http://127.0.0.1",port=PORT,username="admin",password=PASS,VERIFY_WEBUI_CERTIFICATE=True)
api.auth_log_in()
print("client",api.app.version,api.app.web_api_version)
assert api.app.web_api_version=="2.16.2"
assert api.sync_maindata(rid=0).full_update
name="client-"+uuid.uuid4().hex+".bin"
tid,data,_=fixture(name,"http://127.0.0.1:1")
try:
    added=api.torrents_add(torrent_files={"file.torrent":data},save_path=str((ROOT/"downloads").resolve()),is_stopped=True)
    print("add",added)
    assert api.torrents_info(torrent_hashes=tid)[0].hash==tid
    assert api.torrents_files(torrent_hash=tid)[0].name==name
    api.torrents_set_download_limit(limit=7168,torrent_hashes=tid)
    assert api.torrents_download_limit(torrent_hashes=tid)[tid]==7168
    assert tid in api.sync_maindata(rid=0).torrents
    api.torrents_stop(torrent_hashes=tid)
finally:
    api.torrents_delete(torrent_hashes=tid,delete_files=False)
    api.auth_log_out()
print("THIRD PARTY PASSED")
