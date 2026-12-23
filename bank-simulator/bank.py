"""A pretend bank for tests and local demos. Standard library only.

The destination chooses the behaviour:
  refused-*     explicit refusal
  lost-reply-*  pays, but drops the connection the first time it is asked
  unstable-*    answers 503 twice before working
  anything else pays
"""
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

lock = threading.Lock()
replies = {}   # idempotency key -> final reply
calls = {}     # idempotency key -> times asked
executed = {}  # idempotency key -> times money really left


class Bank(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_POST(self):
        key = self.headers["Idempotency-Key"]
        payment = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        destination = payment["destination"]
        with lock:
            calls[key] = calls.get(key, 0) + 1
            first_call = calls[key] == 1
            if destination.startswith("unstable-") and calls[key] <= 2:
                return self.reply(503, {"error": "try later"})
            if key not in replies:
                if destination.startswith("refused-"):
                    replies[key] = {"status": "REFUSED", "reason": "account closed"}
                else:
                    executed[key] = executed.get(key, 0) + 1
                    replies[key] = {"status": "PAID"}
        if destination.startswith("lost-reply-") and first_call:
            self.close_connection = True
            return
        self.reply(200, replies[key])

    def do_GET(self):
        with lock:
            self.reply(200, executed if self.path == "/executed" else {"status": "UP"})

    def reply(self, code, body):
        data = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    print("bank simulator ready", flush=True)
    ThreadingHTTPServer(("", 8000), Bank).serve_forever()
