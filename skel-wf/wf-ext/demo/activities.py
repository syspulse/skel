"""
Demo activities: DemoStart -> DemoWork -> [DemoHuman] -> DemoReport.

Each activity uses the WorkflowConfig.id (`cid`) — Temporal Memo from wf-ext — to read its
WorkflowConfig from the wf-ext REST API with the *user* token (Bearer) and user-role oid scope
(`GET /config/{cid}?oid=`). Token resolution (first hit wins): `env://ACCESS_TOKEN`,
`file://ACCESS_TOKEN`, then `--auth.user=env://VAR|file://path`. Event create uses the *admin*
token the same way: `env://ACCESS_TOKEN_DEV_ADMIN`, `file://ACCESS_TOKEN_DEV_ADMIN`, then
`--auth.admin=`. DemoStart loads the full view (`entity=all`); later activities reuse that snapshot
so Event fields come from the config retrieved at start.

When events are enabled (`WF_EVENTS=1`, default), every activity POSTs to `/event` with
oid, pid, did, wid, rid, tags, name, nid taken from that WorkflowConfig (DID is the DetectorConfig
id of the graph node whose title matches the activity).
"""
import asyncio
import base64
import json
import os
import time
import uuid
from pathlib import Path
from typing import Any, Optional
from urllib.parse import urlencode

import httpx
from temporalio import activity

WF_EXT_URL = os.environ.get("WF_EXT_URL", "http://localhost:8080/api/v1/wf/ext").rstrip("/")
# Default Event.sev when DetectorConfig has no usable severity (negative / missing).
DEF_SEV = 0.25
DEF_SID = "ext:workflow"


def _start(name: str, cid: int) -> None:
    print(f"\n[{name}] START cid={cid}", flush=True)


def _end(name: str, cid: int, extra: str = "") -> None:
    print(f"[{name}] END cid={cid}{(' ' + extra) if extra else ''}", flush=True)


# Worker stores --auth.user= / --auth.admin= URIs here so activities see the same sequence.
WF_AUTH_USER_URI = "WF_AUTH_USER_URI"
WF_AUTH_ADMIN_URI = "WF_AUTH_ADMIN_URI"


def _read_token_file(path: str) -> str:
    try:
        return Path(path).expanduser().read_text().strip()
    except OSError:
        return ""


def _file_uri(path: Path) -> str:
    """Canonical `file://` URI. Does not follow the last symlink, so ACCESS_TOKEN stays distinct."""
    p = path.expanduser()
    abs_p = p if p.is_absolute() else Path.cwd() / p
    return "file://" + os.path.normpath(str(abs_p))


def _default_token_files(name: str) -> list:
    """Look for `name` next to this module (demo/), parent (wf-ext/), and cwd."""
    here = Path(__file__).resolve().parent
    out, seen = [], set()
    for p in (here / name, here.parent / name, Path.cwd() / name):
        key = str(p)
        if key in seen:
            continue
        seen.add(key)
        out.append(p)
    return out


def _file_candidates(path: str) -> list:
    """Relative `file://` names: as given, then demo/, wf-ext/, cwd."""
    p = Path(path).expanduser()
    if p.is_absolute():
        return [p]
    here = Path(__file__).resolve().parent
    return [p, here / path, here.parent / path, Path.cwd() / path]


def parse_auth_uri(spec: str) -> tuple:
    """Split `env://NAME` / `file://path`. A bare path is `file://`. Returns (scheme, rest)."""
    s = (spec or "").strip()
    if not s:
        return "", ""
    if s.startswith("env://"):
        return "env", s[6:]
    if s.startswith("file://"):
        return "file", s[7:]
    return "file", s


