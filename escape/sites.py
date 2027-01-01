"""Stands in for a blocked and an allowed website, and for one that never answers. Chrome on the emulator is told to
find all three names here, so no real site is ever opened and nobody signs in anywhere."""

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import ssl
import subprocess
import threading
import time

BLOCKED_HOST = "www.instagram.com"
ALLOWED_HOST = "www.example.org"
STALLED_HOST = "www.example.com"
PORT = 8443
# The same moving fills as the target apps draw, so the probe tells the sites apart the same way.
PAGE = """<!doctype html><meta name="viewport" content="width=device-width"><title>Escape</title>
<body style="margin:0;height:100vh;touch-action:none"><script>
const fill = location.hostname === "%s" ? [255, 0, 255] : [0, 255, 0];
document.title = location.hostname;  // Chrome's tab switcher names a tab by it.
const tell = event => fetch("/" + event, {method: "POST", keepalive: true});
setInterval(() => {
  const phase = Math.floor(performance.now() / 100) %% 12 * 4;
  document.body.style.background = `rgb(${fill.map(channel => Math.max(channel, phase))})`;
}, 50);
addEventListener("touchstart", () => tell("touch"));
addEventListener("visibilitychange", () => tell(document.hidden ? "stop" : "resume"));
tell("resume");
</script>""" % BLOCKED_HOST
# Long enough to scroll Chrome's address bar away, which makes the page's window higher.
LONG_PAGE = PAGE.replace("100vh;touch-action:none", "500vh").replace("</script>", """
let least = innerHeight, high = false;
setInterval(() => {
  least = Math.min(least, innerHeight);
  if (high !== innerHeight > least + 20) tell((high = !high) ? "high" : "low");
}, 50);
</script>""")


class Sites:
    """The server, and a log of loads and touches on the device's clock, in the target apps' format."""

    def __init__(self, folder, blocked, allowed):
        self.lines, self.offset = [], 0
        apps = {BLOCKED_HOST: blocked, ALLOWED_HOST: allowed}
        log = self.lines

        class Handler(BaseHTTPRequestHandler):
            def answer(self, status, body=b""):
                self.send_response(status)
                self.send_header("Content-Type", "text/html")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_GET(self):
                if self.headers["Host"].split(":")[0] == STALLED_HOST:
                    log.append(("stalled", self.path[1:], time.monotonic()))
                    time.sleep(120)  # Longer than any try. Then the connection closes without an answer.
                    return
                page = {"/": PAGE, "/long": LONG_PAGE}.get(self.path)
                self.answer(200, page.encode()) if page else self.answer(404)

            def do_POST(self):
                log.append((apps[self.headers["Host"].split(":")[0]], self.path[1:], time.monotonic()))
                self.answer(200)

            def log_message(self, *args):
                pass

        key = folder / "escape-site.pem"
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2",
                        "-subj", "/CN=escape", "-keyout", key, "-out", key], check=True, capture_output=True)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(key)
        key.unlink()
        server = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
        # Each connection greets in its own thread. Chrome opens some that say nothing, and the others would wait for them.
        server.socket = context.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
        self.address = server.server_address
        threading.Thread(target=server.serve_forever, daemon=True).start()

    def log(self):
        """Everything since the last call. Device time is the host's plus offset."""
        lines, self.lines[:] = list(self.lines), []
        return "\n".join(f"{app} {event} {round(at * 1000 + self.offset)}" for app, event, at in lines)
