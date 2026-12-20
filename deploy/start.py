"""Cloud preview entrypoint. Use the same WireMock fixtures and Java app as Compose."""
import json
import os
import shutil
import signal
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from urllib.parse import unquote, urlsplit
from socket import create_connection


def database_environment():
    env = os.environ.copy()
    if "DATABASE_URL" not in env:
        return env
    parsed = urlsplit(env["DATABASE_URL"])
    if parsed.scheme not in ("postgres", "postgresql") or not parsed.hostname:
        raise ValueError("DATABASE_URL must be a PostgreSQL connection URL")
    port = parsed.port or 5432
    host = f"[{parsed.hostname}]" if ":" in parsed.hostname else parsed.hostname
    env.update(DB_URL=f"jdbc:postgresql://{host}:{port}{parsed.path}" +
               (f"?{parsed.query}" if parsed.query else ""),
               DB_USER=unquote(parsed.username or ""), DB_PASSWORD=unquote(parsed.password or ""))
    return env


def prepare_fixtures(root):
    mappings = root / "mappings"
    bodies = root / "__files"
    mappings.mkdir()
    bodies.mkdir()
    for source in ("sales", "service", "registry"):
        fixture = Path("/app/fixtures") / source
        shutil.copytree(fixture / "__files", bodies / source)
        for path in (fixture / "mappings").glob("*.json"):
            mapping = json.loads(path.read_text())
            response = mapping.get("response", {})
            if "bodyFileName" in response:
                response["bodyFileName"] = f"{source}/{response['bodyFileName']}"
            # Preserve deliberate timeouts with the cloud-specific 4 s deadline.
            if response.get("fixedDelayMilliseconds", 0) >= 1500:
                response["fixedDelayMilliseconds"] = 7000
            (mappings / f"{source}-{path.name}").write_text(json.dumps(mapping))


def main():
    env = database_environment()
    with tempfile.TemporaryDirectory(prefix="udv-mocks-") as directory:
        prepare_fixtures(Path(directory))
        mock = subprocess.Popen(
            ["java", "-Xmx96m", "-XX:ActiveProcessorCount=2", "-jar", "/app/wiremock.jar",
             "--port", "8081", "--bind-address", "127.0.0.1", "--root-dir", directory,
             "--disable-request-logging", "--async-response-enabled", "true"])
        app = None

        def stop(_signum, _frame):
            if app is not None and app.poll() is None:
                app.terminate()
            if mock.poll() is None:
                mock.terminate()

        signal.signal(signal.SIGTERM, stop)
        signal.signal(signal.SIGINT, stop)
        try:
            # Free cloud instances have very little CPU during cold startup.
            deadline = time.monotonic() + 120
            while time.monotonic() < deadline:
                if mock.poll() is not None:
                    raise RuntimeError("WireMock stopped during startup")
                try:
                    with create_connection(("127.0.0.1", 8081), timeout=0.5):
                        break
                except OSError:
                    time.sleep(0.25)
            else:
                raise RuntimeError("WireMock was not ready")
            env.update(SALES_BASE_URL="http://127.0.0.1:8081",
                       SERVICE_BASE_URL="http://127.0.0.1:8081",
                       REGISTRY_BASE_URL="http://127.0.0.1:8081",
                       UPSTREAM_REQUEST_TIMEOUT="4000ms", UPSTREAM_CONNECT_TIMEOUT="1500ms")
            app = subprocess.Popen(
                ["java", "-Xmx232m", "-XX:ActiveProcessorCount=2", "-jar", "/app/app.jar"], env=env)
            while app.poll() is None and mock.poll() is None:
                time.sleep(0.5)
            if mock.poll() is not None and app.poll() is None:
                app.terminate()
                raise RuntimeError("WireMock stopped unexpectedly")
            return app.wait()
        finally:
            stop(None, None)
            for process in (app, mock):
                if process is not None:
                    try:
                        process.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait()


if __name__ == "__main__":
    sys.exit(main())
