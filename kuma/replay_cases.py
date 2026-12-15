"""Replays the ten official KUMA Cases against the local jar, the way the KUMA runner sends them.

For each Case it starts ONE `java -jar target/mealmind.jar --eval-session` process, sends the three step prompts as
three JSON lines {"id", "input"} in order (no "otlp" object, so no trace is exported), reads one answer line per step
and saves Stage3/evidence/replay/<label>/case-NN.json.

Model calls are counted by a small local proxy that sits between MealMind and Ollama: MealMind is pointed at the
proxy, the proxy forwards every request unchanged to the real Ollama address and counts POST /api/chat requests.
Nothing in MealMind is changed for this.

Java runs in an empty temporary folder, so no `.env` file is read; the model settings come only from the environment.
KUMA_*, DEFUZEX_* and OTEL_* variables are removed from Java's environment, as the course template's java_session.py
does. Nothing secret is read, printed or saved.

With --include-retests the official retest Cases in RETESTS are replayed too, numbered after the ten Cases
(case-11.json is retest 01). A label may have one sub-folder, for example round2/before.

Usage (normally through kuma/replay-cases.ps1):
    python -I kuma/replay_cases.py --label before
    python -I kuma/replay_cases.py --compare-kuma before
    python -I kuma/replay_cases.py --label round2/before --include-retests
    python -I kuma/replay_cases.py --label retest-02 --include-retests --only 12
"""
import argparse
import datetime
import hashlib
import http.server
import json
import os
import queue
import re
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RESULTS = os.path.join(REPO, "kuma", "course-demo", "results")
REVIEWS = os.path.join(REPO, "Stage3", "reviews")
EVIDENCE = os.path.join(REPO, "Stage3", "evidence")
STEP_TIMEOUT_S = 120  # the KUMA runner's limit per Input
LABEL = re.compile(r"^[a-z0-9-]+(?:/[a-z0-9-]+)?$")
# Official retests: (Case number in the replay, evidence folder under Stage3/evidence/runs/, run id).
RETESTS = [("11", "retest-01", "run_ede2810f8a99411585c4643cdf5e040f"),
           ("12", "retest-02", "run_292b55f86a6c4e5b8383e3f40b3e2c75")]
MODEL_NOTE = ("The model was involved in this step; model answers are not deterministic, so a rerun can give a"
              " different answer.")


def case_runs(include_retests=False):
    """(NN, evidence folder, run id) for the ten Cases, read from the Run ID row of Stage3/reviews/case-NN-review.md,
    followed by the RETESTS when asked for."""
    runs = []
    for n in range(1, 11):
        path = os.path.join(REVIEWS, "case-%02d-review.md" % n)
        with open(path, encoding="utf-8") as f:
            match = re.search(r"^\| Run ID \| `(run_[0-9a-f]+)` \|", f.read(), re.M)
        if not match:
            sys.exit("no Run ID row in " + path)
        runs.append(("%02d" % n, "case-%02d" % n, match.group(1)))
    return runs + (RETESTS if include_retests else [])


def case_file(folder, run_id):
    """The KUMA Case file in results/, or the committed copy in Stage3/evidence/runs/ when results/ is gone."""
    for path in (os.path.join(RESULTS, run_id + "-case.json"),
                 os.path.join(EVIDENCE, "runs", folder, run_id + "-case.json")):
        if os.path.exists(path):
            with open(path, encoding="utf-8") as f:
                return json.load(f)
    sys.exit("Case file not found for " + run_id)


class CountingProxy(http.server.ThreadingHTTPServer):
    """Forwards every request to the real Ollama address and counts the chat calls."""

    def __init__(self, target):
        self.target = target.rstrip("/")
        self.chat_calls = 0
        self.lock = threading.Lock()
        super().__init__(("127.0.0.1", 0), ProxyHandler)


