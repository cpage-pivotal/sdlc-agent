"""The run theater's cast: avatars (gemini-nano-banana-2.1) and voice lines
(gemini-3.8-flash-tts) for the characters in agents.json, through Vertex AI.

Run locally, stdlib only:

    python3 -I tools/media/media.py check                    # the roster covers every alert
    python3 -I tools/media/media.py avatars [--count 3] [id ...]   # candidates, to pick from
    python3 -I tools/media/media.py pick santa=2 kirti=1     # a candidate becomes the avatar
    python3 -I tools/media/media.py audition [id ...]        # one line in each candidate voice
    python3 -I tools/media/media.py voices [--force] [id ...]  # every line, then the manifest
    python3 -I tools/media/media.py manifest                 # rewrite the manifest only

Candidates go to tools/media/candidates/ (not committed). Avatars and voice lines go to
the frontend's public/agents/, with manifest.json: which character speaks for each actor,
and each alert's lines (text and clip), for the UI to pick from.

Reference photos (tools/media/refs/, not committed) give each likeness; the style anchor
in agents.json gives every avatar the same style. Auth is gcloud's user token, billed to
the Vertex project (MEDIA_GCP_PROJECT, default cf-mcp).
"""
import base64
import concurrent.futures
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request

HERE = pathlib.Path(__file__).resolve().parent
REPO = HERE.parent.parent
ROSTER = HERE / "agents.json"
CANDIDATES = HERE / "candidates"
PUBLIC = REPO / "sdlc-orchestrator/src/main/frontend/public"
AGENTS = PUBLIC / "agents"
MANIFEST = AGENTS / "manifest.json"
RUN_SOURCES = REPO / "sdlc-orchestrator/src/main/java/org/tanzu/sdlc/run"

PROJECT = os.environ.get("MEDIA_GCP_PROJECT", "cf-mcp")
ENDPOINT = ("https://aiplatform.googleapis.com/v1/projects/{project}/locations/global/"
            "publishers/google/models/{model}:generateContent")

# Who raises each alert, as RunEventMapper and Runs do. `check` fails when AlertKind has
# a kind this table doesn't know, so a new alert can't go unvoiced.
EMITTERS = {
    "started": ["triage"],
    "change_ready": ["coder"],
    "finding_raised": ["security", "standards"],
    "all_clear": ["security", "standards"],
    "fix_applied": ["coder"],
    "deploy_succeeded": ["deployer"],
    "deploy_skipped": ["deployer"],
    "awaiting_approval": ["pipeline"],
    "changes_requested": ["pipeline"],
    "rejected": ["pipeline"],
    "pr_opened": ["pipeline"],
    # the actor of the stage that failed, or the pipeline
    "failed": ["triage", "coder", "security", "standards", "deployer", "pipeline"],
}
SILENT_ACTORS = {"approver"}  # the person deciding: shown with their own avatar
MIN_LINES = 2


# --- the roster -------------------------------------------------------------------------

def roster():
    return json.loads(ROSTER.read_text())


def characters(data, ids):
    known = {c["id"]: c for c in data["characters"]}
    unknown = [i for i in ids if i not in known]
    if unknown:
        sys.exit(f"Unknown character(s): {', '.join(unknown)}. Known: {', '.join(known)}")
    return [known[i] for i in ids] if ids else data["characters"]


def java_enum(path, name):
    source = path.read_text()
    body = re.search(r"enum\s+" + name + r"\s*\{(.*?)(?:;\s*$|@JsonValue|\n\s*\}\s*$)", source, re.S | re.M)
    if not body:
        sys.exit(f"No enum {name} in {path}")
    return [c.lower() for c in re.findall(r"^\s*([A-Z][A-Z_]*)\s*[,;]?\s*$", body.group(1), re.M)]