def load_auth_uri(spec: str) -> tuple:
    """Load a token from `env://VAR` or `file://path`. Returns (token, canonical uri)."""
    scheme, rest = parse_auth_uri(spec)
    rest = (rest or "").strip()
    if scheme == "env":
        uri = f"env://{rest}"
        if not rest:
            return "", uri
        return os.environ.get(rest, "").strip(), uri
    if scheme == "file":
        uri = f"file://{rest}"
        if not rest:
            return "", uri
        for p in _file_candidates(rest):
            tok = _read_token_file(str(p))
            if tok:
                return tok, _file_uri(p)
        return "", uri
    return "", "none"


def resolve_token(env_key: str, cli_uri_env: str) -> tuple:
    """First hit wins: env://KEY, file://KEY, then --auth.* URI. Returns (token, uri)."""
    tok, src = load_auth_uri(f"env://{env_key}")
    if tok:
        return tok, src
    for p in _default_token_files(env_key):
        tok = _read_token_file(str(p))
        if tok:
            return tok, _file_uri(p)
    spec = os.environ.get(cli_uri_env, "").strip()
    if spec:
        tok, src = load_auth_uri(spec)
        if tok:
            return tok, src
    return "", "none"


def user_token() -> str:
    """User JWT for GET /config, GET /detector (oid-scoped)."""
    return resolve_token("ACCESS_TOKEN", WF_AUTH_USER_URI)[0]


def admin_token() -> str:
    """Admin JWT for POST /event."""
    return resolve_token("ACCESS_TOKEN_DEV_ADMIN", WF_AUTH_ADMIN_URI)[0]


def token_source(kind: str) -> str:
    """`user` | `admin` → resolved URI (`env://…` / `file://…`) or `none`."""
    if kind == "admin":
        return resolve_token("ACCESS_TOKEN_DEV_ADMIN", WF_AUTH_ADMIN_URI)[1]
    return resolve_token("ACCESS_TOKEN", WF_AUTH_USER_URI)[1]


def apply_auth_cli(auth_user: Optional[str] = None, auth_admin: Optional[str] = None) -> None:
    """Record `--auth.user=` / `--auth.admin=` URIs (`env://` or `file://`) for the fallback chain."""
    if auth_user:
        os.environ[WF_AUTH_USER_URI] = auth_user.strip()
    if auth_admin:
        os.environ[WF_AUTH_ADMIN_URI] = auth_admin.strip()


def print_auth_startup() -> None:
    """Print resolved auth URIs and token values to the console (startup)."""
    user_tok, user_src = resolve_token("ACCESS_TOKEN", WF_AUTH_USER_URI)
    admin_tok, admin_src = resolve_token("ACCESS_TOKEN_DEV_ADMIN", WF_AUTH_ADMIN_URI)
    print(f"auth.user={user_src}", flush=True)
    print(f"ACCESS_TOKEN={user_tok}", flush=True)
    print(f"auth.admin={admin_src}", flush=True)
    print(f"ACCESS_TOKEN_DEV_ADMIN={admin_tok}", flush=True)


def _jwt_claim(token: str, key: str) -> str:
    """Decode a JWT payload (no verify) and return claim `key` as a string."""
    try:
        parts = token.split(".")
        if len(parts) < 2:
            return ""
        pad = "=" * (-len(parts[1]) % 4)
        data = json.loads(base64.urlsafe_b64decode(parts[1] + pad))
        v = data.get(key)
        if v is None or v == "":
            return ""
        return str(v).strip()
    except Exception:
        return ""


def _as_long(v: Any, default: int = 0) -> int:
    if v is None or v == "":
        return default
    try:
        return int(v)
    except (TypeError, ValueError):
        return default


def _auth_query(extra: Optional[dict] = None) -> dict:
    """Query params for user-role oid auth. Users need `oid` matching the JWT; admin may omit."""
    q: dict = {}
    tok = user_token()
    oid = _jwt_claim(tok, "oid") or os.environ.get("OID", "").strip()
    if oid:
        q["oid"] = oid
    pid = os.environ.get("PID", "").strip()
    if pid:
        q["pid"] = pid
    if extra:
        for k, v in extra.items():
            if v is not None and v != "":
                q[k] = v
    return q


