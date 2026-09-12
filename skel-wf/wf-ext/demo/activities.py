"""
Demo activities: DemoStart -> DemoWork -> [DemoHuman] -> DemoReport.

Each activity is passed the WorkflowConfig snapshot (`wconf`) and also re-reads
`GET /config/{cid}?entity=all&oid=` so it sees the full detector topology and any state the
previous step wrote. It finds itself among DetectorConfigs by `name`, and by `title` when the
name is duplicated (graph node title / DetectorSchema.title). It then writes DetectorConfig.config:

  id     - this DetectorConfig.id
  steps  - csv of DetectorConfig.ids in graph order
  prev   - previous step's DetectorConfig.id (empty if none)
  next   - next step's DetectorConfig.id (empty if none)
  work   - chained from the previous detector:
             DemoStart / DetectorStart   seed (own work, input.work, or input.n)
             DemoWork  / DetectorWork    previous work * 10  (also writes effort if missing)
             DemoHuman / DetectorHuman   previous work + seconds from activity start to CONTINUE
             DemoReport / DetectorReport previous step's work unchanged (whatever activity
                                         that previous step is — DemoHuman, DemoWork, …);
                                         also copies DetectorHuman.role (if found) and DetectorWork.effort;
                                         report = "role + effort"

Token resolution (first hit wins): `env://ACCESS_TOKEN`, `file://ACCESS_TOKEN`, then
`--auth.user=env://VAR|file://path`. Event create uses the *admin* token the same way.
"""
import asyncio
import base64
import json
import os
import time
import uuid
from collections import deque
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


async def _put(path: str, body: Any) -> dict:
    """User-role PUT (oid-scoped). Used to write DetectorConfig.config state."""
    async with httpx.AsyncClient(timeout=15.0) as client:
        resp = await client.put(_url(path), headers=_headers(user_token(), content_json=True), json=body)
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


# Activity name <-> DetectorConfig.name (DSL uses Demo*; callers may use Detector*).
ACTIVITY_ALIASES = {
    "DemoStart": ("DemoStart", "DetectorStart"),
    "DemoWork": ("DemoWork", "DetectorWork"),
    "DemoHuman": ("DemoHuman", "DetectorHuman", "DetectorHuma"),
    "DemoReport": ("DemoReport", "DetectorReport"),
}
HUMAN_NAMES = set(ACTIVITY_ALIASES["DemoHuman"])


def activity_names(activity_name: str) -> set:
    """All DetectorConfig.name / title values that identify `activity_name`."""
    names = {activity_name} if activity_name else set()
    for act, aliases in ACTIVITY_ALIASES.items():
        if activity_name == act or activity_name in aliases:
            names.add(act)
            names.update(aliases)
    return names


def _as_int_id(v: Any, default: int = -1) -> int:
    if v is None or v == "":
        return default
    try:
        return int(v)
    except (TypeError, ValueError):
        return default


def _node_map(graph: dict) -> dict:
    nodes = (graph or {}).get("nodes") or {}
    if not isinstance(nodes, dict):
        return {}
    out = {}
    for k, n in nodes.items():
        if not isinstance(n, dict):
            continue
        nid = n.get("id", k)
        out[_as_int_id(nid, _as_int_id(k))] = n
    return out


def _link_list(graph: dict) -> list:
    links = (graph or {}).get("links") or {}
    if isinstance(links, dict):
        return [l for l in links.values() if isinstance(l, dict)]
    if isinstance(links, list):
        return [l for l in links if isinstance(l, dict)]
    return []


def ordered_node_ids(graph: dict) -> list:
    """Topological order of graph node ids (stable Kahn). Isolated nodes follow by id."""
    node_map = _node_map(graph)
    if not node_map:
        return []
    indeg = {nid: 0 for nid in node_map}
    adj = {nid: [] for nid in node_map}
    for link in _link_list(graph):
        frm, to = _as_int_id(link.get("from")), _as_int_id(link.get("to"))
        if frm in adj and to in indeg:
            adj[frm].append(to)
            indeg[to] += 1
    for nid in adj:
        adj[nid].sort()
    q = deque(sorted(n for n, d in indeg.items() if d == 0))
    order = []
    while q:
        n = q.popleft()
        order.append(n)
        ready = []
        for t in adj[n]:
            indeg[t] -= 1
            if indeg[t] == 0:
                ready.append(t)
        if ready:
            q.extend(sorted(ready))
    for n in sorted(node_map):
        if n not in order:
            order.append(n)
    return order