def check(data):
    """What's wrong with the roster, if anything."""
    problems = []
    kinds = java_enum(RUN_SOURCES / "RunActivity.java", "AlertKind")
    actors = java_enum(RUN_SOURCES / "Actor.java", "Actor")
    for kind in kinds:
        if kind not in EMITTERS:
            problems.append(f"AlertKind {kind} is not in media.py's EMITTERS: who says it?")
    for kind in EMITTERS:
        if kind not in kinds:
            problems.append(f"EMITTERS has {kind}, which AlertKind doesn't")
    speaker = {}
    for c in data["characters"]:
        for actor in c["actors"]:
            if actor in speaker:
                problems.append(f"Actor {actor} is voiced by both {speaker[actor]} and {c['id']}")
            speaker[actor] = c["id"]
            if actor not in actors:
                problems.append(f"{c['id']} speaks for {actor}, which isn't an Actor")
    for actor in actors:
        if actor not in speaker and actor not in SILENT_ACTORS:
            problems.append(f"No character speaks for actor {actor}")
    for c in data["characters"]:
        needed = {k for k, who in EMITTERS.items() if set(who) & set(c["actors"])}
        for kind in sorted(needed):
            lines = c["lines"].get(kind, [])
            if len(lines) < MIN_LINES:
                problems.append(f"{c['id']} has {len(lines)} line(s) for {kind}; needs {MIN_LINES}+")
            if len(set(lines)) != len(lines):
                problems.append(f"{c['id']} repeats a line for {kind}")
        for kind in sorted(set(c["lines"]) - needed):
            problems.append(f"{c['id']} has lines for {kind}, which none of its actors raise")
        likeness = c["avatar"].get("likeness")
        if likeness and not (HERE / likeness).exists():
            problems.append(f"{c['id']}'s reference {likeness} is missing (tools/media/refs/ isn't committed)")
    if not (HERE / data["avatarStyle"]["anchor"]).exists():
        problems.append(f"The style anchor {data['avatarStyle']['anchor']} is missing")
    return problems


def require_valid(data):
    problems = check(data)
    if problems:
        sys.exit("The roster isn't ready:\n  " + "\n  ".join(problems))


# --- Vertex -----------------------------------------------------------------------------

_token = None


def token():
    global _token
    if _token is None:
        _token = subprocess.check_output(["gcloud", "auth", "print-access-token"], text=True).strip()
    return _token


def backoff(attempt, retry_after=None):
    """Waits before another try: the server's Retry-After, or 10 s doubling to 120 s."""
    delay = int(retry_after) if (retry_after or "").isdigit() else min(10 * 2 ** (attempt - 1), 120)
    time.sleep(delay)


def generate(model, body, attempts=6):
    url = ENDPOINT.format(project=PROJECT, model=model)
    for attempt in range(1, attempts + 1):
        request = urllib.request.Request(url, data=json.dumps(body).encode(), method="POST", headers={
            "Authorization": f"Bearer {token()}", "Content-Type": "application/json",
            "x-goog-user-project": PROJECT})
        try:
            with urllib.request.urlopen(request, timeout=300) as response:
                return json.load(response)
        except urllib.error.HTTPError as e:
            detail = e.read().decode()[:500]
            if e.code in (429, 500, 503) and attempt < attempts:
                backoff(attempt, e.headers.get("Retry-After"))
                continue
            raise RuntimeError(f"HTTP {e.code}: {detail}") from None
        except (urllib.error.URLError, TimeoutError) as e:
            if attempt < attempts:
                backoff(attempt)
                continue
            raise RuntimeError(str(e)) from None


def inline_parts(response, mime_prefix):
    parts = []
    for candidate in response.get("candidates", []):
        for part in candidate.get("content", {}).get("parts", []):
            data = part.get("inlineData")
            if data and data.get("mimeType", "").startswith(mime_prefix):
                parts.append(data)
    return parts


def image_part(path):
    mime = "image/png" if path.suffix.lower() == ".png" else "image/jpeg"
    return {"inlineData": {"mimeType": mime, "data": base64.b64encode(path.read_bytes()).decode()}}


# --- avatars ----------------------------------------------------------------------------

def avatar_request(data, c):
    style = data["avatarStyle"]
    anchor = HERE / style["anchor"]
    likeness = c["avatar"].get("likeness")
    prompt = f"{style['prompt']}\n\n{c['avatar']['subject']}"
    if likeness and (HERE / likeness).resolve() == anchor.resolve():
        parts = [{"text": "STYLE REFERENCE (also the person to draw):"}, image_part(anchor)]
    elif likeness:
        parts = [{"text": "STYLE REFERENCE (copy its art style, not its subject):"}, image_part(anchor),
                 {"text": "LIKENESS REFERENCE (the person to draw):"}, image_part(HERE / likeness)]
    else:
        parts = [{"text": "STYLE REFERENCE (copy its art style, not its subject):"}, image_part(anchor)]
    parts.append({"text": prompt})
    return {"contents": [{"role": "user", "parts": parts}],
            "generationConfig": {"responseModalities": ["TEXT", "IMAGE"]}}


