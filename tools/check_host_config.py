"""Exercise the BiglyBT settings extension on the isolated Host.java profile."""
from check_primary import call, ROOT, PASS, native
from urllib.parse import urlencode
import json
import time

PREFIX = "/api/biglybt/v1/"
session = {}

def login():
    session.clear()
    call("auth/login",dict(username="admin",password=PASS),204,session)

def api(route, fields=None, status=200, **kw):
    if fields is not None and route in ("config/parameters","menus/list"):
        route += "?" + urlencode(fields)
        fields = None
    return call(PREFIX+route,fields,status,session,**kw)

def sections():
    return api("config/sections")["sections"]

def fields(section):
    return api("config/parameters",dict(section=section))["parameters"]

def named(section):
    return {p["label"]:p for p in fields(section)}

def update(section, changes, status=200):
    return api("config/update",dict(section=section,changes=json.dumps(changes)),status)

def change(p, value=None, reset=False):
    payload = {"id":p["id"]}
    if p["type"] != "password":
        payload["old"] = p["value"]
    if reset:
        payload["reset"] = True
    else:
        payload["value"] = value
    return payload

def preferences(**values):
    call("app/setPreferences",dict(json=json.dumps(values)),session=session)

def inventory():
    tree=sections()
    ids={s["id"] for s in tree}
    assert len(ids)==len(tree)
    assert all(not s["parent"] or s["parent"] in ids for s in tree)
    assert len([s for s in tree if not s["plugin"]])==36
    assert sum(s.get("client")=="preferences" for s in tree)==1
    summary=[]
    for s in tree:
        if s.get("client")=="preferences": continue
        params=fields(s["id"])
        if s["id"]!="tracker": assert params,s
        assert len({p["id"] for p in params})==len(params)
        for p in params:
            if p["type"]=="password":assert "value" not in p and "fieldId" in p
            if p["type"]=="link":assert p["url"].startswith(("https://","http://"))
        summary.append(dict(section=s["id"],name=s["label"],plugin=s["plugin"],fields=len(params),
                editable=sum(p["type"] not in ("action","link","info","label") and p["enabled"] for p in params),
                actions=sum(p["type"]=="action" and p["enabled"] for p in params)))
    (ROOT/"sections.json").write_text(json.dumps(summary,indent=2,ensure_ascii=False),encoding="utf-8")
    print("Sections",len(tree),"controls",sum(s["fields"] for s in summary))
    return next(s["id"] for s in tree if s["id"].endswith("/qbt.fixture"))

def main():
    for route in ["config/sections","config/parameters","config/update","config/action","menus/list","menus/invoke"]:
        call(PREFIX+route,status=403)
    login()
    for route in ["config/update","config/action","menus/invoke"]:api(route,status=405)
    api("config/sections",{},405)
    api("config/sections",status=401,headers={"Origin":"https://example.org"})
    api("config/parameters",dict(section="not-a-section"),404)
    api("config/bad",status=404)
    api("config/update",dict(section="mode",changes="{}"),400)
    lang=call("app/preferences",session=session)["locale"]
    try:
        preferences(locale="en")
        fixture=inventory()
        assert next(s for s in sections() if s["id"]=="tracker")["client"]=="group"
        assert len([p for p in fields("plugins") if p["type"]=="info" and not p["enabled"] and "url" not in p])==2
        def read():return named(fixture)
        p=read()
        raw=json.dumps(p)
        for hidden in ["no-value-in-json","do-not-export-this","never-execute","Never visible"]:
            assert hidden not in raw
        assert not p["Script"]["enabled"]
        assert p["Advanced only"]["mode"]==2
        assert p["Item count"]["requires"]==[{"id":p["Fixture enabled"]["id"],"value":True}]
        if p["Fixture enabled"]["value"]:
            update(fixture,[change(p["Fixture enabled"],False)])
        p=read()
        update(fixture,[],400)
        update(fixture,[dict(id="fixture.count",old=3,value=2)],403)
        update(fixture,[change(p["Item count"],5)],403)
        update(fixture,[change(p["Fixture enabled"],True),change(p["Item count"],200)],400)
        update(fixture,[change(p["Option number"],"1")],400)
        update(fixture,[change(p["Option number"],8)],400)
        update(fixture,[change(p["Window name"],"x"*26)],400)
        update(fixture,[dict(id=p["Script"]["id"],value="blocked")],403)
        api("config/action",dict(section=fixture,id=p["Unsupported fixture"]["id"],confirmed="true"),403)
        assert not read()["Fixture enabled"]["value"]
        update(fixture,[change(p["Item count"],8),change(p["Fixture enabled"],True),
                change(p["Option number"],2),change(p["Window name"],"from web")])
        assert native("fixture get title")=="from web"
        assert native("fixture get count")=="8"
        p=read()
        native("fixture set from native")
        update(fixture,[change(p["Window name"],"stale")],409)
        assert read()["Window name"]["value"]=="from native"
        update(fixture,[change(p["Fixture password"],"temporary-"+str(time.time_ns()))])
        update(fixture,[change(p["Fixture password"],"conflict")],409)
        p=read()
        assert p["Item count"]["resettable"]
        update(fixture,[change(p["Item count"],reset=True)])
        assert read()["Item count"]["value"]==3
        update(fixture,[change(p["Fixture enabled"],False)])
        native("fixture remove")
        try:
            api("config/parameters",dict(section=fixture),404)
        finally:native("fixture add")
        api("config/parameters",dict(section=fixture),404)
        fixture=next(s["id"] for s in sections() if s["id"].endswith("/qbt.fixture"))
        assert read()["Window name"]["value"]=="from native"
        mode=fields("mode")[0]
        orig=mode["value"]
        try:
            advanced=2 if orig!=2 else 0
            before=len(fields("server"))
            update("mode",[change(mode,advanced)])
            assert api("config/sections")["mode"]==advanced
            assert (len(fields("server"))>before)==(advanced==2)
        finally:update("mode",[change(fields("mode")[0],orig)])
        # A real host transfer setting is also visible via the existing qBittorrent API.
        transfer=next(p for p in fields("transfer") if "global max download speed" in p["label"])
        before=transfer["value"]
        try:
            update("transfer",[change(transfer,127)])
            assert int(call("transfer/downloadLimit",session=session))==127*1024
            call("transfer/setDownloadLimit",dict(limit=108*1024),session=session)
            assert next(p["value"] for p in fields("transfer") if p["id"]==transfer["id"])==108
        finally:
            current=next(p for p in fields("transfer") if p["id"]==transfer["id"])
            update("transfer",[change(current,before)])
        stats=next(p for p in fields("stats") if p["type"]=="action" and p["enabled"])
        api("config/action",dict(section="stats",id=stats["id"]),409)
        api("config/action",dict(section="stats",id=stats["id"],confirmed="true"))
        old=next(p for p in fields("start") if p["label"].lower().startswith("show splash"))
        assert old["desktop"]
        try:
            update("start",[change(old,not old["value"])])
            (ROOT/"cmd").write_text("reload")
            time.sleep(4)
            login()
            after=next(p for p in fields("start") if p["label"]==old["label"])
            assert after["value"]!=old["value"]
        finally:
            current=next(p for p in fields("start") if p["label"]==old["label"])
            update("start",[change(current,old["value"],reset=not old["resettable"])])
        preferences(locale="zh_CN")
        assert next(s for s in sections() if s["id"]=="server")["label"]=="连接"
        print("HOST SETTINGS PASSED")
    finally:
        preferences(locale=lang)
        call("auth/logout",{},session=session)

if __name__=="__main__":main()
