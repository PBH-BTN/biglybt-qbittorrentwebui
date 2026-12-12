"""Secondary APIs use a loopback SMTP sink with a reserved invalid address."""
from check_primary import call, PASS
from socketserver import StreamRequestHandler,TCPServer
from threading import Thread
import json

received=[]
class Mail(StreamRequestHandler):
    def handle(self):
        self.wfile.write(b"220 localhost ESMTP\r\n")
        for line in self.rfile:
            if line.upper().startswith(b"DATA"):
                self.wfile.write(b"354 Write data\r\n")
                for item in self.rfile:
                    if item==b".\r\n":
                        break
                    received.append(item)
            if line.upper().startswith(b"QUIT"):
                self.wfile.write(b"221 bye\r\n")
                return
            self.wfile.write(b"250 OK\r\n")

s={}
def api(*args,**kwargs):
    return call(*args,session=s,**kwargs)
api("auth/login",dict(username="admin",password=PASS),204)
assert api("app/processInfo")["launch_time"]>0
nic=api("app/networkInterfaceList")
assert len(nic)>0 and "127.0.0.1" in api("app/networkInterfaceAddressList",{"iface":""})
assert isinstance(api("log/main"),list) and isinstance(api("log/peers"),list)
before=api("app/cookies")
jar=[dict(domain="localhost",name="test",path="/",value="only-local",expirationDate=0)]
api("app/setCookies",dict(cookies=json.dumps(jar)))
assert api("app/cookies")==jar
api("app/setCookies",dict(cookies=json.dumps(before)))
with TCPServer(("127.0.0.1",0),Mail) as server:
    t=Thread(target=server.handle_request,daemon=True)
    t.start()
    values=dict(mail_notification_smtp=f"127.0.0.1:{server.server_address[1]}",
        mail_notification_sender="plugin@example.invalid",mail_notification_email="test@example.invalid",
        mail_notification_encryption_type="None",mail_notification_auth_enabled=False)
    prefs=api("app/preferences")
    try:
        api("app/setPreferences",{"json":json.dumps(values)})
        api("app/sendTestEmail",{})
        assert b"Test message" in b"".join(received)
    finally:
        api("app/setPreferences",{"json":json.dumps({k:prefs[k] for k in values})})
api("auth/logout",{})
print("APP PASSED")