def avatars(data, ids, count):
    require_valid(data)
    jobs = []
    for c in characters(data, ids):
        folder = CANDIDATES / c["id"]
        folder.mkdir(parents=True, exist_ok=True)
        start = 1 + max((int(m.group(1)) for p in folder.glob("avatar-*.png")
                         if (m := re.fullmatch(r"avatar-(\d+)\.png", p.name))), default=0)
        jobs += [(c, folder / f"avatar-{n}.png") for n in range(start, start + count)]

    def one(job):
        c, out = job
        images = inline_parts(generate(data["imageModel"], avatar_request(data, c)), "image/")
        if not images:
            raise RuntimeError("no image in the response")
        out.write_bytes(base64.b64decode(images[-1]["data"]))  # the first can be an interim "thought" image
        return out

    failed = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:  # the image model's quota is tight
        for job, future in [(j, pool.submit(one, j)) for j in jobs]:
            try:
                print(f"ok   {future.result().relative_to(REPO)}", flush=True)
            except Exception as e:  # noqa: BLE001 - report each and go on
                failed += 1
                print(f"FAIL {job[1].relative_to(REPO)}: {e}", flush=True)
    return 1 if failed else 0


def pick(data, choices):
    known = {c["id"] for c in data["characters"]}
    for choice in choices:
        cid, _, n = choice.partition("=")
        source = CANDIDATES / cid / f"avatar-{n}.png"
        if cid not in known or not source.exists():
            sys.exit(f"No candidate {source.relative_to(REPO)}")
        out = AGENTS / cid / "avatar.png"
        out.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, out)
        if shutil.which("sips"):  # 512 px is plenty for the UI
            subprocess.run(["sips", "-Z", "512", str(out)], check=True, capture_output=True)
        print(f"ok   {cid}: {source.relative_to(REPO)} -> {out.relative_to(REPO)}")
    write_manifest(data)
    return 0


# --- voices -----------------------------------------------------------------------------

def speech(data, text, voice, style):
    body = {"contents": [{"role": "user", "parts": [{"text": text, "speechMetadata": {"style": style}}]}],
            "generationConfig": {"responseModalities": ["AUDIO"],
                                 "speechConfig": {"voiceConfig": {"voice": voice}}}}
    clips = inline_parts(generate(data["ttsModel"], body), "audio/")
    if not clips:
        raise RuntimeError("no audio in the response")
    return base64.b64decode(clips[0]["data"])


def audition(data, ids):
    jobs = []
    for c in characters(data, ids):
        folder = CANDIDATES / c["id"]
        folder.mkdir(parents=True, exist_ok=True)
        for voice in [c["voice"]["name"], *c["voice"].get("alternates", [])]:
            jobs.append((c, voice, folder / f"audition-{voice}.wav"))

    def one(job):
        c, voice, out = job
        out.write_bytes(speech(data, c["audition"], voice, c["voice"]["style"]))
        return out

    failed = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        for job, future in [(j, pool.submit(one, j)) for j in jobs]:
            try:
                print(f"ok   {future.result().relative_to(REPO)}", flush=True)
            except Exception as e:  # noqa: BLE001
                failed += 1
                print(f"FAIL {job[2].relative_to(REPO)}: {e}", flush=True)
    return 1 if failed else 0


def encode(wav, out):
    """MP3 (every browser plays it) when ffmpeg is here; the WAV as is otherwise."""
    if shutil.which("ffmpeg"):
        subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", str(wav), "-ac", "1",
                        "-c:a", "libmp3lame", "-b:a", "64k", str(out.with_suffix(".mp3"))], check=True)
        wav.unlink()
        return out.with_suffix(".mp3")
    return wav


def clip_path(cid, kind, n):
    return AGENTS / cid / "voice" / f"{kind}-{n}"