def _headers(token: str, content_json: bool = False) -> dict:
    headers = {"Accept": "application/json"}
    if content_json:
        headers["Content-Type"] = "application/json"
    if token:
        headers["Authorization"] = f"Bearer {token}"
    return headers


def _url(path: str, extra: Optional[dict] = None) -> str:
    q = _auth_query(extra)
    qs = urlencode(q) if q else ""
    return f"{WF_EXT_URL}{path}" + (f"?{qs}" if qs else "")


async def _get(path: str, extra: Optional[dict] = None) -> dict:
    """User-role GET (env://ACCESS_TOKEN / file://ACCESS_TOKEN / --auth.user=)."""
    async with httpx.AsyncClient(timeout=15.0) as client:
        resp = await client.get(_url(path, extra), headers=_headers(user_token()))
        resp.raise_for_status()
        return resp.json()


async def _post_admin(path: str, body: Any) -> dict:
    """Admin POST (env://ACCESS_TOKEN_DEV_ADMIN / file://ACCESS_TOKEN_DEV_ADMIN / --auth.admin=). No user oid query stamp."""
    tok = admin_token()
    if not tok:
        raise RuntimeError(
            "no admin token: set ACCESS_TOKEN_DEV_ADMIN, or file ACCESS_TOKEN_DEV_ADMIN, "
            "or --auth.admin=env://VAR|file://path"
        )
    async with httpx.AsyncClient(timeout=15.0) as client:
        resp = await client.post(
            f"{WF_EXT_URL}{path}",
            headers=_headers(tok, content_json=True),
            json=body,
        )
        resp.raise_for_status()
        return resp.json() if resp.content else {}


async def fetch_config_view(cid: int, entity: str = "") -> dict:
    """GET WorkflowConfigView by cid with user-role Auth (`?oid=` from JWT / OID)."""
    extra = {"entity": entity} if entity else None
    return await _get(f"/config/{cid}", extra)


async def fetch_config(cid: int) -> dict:
    """The WorkflowConfig object of `cid`."""
    return (await fetch_config_view(cid)).get("config", {}) or {}


async def fetch_detector_config(detector_id: int) -> dict:
    """GET a single DetectorConfig by its id (fresh — it may have changed since start)."""
    return await _get(f"/detector/config/{detector_id}")


def _input_of(cfg: dict) -> dict:
    """Parse the start-input JSON that wf-ext stored in config.meta.input into a dict ({} if none/bad)."""
    raw = (cfg.get("meta") or {}).get("input")
    if isinstance(raw, str) and raw.strip():
        try:
            parsed = json.loads(raw)
            return parsed if isinstance(parsed, dict) else {}
        except json.JSONDecodeError:
            return {}
    return {}


def _event_ctx(cfg: dict) -> dict:
    """Event fields that are the same for every activity, taken from WorkflowConfig at start."""
    meta = cfg.get("meta") or {}
    rid = cfg.get("xid") or meta.get("wid") or ""
    tags = cfg.get("tags") or []
    if not isinstance(tags, list):
        tags = [str(tags)]
    oid = _as_long(cfg.get("oid"))
    if not oid:
        oid = _as_long(_jwt_claim(user_token(), "oid") or os.environ.get("OID", ""))
    pid = _as_long(cfg.get("pid"))
    if not pid:
        pid = _as_long(os.environ.get("PID", ""))
    return {
        "oid": oid,
        "pid": pid,
        "wid": _as_long(cfg.get("id")),
        "rid": str(rid) if rid else "",
        "tags": [str(t) for t in tags if t is not None and str(t).strip()],
        "wna": cfg.get("name") or "",
        "wti": cfg.get("title") or "",
    }


