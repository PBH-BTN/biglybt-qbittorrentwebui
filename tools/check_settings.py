"""Requires the temporary local Host.java instance and isolated TLS fixtures."""
from check_primary import ROOT, PASS, call, native
from test_torrents import fixture
from pathlib import Path
from tempfile import TemporaryDirectory
import json
import time
import sys

s={}
def api(*args,**k):
    return call(*args,session=s,**k)
def prefs(**fields):
    api("app/setPreferences",dict(json=json.dumps(fields)))

def wait_for(f, timeout=17):
    end=time.monotonic()+timeout
    while time.monotonic()<end:
        if f():
            return
        time.sleep(.5)
    raise TimeoutError(f)

api("auth/login",dict(username="admin",password=PASS),204)
live=api("app/preferences")
print("Editable keys:",len(live["biglybt_editable"]))
original=api("transfer/speedLimitsMode")
keys=["scan_dirs","auto_delete_mode","torrent_files_backup_dir","torrent_files_backup_enabled",
      "add_stopped_enabled","recheck_completed_torrents","scheduler_enabled","scheduler_days",
      "schedule_from_hour","schedule_to_hour","schedule_from_min","schedule_to_min","pex",
      "file_log_enabled","file_log_path","alternative_webui_enabled","alternative_webui_path"]
assert all(k in live["biglybt_editable"] for k in keys)
assert not live["scan_dirs"]
api("app/setPreferences",dict(json='{"schedule_to_hour":32}'),400)
try:
    prefs(scheduler_enabled=True,schedule_from_hour=0,schedule_to_hour=23,schedule_from_min=0,schedule_to_min=59,scheduler_days=0,
          recheck_completed_torrents=not live["recheck_completed_torrents"],pex=not live["pex"])
    assert api("transfer/speedLimitsMode")=="1"
    updated=api("app/preferences")
    assert updated["pex"]!=live["pex"] and updated["recheck_completed_torrents"]!=live["recheck_completed_torrents"]
    time.sleep(3.7)
    assert native("get gui.pref.scheduler_enabled")=="true"
    native("set gui.pref.scheduler_enabled false")
    assert not api("app/preferences")["scheduler_enabled"]
    with TemporaryDirectory(dir=ROOT) as tmp:
        path=Path(tmp).absolute()
        watch=path/"watch"
        backup=path/"backup"
        watch.mkdir()
        backup.mkdir()
        output=path/"downloads"
        output.mkdir()
        prefs(scan_dirs={str(watch):str(output)},auto_delete_mode=0,
              torrent_files_backup_dir=str(backup),torrent_files_backup_enabled=True,add_stopped_enabled=True,
              file_log_enabled=True,file_log_path=str(path/"logs"))
        name=path.name+"-watch.bin"
        tid,src,_=fixture(name,"http://127.0.0.1:1")
        f=watch/"incoming.torrent"
        time.sleep(2.2)
        f.write_bytes(src)
        try:
            wait_for(lambda: api("torrents/info",{"hashes":tid})!=[])
            wait_for(lambda: any(backup.glob("*.torrent")))
            assert f.exists()
            assert str(output).lower() in api("torrents/info",{"hashes":tid})[0]["content_path"].replace("/","\\").lower()
            print("WATCH AND BACKUP PASSED")
        finally:
            prefs(scan_dirs={},torrent_files_backup_enabled=False)
            api("torrents/delete",dict(hashes=tid,deleteFiles="false"))
        for kind in ("private","public"):
            (path/kind).mkdir()
            (path/kind/"index.html").write_text(kind)
        prefs(alternative_webui_path=str(path),alternative_webui_enabled=True)
        from urllib.request import urlopen,Request
        assert urlopen("http://127.0.0.1:29831/").read()==b"public"
        assert urlopen(Request("http://127.0.0.1:29831/",headers={"Cookie":s["cookie"]})).read()==b"private"
        prefs(alternative_webui_enabled=False)
finally:
    prefs(**{k:live[k] for k in keys})
    api("transfer/setSpeedLimitsMode",{"mode":original})
api("auth/logout",{})
print("SETTINGS PASSED")