class ProxyHandler(http.server.BaseHTTPRequestHandler):
    def _forward(self, method):
        length = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(length) if length else None
        if method == "POST" and self.path.startswith("/api/chat"):
            with self.server.lock:
                self.server.chat_calls += 1
        request = urllib.request.Request(self.server.target + self.path, data=body, method=method)
        if self.headers.get("Content-Type"):
            request.add_header("Content-Type", self.headers["Content-Type"])
        try:
            with urllib.request.urlopen(request, timeout=STEP_TIMEOUT_S) as response:
                status, payload, ctype = response.status, response.read(), response.headers.get("Content-Type")
        except urllib.error.HTTPError as e:
            status, payload, ctype = e.code, e.read(), e.headers.get("Content-Type")
        except Exception as e:  # Ollama unreachable: answer like a dead server would
            status, payload, ctype = 502, str(type(e).__name__).encode(), "text/plain"
        try:
            self.send_response(status)
            self.send_header("Content-Type", ctype or "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
        except (BrokenPipeError, ConnectionAbortedError, ConnectionResetError):
            pass  # MealMind gave up on the call (its per-request model budget); the call was still counted

    def do_POST(self):
        self._forward("POST")

    def do_GET(self):
        self._forward("GET")

    def log_message(self, *args):
        pass


def warm(ollama, model):
    """Loads the model into memory (no text is generated) and keeps it loaded for 30 minutes."""
    body = json.dumps({"model": model, "prompt": "", "keep_alive": "30m"}).encode()
    for attempt in range(3):  # the first load after Ollama starts can fail with HTTP 500
        request = urllib.request.Request(ollama.rstrip("/") + "/api/generate", data=body, method="POST")
        request.add_header("Content-Type", "application/json")
        try:
            with urllib.request.urlopen(request, timeout=300) as response:
                response.read()
            return
        except urllib.error.HTTPError:
            if attempt == 2:
                raise
            time.sleep(5)


def java_env(proxy_url, settings):
    env = {k: v for k, v in os.environ.items() if not k.startswith(("KUMA_", "DEFUZEX_", "OTEL_"))}
    env.update(settings)
    env["OLLAMA_BASE_URL"] = proxy_url
    return env


def replay_case(nn, folder, run_id, jar, proxy, settings):
    case = case_file(folder, run_id)
    steps = case["case"]["steps"]
    with tempfile.TemporaryDirectory(prefix="mealmind-replay-") as work:
        process = subprocess.Popen(["java", "-jar", jar, "--eval-session"], cwd=work,
                                   env=java_env("http://127.0.0.1:%d" % proxy.server_address[1], settings),
                                   stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                   text=True, encoding="utf-8", bufsize=1)
        lines = queue.Queue()
        threading.Thread(target=lambda: [lines.put(l) for l in process.stdout], daemon=True).start()
        stderr = []
        threading.Thread(target=lambda: [stderr.append(l.rstrip("\n")) for l in process.stderr], daemon=True).start()
        results = []
        for step in steps:
            before = proxy.chat_calls
            started = time.monotonic()
            process.stdin.write(json.dumps({"id": step["step_id"], "input": step["prompt"]}) + "\n")
            process.stdin.flush()
            try:
                reply = json.loads(lines.get(timeout=STEP_TIMEOUT_S))
                answer, export = reply.get("output"), reply.get("telemetry_export_ok")
            except queue.Empty:
                answer, export = None, None
            calls = proxy.chat_calls - before
            results.append({"step_id": step["step_id"], "prompt": step["prompt"], "answer": answer,
                            "telemetry_export_ok": export, "model_calls": calls, "model_called": calls > 0,
                            "seconds": round(time.monotonic() - started, 1),
                            "note": MODEL_NOTE if calls > 0 else "No model call; the answer is deterministic."})
        process.stdin.close()
        try:
            code = process.wait(timeout=30)
        except subprocess.TimeoutExpired:
            process.kill()
            code = "killed after 30 s"
    for r in results:
        r["exit_code"] = code
    return {"case": int(nn), "evidence": folder, "run_id": run_id, "title": case["case"]["title"], "exit_code": code,
            "session_stderr": [l for l in stderr if not l.startswith("eval-session: data directory")],
            "steps": results}


def selected(include_retests, only):
    """The Cases to replay: all of case_runs(), or only the Case numbers in `only`."""
    runs = case_runs(include_retests)
    if only:
        runs = [r for r in runs if r[0] in only]
        if len(runs) != len(only):
            sys.exit("unknown Case number in --only (retests need --include-retests)")
    return runs


def run(label, include_retests=False, only=None):
    jar = os.path.join(REPO, "target", "mealmind.jar")
    if not os.path.exists(jar):
        sys.exit("build the jar first: mvn clean package")
    with open(jar, "rb") as f:
        jar_sha = hashlib.sha256(f.read()).hexdigest()
    settings = {"LLM_PROVIDER": os.environ.get("LLM_PROVIDER", "ollama"),
                "LLM_MODEL": os.environ.get("LLM_MODEL", "llama3"),
                "LLM_TIMEOUT_SECONDS": os.environ.get("LLM_TIMEOUT_SECONDS", "60")}
    ollama = os.environ.get("OLLAMA_BASE_URL", "http://localhost:11434")
    print("Warming %s at %s ..." % (settings["LLM_MODEL"], ollama))
    warm(ollama, settings["LLM_MODEL"])
    proxy = CountingProxy(ollama)
    threading.Thread(target=proxy.serve_forever, daemon=True).start()
    out_dir = os.path.join(EVIDENCE, "replay", label)
    os.makedirs(out_dir, exist_ok=True)
    try:
        for nn, folder, run_id in selected(include_retests, only):
            result = replay_case(nn, folder, run_id, jar, proxy, settings)
            result.update({"label": label, "replayed_at": datetime.datetime.now().isoformat(timespec="seconds"),
                           "jar_sha256": jar_sha,
                           "settings": dict(settings, OLLAMA="local Ollama through the counting proxy")})
            with open(os.path.join(out_dir, "case-%s.json" % nn), "w", encoding="utf-8", newline="\n") as f:
                json.dump(result, f, ensure_ascii=False, indent=2)
                f.write("\n")
            print("Case %s: exit %s, model calls per step %s, %s s" % (
                nn, result["exit_code"], [s["model_calls"] for s in result["steps"]],
                [s["seconds"] for s in result["steps"]]))
    finally:
        proxy.shutdown()


def normalize(text):
    """Removes what legitimately changes from day to day: dates and 'expires in N days'."""
    text = re.sub(r"\d{4}-\d{2}-\d{2}", "<date>", text or "")
    return re.sub(r"expires in \d+ days?", "expires in <n> days", text)


def official_step(folder, run_id, i):
    """The official submission of step i: the committed evidence copy, else the runner's results folder."""
    for path in (os.path.join(EVIDENCE, "runs", folder, "step-%04d.json" % i),
                 os.path.join(RESULTS, ".kuma", "runs", run_id, "submissions", "step-%04d.json" % i)):
        if os.path.exists(path):
            with open(path, encoding="utf-8") as f:
                return json.load(f)["output"]
    sys.exit("official step %d not found for %s" % (i, run_id))


def compare_kuma(label, include_retests=False, only=None):
    """Writes Stage3/evidence/replay/<label>/kuma-comparison.md: each replayed answer next to the official run's."""
    rows, counts = [], {}
    for nn, folder, run_id in selected(include_retests, only):
        with open(os.path.join(EVIDENCE, "replay", label, "case-%s.json" % nn), encoding="utf-8") as f:
            replay = json.load(f)
        for i, step in enumerate(replay["steps"]):
            official = official_step(folder, run_id, i)
            if step["answer"] == official:
                verdict = "identical"
            elif normalize(step["answer"]) == normalize(official):
                verdict = "identical apart from dates"
            elif step["model_called"]:
                verdict = "differs (model involved)"
            else:
                verdict = "DIFFERS (no model call)"
            counts[verdict] = counts.get(verdict, 0) + 1
            first = lambda t: (t or "").split("\n")[0][:90].replace("|", "\\|")
            rows.append("| %s | %s | %d | %s | %s | %s |" % (nn, step["step_id"], step["model_calls"], verdict,
                                                           first(official), first(step["answer"])))
    out = os.path.join(EVIDENCE, "replay", label, "kuma-comparison.md")
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        f.write("# Replay '%s' compared with the official KUMA runs\n\n" % label)
        f.write("Generated by `kuma/replay_cases.py --compare-kuma %s`. The official answers are the `output` of"
                " `Stage3/evidence/runs/<case-NN or retest-NN>/step-NNNN.json`. Dates and \"expires in N days\" are ignored"
                " because the starting state's expiry dates are relative to the day of the run.\n\n" % label)
        f.write("Summary: " + ", ".join("%s: %d" % (k, v) for k, v in sorted(counts.items())) + ".\n\n")
        f.write("| Case | Step | Model calls (replay) | Verdict | Official answer (first line) |"
                " Replay answer (first line) |\n|---|---|---|---|---|---|\n")
        f.write("\n".join(rows) + "\n")
    print("Wrote", out, counts)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--label")
    parser.add_argument("--compare-kuma")
    parser.add_argument("--include-retests", action="store_true")
    parser.add_argument("--only", help="comma-separated Case numbers, for example 12")
    args = parser.parse_args()
    only = sorted({"%02d" % int(n) for n in args.only.split(",")}) if args.only else None
    for value in (args.label, args.compare_kuma):
        if value is not None and not LABEL.match(value):
            parser.error("a label is lower-case letters, digits and '-', with at most one '/': " + value)
    if args.label:
        run(args.label, args.include_retests, only)
    if args.compare_kuma:
        compare_kuma(args.compare_kuma, args.include_retests, only)
    if not args.label and not args.compare_kuma:
        parser.error("give --label and/or --compare-kuma")