def _detectors_of(view: dict) -> list:
    out = []
    for d in (view.get("detectors") or {}).values():
        if not isinstance(d, dict):
            continue
        sch = d.get("schema") if isinstance(d.get("schema"), dict) else {}
        contract = d.get("contract") if isinstance(d.get("contract"), dict) else {}
        cfg = d.get("config") if isinstance(d.get("config"), dict) else {}
        out.append({
            "id": d.get("id"),
            "name": d.get("name"),
            "status": d.get("status"),
            "schema": sch.get("name"),
            "nid": sch.get("name") or d.get("name") or "",
            "contract_id": _as_long(contract.get("id")),
            "tags": d.get("tags") or [],
            "severity": cfg.get("severity"),
        })
    return out


def _nodes_of(cfg: dict) -> list:
    nodes = []
    for n in ((cfg.get("graph") or {}).get("nodes") or {}).values():
        if not isinstance(n, dict):
            continue
        nodes.append({
            "id": n.get("id"),
            "title": n.get("title"),
            "cid": n.get("cid"),
            "sid": n.get("sid"),
        })
    return nodes


def started_from_view(cid: int, view: dict) -> dict:
    """Snapshot of WorkflowConfig + detectors/nodes used by later activities for Event fields."""
    cfg = view.get("config", {}) or {}
    schemas = [{"id": s.get("id"), "name": s.get("name"), "title": s.get("title")}
               for s in (view.get("schemas") or {}).values() if isinstance(s, dict)]
    return {
        "activity": "DemoStart",
        "cid": cid,
        "name": cfg.get("name"),
        "title": cfg.get("title"),
        "status": cfg.get("status"),
        "detectors": _detectors_of(view),
        "nodes": _nodes_of(cfg),
        "schemas": schemas,
        "input": _input_of(cfg),
        "wf": _event_ctx(cfg),
    }


async def ensure_started(cid: int, started: Optional[dict]) -> dict:
    """Use the DemoStart snapshot when present; otherwise re-read WorkflowConfig (entity=all)."""
    if isinstance(started, dict) and isinstance(started.get("wf"), dict):
        return started
    view = await fetch_config_view(cid, entity="all")
    return started_from_view(cid, view)


def _detector_for_activity(started: dict, activity_name: str, did_hint: Optional[int] = None) -> dict:
    """Map this activity to its DetectorConfig (DID = graph node.cid / DetectorConfig.id)."""
    detectors = started.get("detectors") or []
    nodes = started.get("nodes") or []

    def by_id(did: int) -> Optional[dict]:
        return next((d for d in detectors if _as_long(d.get("id")) == did), None)

    if did_hint:
        d = by_id(_as_long(did_hint))
        if d:
            return d
        return {"id": _as_long(did_hint), "name": activity_name, "nid": activity_name, "schema": activity_name,
                "contract_id": 0, "severity": None, "tags": []}

    node = next((n for n in nodes if n.get("title") == activity_name and n.get("cid") not in (None, "")), None)
    if node:
        did = _as_long(node.get("cid"))
        d = by_id(did)
        if d:
            return d
        return {"id": did, "name": activity_name, "nid": activity_name, "schema": activity_name,
                "contract_id": 0, "severity": None, "tags": []}

    d = next((x for x in detectors
              if x.get("name") == activity_name or x.get("schema") == activity_name or x.get("nid") == activity_name),
             None)
    return d or {}


def events_count() -> int:
    """`--events OFF` → 0; `--events 1` (default) → 1 Event per activity; any N ≥ 0 is accepted."""
    raw = os.environ.get("WF_EVENTS", "1").strip()
    if raw.upper() in ("OFF", "NO", "FALSE", "NONE"):
        return 0
    try:
        return max(0, int(raw))
    except ValueError:
        return 1


def _sev_of(det: dict) -> float:
    try:
        sev = float(det.get("severity"))
    except (TypeError, ValueError):
        return DEF_SEV
    return sev if sev >= 0 else DEF_SEV


