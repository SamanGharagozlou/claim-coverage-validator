"""Check a freshly started default Compose service using only synthetic inputs."""

import time
from http.client import HTTPConnection, HTTPException

from cases import DEVELOPMENT
from run import evaluate, post


def wait_for_viewer(port):
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        connection = HTTPConnection("127.0.0.1", port, timeout=3)
        try:
            connection.request("GET", "/review.html")
            response = connection.getresponse()
            if response.status == 200 and b"Claim Coverage Validator" in response.read():
                return
        except (OSError, HTTPException):
            pass
        finally:
            connection.close()
        time.sleep(0.5)
    raise SystemExit("Viewer unavailable. Check docker compose logs validator.")


def main():
    port = 8080
    wait_for_viewer(port)
    print("Viewer available on loopback")
    post(port, "claims", {"text": "a" * 65537}, 413)
    print("Oversized document rejected (413)")
    cases = [case for pair in DEVELOPMENT for case in pair.variants()]
    return 0 if evaluate(port, cases) else 1


if __name__ == "__main__":
    raise SystemExit(main())