def ordered_step_dids(graph: dict) -> list:
    """DetectorConfig.ids in graph order (nodes without cid are skipped)."""
    node_map = _node_map(graph)
    dids = []
    for nid in ordered_node_ids(graph):
        node = node_map.get(nid) or {}
        cid = node.get("cid")
        if cid in (None, ""):
            continue
        did = _as_long(cid)
        if did and did not in dids:
            dids.append(did)
    return dids


def neighbor_dids(graph: dict, node_id: int) -> tuple:
    """(prev DetectorConfig.ids, next DetectorConfig.ids) for a graph node id."""
    node_map = _node_map(graph)
    prevs, nexts = [], []
    for link in _link_list(graph):
        frm, to = _as_int_id(link.get("from")), _as_int_id(link.get("to"))
        if to == node_id:
            src = node_map.get(frm) or {}
            if src.get("cid") not in (None, ""):
                prevs.append(_as_long(src.get("cid")))
        if frm == node_id:
            dst = node_map.get(to) or {}
            if dst.get("cid") not in (None, ""):
                nexts.append(_as_long(dst.get("cid")))
    return prevs, nexts


def prev_step_did(graph: dict, self_did: int) -> Optional[int]:
    """Previous graph step's DetectorConfig.id, regardless of that step's activity type.

    Prefers an incoming link; if the previous node has no cid (or links are missing),
    falls back to the detector immediately before `self_did` in topological order.
    """
    node = node_for_did(graph, self_did)
    if node:
        prevs, _ = neighbor_dids(graph, _as_int_id(node.get("id")))
        if prevs:
            return int(prevs[0])
    steps = ordered_step_dids(graph)
    try:
        i = steps.index(self_did)
    except ValueError:
        return None
    return steps[i - 1] if i > 0 else None


def node_for_did(graph: dict, did: int) -> dict:
    for n in _node_map(graph).values():
        if _as_long(n.get("cid")) == did:
            return n
    return {}


def find_self(activity_name: str, detectors: list, graph: Optional[dict] = None) -> dict:
    """Find this activity's DetectorConfig by name; if the name is duplicated, also by title."""
    names = activity_names(activity_name)
    dets = [d for d in (detectors or []) if isinstance(d, dict)]
    by_name = [d for d in dets if (d.get("name") or "") in names]
    if not by_name:
        graph = graph or {}
        for n in _node_map(graph).values():
            if (n.get("title") or "") in names and n.get("cid") not in (None, ""):
                did = _as_long(n.get("cid"))
                d = next((x for x in dets if _as_long(x.get("id")) == did), None)
                if d:
                    return d
        return next((d for d in dets if (d.get("title") or "") in names), None) or {}
    if len(by_name) == 1:
        return by_name[0]
    titled = [d for d in by_name if (d.get("title") or "") in names]
    pool = titled or by_name
    order = ordered_step_dids(graph or {})
    if order:
        rank = {did: i for i, did in enumerate(order)}
        pool = sorted(pool, key=lambda d: rank.get(_as_long(d.get("id")), 10**9))
    return pool[0] if pool else {}


def _as_cfg(v: Any) -> dict:
    """DetectorConfig.config may be a dict or a JSON string depending on the store."""
    if isinstance(v, dict):
        return v
    if isinstance(v, str) and v.strip():
        try:
            parsed = json.loads(v)
            return parsed if isinstance(parsed, dict) else {}
        except json.JSONDecodeError:
            return {}
    return {}


def _prop_num(cfg: dict, key: str) -> Optional[float]:
    if not isinstance(cfg, dict):
        return None
    v = cfg.get(key)
    if v is None or v == "":
        return None
    try:
        return float(v)
    except (TypeError, ValueError):
        return None


def work_of(dc: Any) -> Optional[float]:
    """Read DetectorConfig.config.work from any previous step (DemoHuman, DemoWork, …)."""
    if not isinstance(dc, dict):
        return None
    cfg = _as_cfg(dc.get("config"))
    w = _prop_num(cfg, "work")
    if w is not None:
        return w
    return _prop_num(dc, "work")