def voices(data, ids, force):
    require_valid(data)
    previous = json.loads(MANIFEST.read_text()) if MANIFEST.exists() else {"characters": {}}
    jobs = []
    for c in characters(data, ids):
        was = previous["characters"].get(c["id"], {})
        same_voice = was.get("voice") == c["voice"]["name"] and was.get("style") == c["voice"]["style"]
        folder = AGENTS / c["id"] / "voice"
        folder.mkdir(parents=True, exist_ok=True)
        wanted = set()
        for kind, lines in c["lines"].items():
            old = was.get("lines", {}).get(kind, [])
            for n, text in enumerate(lines, start=1):
                base = clip_path(c["id"], kind, n)
                existing = next((p for p in (base.with_suffix(".mp3"), base.with_suffix(".wav")) if p.exists()), None)
                same_text = n <= len(old) and old[n - 1]["text"] == text
                if existing and same_voice and same_text and not force:
                    wanted.add(existing.name)
                    continue
                wanted.add(base.with_suffix(".mp3" if shutil.which("ffmpeg") else ".wav").name)
                jobs.append((c, text, base))
        for stale in folder.iterdir():
            if stale.name not in wanted:
                stale.unlink()
                print(f"del  {stale.relative_to(REPO)}")

    def one(job):
        c, text, base = job
        wav = base.with_suffix(".wav")
        wav.write_bytes(speech(data, text, c["voice"]["name"], c["voice"]["style"]))
        return encode(wav, base)

    failed = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        for job, future in [(j, pool.submit(one, j)) for j in jobs]:
            try:
                print(f"ok   {future.result().relative_to(REPO)}  \"{job[1]}\"")
            except Exception as e:  # noqa: BLE001
                failed += 1
                print(f"FAIL {job[2].relative_to(REPO)}: {e}", flush=True)
    print(f"{len(jobs) - failed} clip(s) made, {failed} failed")
    write_manifest(data)
    return 1 if failed else 0


# --- the manifest -----------------------------------------------------------------------

def write_manifest(data):
    """What the UI reads: who speaks for each actor, and each alert's lines that have a clip."""
    manifest = {"actors": {}, "characters": {}}
    for c in data["characters"]:
        for actor in c["actors"]:
            manifest["actors"][actor] = c["id"]
        avatar = AGENTS / c["id"] / "avatar.png"
        lines = {}
        for kind, texts in c["lines"].items():
            clips = []
            for n, text in enumerate(texts, start=1):
                base = clip_path(c["id"], kind, n)
                clip = next((p for p in (base.with_suffix(".mp3"), base.with_suffix(".wav")) if p.exists()), None)
                if clip:
                    clips.append({"text": text, "src": clip.relative_to(PUBLIC).as_posix()})
            if clips:
                lines[kind] = clips
        manifest["characters"][c["id"]] = {
            "name": c["name"], "title": c["title"], "role": c["role"],
            "avatar": avatar.relative_to(PUBLIC).as_posix() if avatar.exists() else None,
            "voice": c["voice"]["name"], "style": c["voice"]["style"],
            "lines": lines,
        }
    AGENTS.mkdir(parents=True, exist_ok=True)
    MANIFEST.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n")
    print(f"ok   {MANIFEST.relative_to(REPO)}")


# --- main -------------------------------------------------------------------------------

def main(argv):
    if not argv or argv[0] in ("-h", "--help"):
        print(__doc__)
        return 0
    command, args = argv[0], argv[1:]
    data = roster()
    force = "--force" in args
    count = 3
    if "--count" in args:
        i = args.index("--count")
        count = int(args[i + 1])
        del args[i:i + 2]
    ids = [a for a in args if not a.startswith("--")]
    match command:
        case "check":
            problems = check(data)
            for p in problems:
                print(f"FAIL {p}")
            if not problems:
                print("ok   every alert has its lines, every actor its voice")
            return 1 if problems else 0
        case "avatars":
            return avatars(data, ids, count)
        case "pick":
            return pick(data, ids)
        case "audition":
            return audition(data, ids)
        case "voices":
            return voices(data, ids, force)
        case "manifest":
            write_manifest(data)
            return 0
        case _:
            sys.exit(f"Unknown command {command}; see --help")


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