def _event_body(activity_name: str, started: dict, det: dict, index: int) -> dict:
    wf = started.get("wf") or {}
    did = _as_long(det.get("id"))
    nid = det.get("nid") or det.get("schema") or activity_name
    name = det.get("name") or activity_name
    ts = int(time.time() * 1000)
    eid = f"{wf.get('wid') or started.get('cid')}-{activity_name}-{ts}-{index}-{uuid.uuid4().hex[:8]}"
    body: dict = {
        "ts": ts,
        "eid": eid,
        "oid": _as_long(wf.get("oid")),
        "pid": _as_long(wf.get("pid")),
        "cid": _as_long(det.get("contract_id")),
        "did": did,
        "nid": str(nid),
        "name": str(name),
        "wid": _as_long(wf.get("wid") or started.get("cid")),
        "sev": _sev_of(det),
        "sid": DEF_SID,
        "desc": f"{activity_name} event",
        "meta": {"activity": activity_name},
    }
    if wf.get("rid"):
        body["rid"] = str(wf["rid"])
    if wf.get("wna"):
        body["wna"] = str(wf["wna"])
    if wf.get("wti"):
        body["wti"] = str(wf["wti"])
    tags = wf.get("tags") or []
    if tags:
        body["tags"] = tags
    return body


async def emit_activity_events(activity_name: str, started: dict, did_hint: Optional[int] = None) -> list:
    """POST /event for this activity. No-op when `--events OFF`. Does not fail the activity on HTTP errors."""
    n = events_count()
    if n <= 0:
        return []
    det = _detector_for_activity(started, activity_name, did_hint)
    did = _as_long(det.get("id")) if det else 0
    if not det or not did:
        activity.logger.warning("%s: no DID mapped from WorkflowConfig (activity=%s) — skip events",
                                activity_name, activity_name)
        return []
    wf = started.get("wf") or {}
    reqs = [_event_body(activity_name, started, det, i) for i in range(n)]
    body: Any = reqs if len(reqs) > 1 else reqs[0]
    try:
        await _post_admin("/event", body)
    except Exception as e:  # noqa: BLE001 - event create is admin|service; do not fail the workflow
        activity.logger.warning(
            "%s: POST /event failed (need env://ACCESS_TOKEN_DEV_ADMIN, file://ACCESS_TOKEN_DEV_ADMIN, or --auth.admin=): %s",
            activity_name, e,
        )
        return []
    eids = [r["eid"] for r in reqs]
    activity.logger.info("%s events did=%s nid=%s name=%s oid=%s pid=%s wid=%s rid=%s eids=%s",
                         activity_name, did, det.get("nid"), det.get("name"),
                         wf.get("oid"), wf.get("pid"), wf.get("wid"), wf.get("rid"), eids)
    print(f"[{activity_name}] EVENT did={did} nid={det.get('nid')} name={det.get('name')} "
          f"oid={wf.get('oid')} pid={wf.get('pid')} wid={wf.get('wid')} rid={wf.get('rid')} eids={eids}",
          flush=True)
    return eids


@activity.defn(name="DemoStart")
async def demo_start(cid: int) -> dict:
    _start("DemoStart", cid)
    # entity=all: detectors (by cid) AND the graph (node titles). A human step may exist as a
    # graph node without cid (stale/missing DetectorSchema sid) — the worker still has to see it.
    view = await fetch_config_view(cid, entity="all")
    result = started_from_view(cid, view)
    activity.logger.info(
        "DemoStart cid=%s name=%s title=%s status=%s oid=%s pid=%s wid=%s rid=%s detectors=%s nodes=%s",
        cid, result.get("name"), result.get("title"), result.get("status"),
        (result.get("wf") or {}).get("oid"), (result.get("wf") or {}).get("pid"),
        (result.get("wf") or {}).get("wid"), (result.get("wf") or {}).get("rid"),
        result.get("detectors"), result.get("nodes"),
    )
    result["events"] = await emit_activity_events("DemoStart", result)
    _end("DemoStart", cid)
    return result