def _prop_present(cfg: dict, key: str) -> bool:
    return isinstance(cfg, dict) and key in cfg and cfg.get(key) not in (None, "")


def _dump_num(v: Any) -> Any:
    if v is None:
        return None
    try:
        fv = float(v)
    except (TypeError, ValueError):
        return v
    if fv.is_integer() and abs(fv) < 1e15:
        return int(fv)
    return fv


def seed_work(self_cfg: dict, prev_work: Optional[float], wf_input: dict) -> float:
    """Initial work: previous detector, else own config.work, else input.work / input.n, else 1."""
    if prev_work is not None:
        return prev_work
    own = _prop_num(self_cfg, "work")
    if own is not None:
        return own
    if isinstance(wf_input, dict):
        w = _prop_num(wf_input, "work")
        if w is not None:
            return w
        n = _prop_num(wf_input, "n")
        if n is not None:
            return n
    return 1.0


def transform_work(mode: str, prev_work: Optional[float], self_cfg: dict, wf_input: dict,
                   elapsed_sec: float = 0.0) -> Optional[float]:
    """Apply this detector's work function to the previous detector's work.

    `copy` (DemoReport) is the previous step's `work` as-is — any activity type, no input seed.
    """
    if mode == "copy":
        return prev_work
    base = seed_work(self_cfg, prev_work, wf_input)
    if mode == "mul10":
        return base * 10.0
    if mode == "add_time":
        return base + float(elapsed_sec or 0.0)
    if mode == "seed":
        return base
    return base


def _schemas_of(view: dict) -> dict:
    out = {}
    for s in (view.get("schemas") or {}).values():
        if isinstance(s, dict) and s.get("id") is not None:
            out[_as_long(s.get("id"))] = s
    return out


def _detectors_of(view: dict) -> list:
    """DetectorConfigs on this WorkflowConfig, with graph/schema title attached."""
    cfg = view.get("config") or {}
    graph = cfg.get("graph") or {}
    schemas = _schemas_of(view)
    title_by_cid = {}
    for n in _node_map(graph).values():
        if n.get("cid") not in (None, ""):
            title_by_cid[_as_long(n.get("cid"))] = n.get("title") or ""
    out = []
    for d in (view.get("detectors") or {}).values():
        if not isinstance(d, dict):
            continue
        sch = d.get("schema") if isinstance(d.get("schema"), dict) else {}
        contract = d.get("contract") if isinstance(d.get("contract"), dict) else {}
        cfg_obj = _as_cfg(d.get("config"))
        did = _as_long(d.get("id"))
        sid = _as_long(sch.get("id"))
        dsch = schemas.get(sid) or {}
        title = title_by_cid.get(did) or dsch.get("title") or sch.get("name") or d.get("name") or ""
        out.append({
            "id": did or d.get("id"),
            "name": d.get("name") or "",
            "title": title,
            "status": d.get("status"),
            "schema": sch.get("name"),
            "schema_id": sid,
            "nid": sch.get("name") or d.get("name") or "",
            "contract_id": _as_long(contract.get("id")),
            "tags": d.get("tags") or [],
            "severity": cfg_obj.get("severity"),
            "config": cfg_obj,
        })
    return out


def _nodes_of(cfg: dict) -> list:
    nodes = []
    for n in _node_map((cfg or {}).get("graph") or {}).values():
        nodes.append({
            "id": n.get("id"),
            "title": n.get("title"),
            "cid": n.get("cid"),
            "sid": n.get("sid"),
        })
    return nodes


def started_from_view(cid: int, view: dict) -> dict:
    """WorkflowConfig snapshot: full config, ordered detectors, graph, Event fields."""
    cfg = view.get("config", {}) or {}
    graph = cfg.get("graph") or {}
    detectors = _detectors_of(view)
    schemas = [{"id": s.get("id"), "name": s.get("name"), "title": s.get("title")}
               for s in (view.get("schemas") or {}).values() if isinstance(s, dict)]
    human = find_self("DemoHuman", detectors, graph)
    return {
        "activity": "DemoStart",
        "cid": cid,
        "config": cfg,
        "name": cfg.get("name"),
        "title": cfg.get("title"),
        "status": cfg.get("status"),
        "detectors": detectors,
        "nodes": _nodes_of(cfg),
        "graph": graph,
        "order": ordered_step_dids(graph),
        "human": {"id": human.get("id"), "name": human.get("name"), "title": human.get("title")}
                 if human.get("id") else None,
        "schemas": schemas,
        "input": _input_of(cfg),
        "wf": _event_ctx(cfg),
    }


