import io
import pathlib
import ssl
import sys
from wsgiref.simple_server import make_server
from wsgidav.wsgidav_app import WsgiDAVApp

root = pathlib.Path(sys.argv[1]).resolve()
(root / "data" / "Brisa").mkdir(parents=True)
server_app = WsgiDAVApp({
    "provider_mapping": {"/": str(root / "data")},
    "simple_dc": {
        "user_mapping": {"*": {"demo": {"password": (root / "password").read_text().strip()}}}
    },
    "http_authenticator": {"accept_basic": True, "accept_digest": False, "default_to_digest": False},
    "verbose": 1,
})

def app(env, start):
    env["wsgi.url_scheme"] = "https"
    # El transporte de prueba de wsgiref exige limitar el flujo a Content-Length.
    size = int(env.get("CONTENT_LENGTH") or "0")
    if size > 1_000_000:
        start("413 Request Entity Too Large", [])
        return [b""]
    env["wsgi.input"] = io.BytesIO(env["wsgi.input"].read(size))
    return server_app(env, start)

with make_server("127.0.0.1", 0, app) as s:
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(str(root / "tls.pem"), str(root / "tls.key"))
    s.socket = ctx.wrap_socket(s.socket, server_side=True)
    (root / "port").write_text(str(s.server_port))
    s.serve_forever()
