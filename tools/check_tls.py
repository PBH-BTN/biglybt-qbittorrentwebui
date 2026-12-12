from check_primary import ROOT, PASS, call, PORT
import http.client,json,ssl,time,urllib.parse

s={}
call("auth/login",dict(username="admin",password=PASS),204,s)
call("app/setPreferences",dict(json=json.dumps(dict(use_https=True,web_ui_https_cert_path=str(ROOT.resolve()/"server.pem"),
     web_ui_https_key_path=str(ROOT.resolve()/"server.key")))),session=s)

def req(name,params=None):
    c=http.client.HTTPSConnection("127.0.0.1",PORT,context=ssl.create_default_context(cafile=str(ROOT/"server.pem")),timeout=10)
    c.request("GET" if params is None else "POST","/api/v2/"+name,urllib.parse.urlencode(params) if params else None,
        {"Cookie":s["cookie"],"Content-Type":"application/x-www-form-urlencoded"})
    r=c.getresponse()
    print("HTTPS",name,r.status)
    assert r.status==200
    assert "Secure" in r.getheader("Set-Cookie")
    return r.read()

assert req("app/version")==b"v5.3.1"
assert json.loads(req("app/preferences"))["use_https"]
req("app/setPreferences",{"json":json.dumps(dict(use_https=False))})
time.sleep(1)
assert call("app/version",session=s)=="v5.3.1"
call("auth/logout",{},session=s)
print("TLS PASSED")