async def load_wconf(cid: int, wconf: Optional[dict] = None) -> dict:
    """Re-read WorkflowConfig (entity=all) so previous detectors' writes are visible."""
    try:
        view = await fetch_config_view(cid, entity="all")
        return started_from_view(cid, view)
    except Exception as e:
        activity.logger.warning("load_wconf cid=%s failed (%s) — using passed WorkflowConfig", cid, e)
        if isinstance(wconf, dict) and (wconf.get("config") or wconf.get("wf") or wconf.get("detectors")):
            return wconf
        raise


async def ensure_started(cid: int, started: Optional[dict]) -> dict:
    """Always refresh WorkflowConfig so chained DetectorConfig.config writes are visible."""
    return await load_wconf(cid, started)


def _detector_for_activity(started: dict, activity_name: str, did_hint: Optional[int] = None) -> dict:
    """Map this activity to its DetectorConfig (name, then title if the name is duplicated)."""
    detectors = started.get("detectors") or []
    graph = started.get("graph") or {}
    if did_hint:
        d = next((x for x in detectors if _as_long(x.get("id")) == _as_long(did_hint)), None)
        if d:
            return d
        return {"id": _as_long(did_hint), "name": activity_name, "nid": activity_name, "schema": activity_name,
                "title": activity_name, "contract_id": 0, "severity": None, "tags": [], "config": {}}
    return find_self(activity_name, detectors, graph)


def _csv_ids(ids: list) -> str:
    return ",".join(str(i) for i in ids if i not in (None, ""))


def _one_id(ids: list) -> Any:
    return ids[0] if ids else ""