@activity.defn(name="DemoWork")
async def demo_work(cid: int, started: Optional[dict] = None) -> dict:
    _start("DemoWork", cid)
    snap = await ensure_started(cid, started)
    wf_input = snap.get("input") if isinstance(snap.get("input"), dict) else _input_of({})
    if not wf_input:
        cfg = await fetch_config(cid)
        wf_input = _input_of(cfg)
    try:
        n = int(wf_input.get("n", 0))
    except (ValueError, TypeError):
        n = 0
    n = max(0, n)
    if n:
        activity.logger.info("DemoWork cid=%s sleeping n=%s seconds", cid, n)
        await asyncio.sleep(n)
    result = {
        "activity": "DemoWork",
        "cid": cid,
        "input": wf_input,
        "slept": n,
        "events": await emit_activity_events("DemoWork", snap),
    }
    _end("DemoWork", cid, f"(slept {n}s)")
    return result


@activity.defn(name="DemoReport")
async def demo_report(cid: int, work: dict, started: Optional[dict] = None) -> dict:
    _start("DemoReport", cid)
    snap = await ensure_started(cid, started)
    report = {
        "activity": "DemoReport",
        "cid": cid,
        "workflow": snap.get("name") or (snap.get("wf") or {}).get("wna"),
        "title": snap.get("title") or (snap.get("wf") or {}).get("wti"),
        "work": work,
        "ok": True,
        "events": await emit_activity_events("DemoReport", snap),
    }
    activity.logger.info("DemoReport cid=%s report=%s", cid, report)
    _end("DemoReport", cid)
    return report


@activity.defn(name="DemoHuman")
async def demo_human(cid: int, detector_id: int = 0, started: Optional[dict] = None, poll_sec: int = 3) -> dict:
    """Human-gated step, LONG-RUNNING so it is visible in the engine (mapped to the DemoHuman
    DetectorConfig) while it waits. The wait loop ONLY heartbeats - it does NOT read the config. The
    workflow RELEASES it (cancels it) when the CONTINUE signal arrives; ONLY THEN does it re-read the
    DetectorConfig fresh (it may have been edited while waiting) and print it.
    `detector_id` may be 0 when the graph node has no cid (unresolved DetectorSchema)."""
    _start("DemoHuman", cid)
    poll = 0
    try:
        while True:
            poll += 1
            activity.logger.info("DemoHuman WAITING cid=%s poll=%s (detector id=%s) for CONTINUE ...", cid, poll, detector_id)
            activity.heartbeat(poll)
            await asyncio.sleep(max(1, poll_sec))
    except asyncio.CancelledError:
        pass
    dc = {}
    if detector_id:
        try:
            dc = await asyncio.shield(fetch_detector_config(detector_id))
        except Exception as e:  # noqa: BLE001 - node may have no cid / detector may be gone
            activity.logger.warning("DemoHuman could not re-read detector id=%s: %s", detector_id, e)
    activity.logger.info(
        "DemoHuman RELEASED cid=%s (CONTINUE) detector id=%s name=%s status=%s config=%s",
        cid, dc.get("id") or detector_id, dc.get("name"), dc.get("status"), dc.get("config"),
    )
    eids = []
    try:
        snap = await asyncio.shield(ensure_started(cid, started))
        eids = await asyncio.shield(emit_activity_events("DemoHuman", snap, did_hint=detector_id or None))
    except Exception as e:  # noqa: BLE001 - cancellation / event POST must not hide the release
        activity.logger.warning("DemoHuman events failed: %s", e)
    _end("DemoHuman", cid, "(released by CONTINUE)")
    return {
        "activity": "DemoHuman",
        "cid": cid,
        "released": True,
        "polls": poll,
        "events": eids,
        "detector": {"id": dc.get("id") or detector_id, "name": dc.get("name"), "status": dc.get("status"), "config": dc.get("config")},
    }