async def sync_detector_state(activity_name: str, cid: int, snap: dict, *,
                              work_mode: str, elapsed_sec: float = 0.0,
                              did_hint: Optional[int] = None) -> dict:
    """Find this detector in the WorkflowConfig graph, chain `work`, write id/steps/prev/next."""
    graph = snap.get("graph") or ((snap.get("config") or {}).get("graph") or {})
    detectors = snap.get("detectors") or []
    wf_input = snap.get("input") if isinstance(snap.get("input"), dict) else {}
    det = _detector_for_activity(snap, activity_name, did_hint)
    did = _as_long(det.get("id")) if det else 0
    steps = ordered_step_dids(graph)
    empty = {"id": did or "", "steps": _csv_ids(steps), "prev": "", "next": "", "work": None, "config": {}}
    if not did:
        activity.logger.warning("%s cid=%s: detector not found in WorkflowConfig (name/title)", activity_name, cid)
        return empty

    node = node_for_did(graph, did)
    prevs, nexts = neighbor_dids(graph, _as_int_id(node.get("id"))) if node else ([], [])
    prev_id = prev_step_did(graph, did)
    if prev_id is None:
        prev_id = _one_id(prevs) or ""
    next_id = _one_id(nexts)

    self_dc: dict = {}
    try:
        self_dc = await fetch_detector_config(did)
    except Exception as e:  # noqa: BLE001
        activity.logger.warning("%s could not GET detector id=%s: %s", activity_name, did, e)
        self_dc = {}
    self_cfg = _as_cfg(self_dc.get("config")) or _as_cfg(det.get("config"))

    prev_work = None
    prev_dc: dict = {}
    prev_name = ""
    if prev_id:
        try:
            prev_dc = await fetch_detector_config(int(prev_id))
            prev_name = prev_dc.get("name") or ""
            prev_work = work_of(prev_dc)
        except Exception as e:  # noqa: BLE001
            activity.logger.warning("%s could not GET previous detector id=%s: %s", activity_name, prev_id, e)

    new_work = transform_work(work_mode, prev_work, self_cfg, wf_input, elapsed_sec=elapsed_sec)
    props: dict = {
        "id": did,
        "steps": _csv_ids(steps),
        "prev": prev_id if prev_id not in (None, "") else "",
        "next": next_id,
        "work": _dump_num(new_work) if new_work is not None else "",
        "prev_name": prev_name,
        "prev_work": _dump_num(prev_work) if prev_work is not None else "",
    }

    if activity_name in activity_names("DemoWork"):
        if not _prop_present(self_cfg, "effort"):
            props["effort"] = _dump_num(new_work)
        else:
            props["effort"] = self_cfg.get("effort")

    if activity_name in activity_names("DemoReport"):
        role = None
        effort = None
        human = find_self("DemoHuman", detectors, graph)
        work_det = find_self("DemoWork", detectors, graph)
        if human.get("id"):
            try:
                hcfg = _as_cfg((await fetch_detector_config(_as_long(human["id"]))).get("config"))
                if _prop_present(hcfg, "role"):
                    role = hcfg.get("role")
            except Exception as e:  # noqa: BLE001
                activity.logger.warning("%s could not GET DetectorHuman id=%s: %s", activity_name, human.get("id"), e)
        if work_det.get("id"):
            try:
                wcfg = _as_cfg((await fetch_detector_config(_as_long(work_det["id"]))).get("config"))
                if _prop_present(wcfg, "effort"):
                    effort = wcfg.get("effort")
            except Exception as e:  # noqa: BLE001
                activity.logger.warning("%s could not GET DetectorWork id=%s: %s", activity_name, work_det.get("id"), e)
        if role is not None:
            props["role"] = role
        if effort is not None:
            props["effort"] = effort
        if role is not None and effort is not None:
            props["report"] = f"{role} + {effort}"
        elif effort is not None:
            props["report"] = str(effort)
        elif role is not None:
            props["report"] = str(role)

    merged = dict(self_cfg)
    merged.update(props)
    try:
        await _put(f"/detector/config/{did}", {"config": merged})
    except Exception as e:  # noqa: BLE001 - state write must not fail the workflow
        activity.logger.warning("%s PUT /detector/config/%s failed: %s", activity_name, did, e)

    activity.logger.info(
        "%s cid=%s detector id=%s name=%s title=%s steps=%s prev=%s (%s) prev.work=%s next=%s work=%s",
        activity_name, cid, did, det.get("name"), det.get("title"),
        props.get("steps"), prev_id, prev_name or "?", props.get("prev_work"), next_id, props.get("work"),
    )
    print(f"[{activity_name}] STATE id={did} name={det.get('name')} title={det.get('title')} "
          f"steps={props.get('steps')} prev={prev_id}({prev_name or '?'}) prev.work={props.get('prev_work')} "
          f"next={next_id} work={props.get('work')}"
          f"{(' report=' + str(props['report'])) if 'report' in props else ''}",
          flush=True)
    out = dict(props)
    out["name"] = det.get("name")
    out["title"] = det.get("title")
    out["config"] = merged
    return out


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
    # entity=all: WorkflowConfig + detectors (by cid) + graph (node titles / links).
    view = await fetch_config_view(cid, entity="all")
    result = started_from_view(cid, view)
    activity.logger.info(
        "DemoStart cid=%s name=%s title=%s status=%s oid=%s pid=%s wid=%s rid=%s order=%s detectors=%s nodes=%s",
        cid, result.get("name"), result.get("title"), result.get("status"),
        (result.get("wf") or {}).get("oid"), (result.get("wf") or {}).get("pid"),
        (result.get("wf") or {}).get("wid"), (result.get("wf") or {}).get("rid"),
        result.get("order"), result.get("detectors"), result.get("nodes"),
    )
    result["state"] = await sync_detector_state("DemoStart", cid, result, work_mode="seed")
    result["events"] = await emit_activity_events("DemoStart", result)
    _end("DemoStart", cid, f"order={result.get('order')}")
    return result


@activity.defn(name="DemoWork")
async def demo_work(cid: int, wconf: Optional[dict] = None) -> dict:
    _start("DemoWork", cid)
    snap = await load_wconf(cid, wconf)
    wf_input = snap.get("input") if isinstance(snap.get("input"), dict) else {}
    if not wf_input:
        cfg = await fetch_config(cid)
        wf_input = _input_of(cfg)
        snap["input"] = wf_input
    try:
        n = int(wf_input.get("n", 0))
    except (ValueError, TypeError):
        n = 0
    n = max(0, n)
    if n:
        activity.logger.info("DemoWork cid=%s sleeping n=%s seconds", cid, n)
        await asyncio.sleep(n)
    state = await sync_detector_state("DemoWork", cid, snap, work_mode="mul10")
    result = {
        "activity": "DemoWork",
        "cid": cid,
        "input": wf_input,
        "slept": n,
        "state": state,
        "events": await emit_activity_events("DemoWork", snap),
    }
    _end("DemoWork", cid, f"(slept {n}s work={state.get('work')})")
    return result


@activity.defn(name="DemoReport")
async def demo_report(cid: int, wconf: Optional[dict] = None, work: Optional[dict] = None) -> dict:
    _start("DemoReport", cid)
    snap = await load_wconf(cid, wconf)
    state = await sync_detector_state("DemoReport", cid, snap, work_mode="copy")
    report = {
        "activity": "DemoReport",
        "cid": cid,
        "workflow": snap.get("name") or (snap.get("wf") or {}).get("wna"),
        "title": snap.get("title") or (snap.get("wf") or {}).get("wti"),
        # previous graph step's DetectorConfig.config.work (DemoHuman when that is prev, else DemoWork, …)
        "work": state.get("work"),
        "prev": {"id": state.get("prev"), "name": state.get("prev_name"), "work": state.get("prev_work")},
        "state": state,
        "ok": True,
        "events": await emit_activity_events("DemoReport", snap),
    }
    activity.logger.info("DemoReport cid=%s report=%s", cid, report)
    _end("DemoReport", cid, f"report={state.get('report')} work={state.get('work')}")
    return report


@activity.defn(name="DemoHuman")
async def demo_human(cid: int, wconf: Optional[dict] = None, detector_id: int = 0, poll_sec: int = 3) -> dict:
    """Human-gated step, LONG-RUNNING so it is visible in the engine (mapped to the DemoHuman
    DetectorConfig) while it waits. The wait loop ONLY heartbeats - it does NOT read the config. The
    workflow RELEASES it (cancels it) when the CONTINUE signal arrives; ONLY THEN does it re-read the
    WorkflowConfig / DetectorConfig (role may have been edited while waiting), write work += wait
    seconds, and print it.
    `detector_id` may be 0 when the graph node has no cid (unresolved DetectorSchema)."""
    _start("DemoHuman", cid)
    t0 = time.monotonic()
    poll = 0
    try:
        while True:
            poll += 1
            activity.logger.info("DemoHuman WAITING cid=%s poll=%s (detector id=%s) for CONTINUE ...", cid, poll, detector_id)
            activity.heartbeat(poll)
            await asyncio.sleep(max(1, poll_sec))
    except asyncio.CancelledError:
        pass
    elapsed = time.monotonic() - t0
    dc = {}
    if detector_id:
        try:
            dc = await asyncio.shield(fetch_detector_config(detector_id))
        except Exception as e:  # noqa: BLE001 - node may have no cid / detector may be gone
            activity.logger.warning("DemoHuman could not re-read detector id=%s: %s", detector_id, e)
    activity.logger.info(
        "DemoHuman RELEASED cid=%s (CONTINUE) elapsed=%.3fs detector id=%s name=%s status=%s config=%s",
        cid, elapsed, dc.get("id") or detector_id, dc.get("name"), dc.get("status"), dc.get("config"),
    )
    eids = []
    state = {}
    try:
        snap = await asyncio.shield(load_wconf(cid, wconf))
        state = await asyncio.shield(sync_detector_state(
            "DemoHuman", cid, snap, work_mode="add_time", elapsed_sec=elapsed,
            did_hint=detector_id or None,
        ))
        eids = await asyncio.shield(emit_activity_events("DemoHuman", snap, did_hint=state.get("id") or detector_id or None))
    except Exception as e:  # noqa: BLE001 - cancellation / event POST must not hide the release
        activity.logger.warning("DemoHuman events/state failed: %s", e)
    _end("DemoHuman", cid, f"(released by CONTINUE elapsed={elapsed:.3f}s work={state.get('work')})")
    return {
        "activity": "DemoHuman",
        "cid": cid,
        "released": True,
        "polls": poll,
        "elapsed": elapsed,
        "state": state,
        "events": eids,
        "detector": {"id": dc.get("id") or detector_id, "name": dc.get("name"), "status": dc.get("status"), "config": dc.get("config")},
    }
