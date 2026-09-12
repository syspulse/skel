# wf-ext Python demo (topology-aware detector state)

A Python Temporal worker that runs `Demo` or `Demo-Human` → `DemoStart` → `DemoWork` →
(`[DemoHuman]` when that detector is wired in) → `DemoReport`.

Each activity is passed the **WorkflowConfig** (`cid` from Temporal Memo) and re-reads
`GET /config/{cid}?entity=all` so it can see **every detector, graph order, and the previous
step's written state**. It finds itself in that list and writes back onto its own
`DetectorConfig.config`.

## How the `cid`/`sid` reach the worker

When wf-ext starts a workflow (`WorkflowAssembly.start` → `Engine.start`), it attaches two **top-level
Temporal Memo fields** (user metadata, JSON-encoded): `cid` (`WorkflowConfig.id`) and `sid`
(`WorkflowSchema.id`). Memo:

- rides **alongside** the input — it does not change the workflow's input contract,
- is visible in the Temporal Web UI,
- is readable by the worker's workflow code.

The workflow reads them with `workflow.memo_value("cid", 0, type_hint=int)` /
`workflow.memo_value("sid", 0, type_hint=int)` and forwards `cid` plus the WorkflowConfig snapshot
to every activity. `DemoStart` loads `GET {WF_EXT_URL}/config/{cid}?entity=all&oid=` with
`ACCESS_TOKEN` (user-role oid auth). Later activities receive that snapshot **and re-fetch** it so
they observe DetectorConfig writes from earlier steps. Each activity maps its graph-node DID and
`POST`s `/event` unless the worker was started with `--events OFF`.

> On the wire the fields live under the Memo proto's `fields` map (`Memo{fields:{cid, sid}}`); every
> SDK exposes them as top-level `memo_value("cid")` / `memo_value("sid")`.
>
> Why Memo (not the input payload)? The input belongs to the workflow's own contract; `cid`/`sid` are
> orchestration metadata. Keeping them separate means the demo workflow's input stays whatever the
> caller sends, while `cid`/`sid` are always available regardless of input shape.

## Detector topology + state (id / steps / prev / next / work)

Every activity:

1. Loads the WorkflowConfig (detectors + graph).
2. Finds **itself** in the detector list by `DetectorConfig.name` (aliases: `DemoWork` ↔ `DetectorWork`,
   `DemoHuman` ↔ `DetectorHuman`, …). If that name appears more than once, it also matches
   `title` (graph node title / DetectorSchema.title).
3. Writes these fields onto **its own** `DetectorConfig.config` (`PUT /detector/config/{id}`):

| property | meaning |
|----------|---------|
| `id` | this DetectorConfig.id |
| `steps` | csv of all DetectorConfig.ids in graph order |
| `prev` | DetectorConfig.id of the previous graph step (empty if none) |
| `next` | DetectorConfig.id of the next graph step (empty if none) |
| `work` | chained from the **previous** detector (see below) |

`work` transform by detector:

| detector | `work` |
|----------|--------|
| DemoStart / DetectorStart | seed: own `work`, else input `work`, else input `n`, else `1` |
| DemoWork / DetectorWork | previous `work * 10` (also writes `effort` if it was empty) |
| DemoHuman / DetectorHuman | previous `work` + seconds from activity start until the `CONTINUE` signal |
| DemoReport / DetectorReport | **previous graph step's** `work` unchanged (DemoHuman when that is prev, not only DemoWork) |

DemoReport also reads **DetectorHuman.role** (if that detector exists and `role` is set) and
**DetectorWork.effort**, copies them onto itself, and sets:

```
report = "{role} + {effort}"
```

(If `role` is missing, `report` is just `effort`.) Set `role` on the DemoHuman DetectorConfig in the
UI while the workflow is waiting for `CONTINUE`; DemoWork fills `effort` from `work` when unset.

Example with start input `{"n":42}` and no human step:

```
DemoStart.work = 42
DemoWork.work  = 420   (effort = 420)
DemoReport.work = 420  (report = "420")
```

With DemoHuman (waited 5s, `role=reviewer` on that detector):

```
DemoStart.work = 42
DemoWork.work  = 420   (effort = 420)
DemoHuman.work = 425
DemoReport.work = 425  (role = reviewer, effort = 420, report = "reviewer + 420")
```

The worker logs a `STATE id=… steps=… prev=… next=… work=…` line for each activity.

## Topology-aware flow + human-gated step (DemoHuman + signals)

`DemoStart` reads the WorkflowConfig **with its detectors** (`GET /config/{cid}?entity=all`) and
returns the wired-in `DetectorConfig`s, so the workflow learns its **topology** without an extra call.
The flow adapts:

```
DemoStart -> DemoWork -> [ DemoHuman  (only if a "DemoHuman" / "DetectorHuman" detector is wired in) ] -> DemoReport
```

- **No `DemoHuman` detector** → runs straight through (as before).
- **`DemoHuman` detector present** → the workflow starts `DemoHuman` as a **long-running activity** so it
  is visible in the engine (and maps to the `DemoHuman` DetectorConfig node) while it waits. The wait
  loop only **heartbeats** — it does not read the config. The workflow registers a `CONTINUE` **signal**
  handler; when the signal arrives it **releases** (cancels) the activity, and **only then** does
  `DemoHuman` re-read its DetectorConfig fresh (`GET /detector/config/{id}`), write `work += wait
  seconds`, and print it — so a `role` edit made *while waiting* is picked up at release time. Then
  the flow proceeds to `DemoReport`.

Send the signal (generic — any WorkflowConfig, any signal name, optional JSON payload):

```bash
# REST:  POST /config/{id}/signal?name=CONTINUE   body = JSON payload
../wf-config-signal.sh <configId>                       # signal CONTINUE with {}
../wf-config-signal.sh <configId> CONTINUE '{"ok":1}'   # with a payload
# CLI:   wf-ext signal <configId> [signalName=CONTINUE] [payloadJson]   (requires --engine.uri)
```

> To try it: create a `Demo-Human` schema (detectors include `DemoHuman`) and start it, or add a
> detector named `DemoHuman` to a `Demo` schema (UI/DSL). Watch the worker log "waiting for the
> 'CONTINUE' signal", optionally edit the DemoHuman DetectorConfig (`role`), then send the signal and
> see `DemoHuman` print the (re-read) config and `DemoReport.report`.
>
> ```bash
> ./create-and-start.sh human    # WorkflowType Demo-Human, DemoHuman in the graph
> ../wf-config-signal.sh <configId>
> ```

## Files

| file               | purpose                                                          |
|--------------------|------------------------------------------------------------------|
| `activities.py`    | DemoStart/DemoWork/DemoHuman/DemoReport: load WorkflowConfig, write detector topology + chained `work` |
| `demo_workflow.py` | `DemoWorkflowDynamic` (any type) + static `Demo` and `Demo-Human`; Memo `cid`/`sid`, passes WorkflowConfig into every activity, `CONTINUE` signal for DemoHuman |
| `worker.py`        | connects to Temporal, polls `DEMO_WORKFLOW_QUEUE`; registers dynamic or static per mode |
| `run-worker.sh`    | venv + deps + run the worker (`[dynamic|static]`)               |
| `create-and-start.sh` | create `Demo` or `Demo-Human` (`./create-and-start.sh human`) and start it via the wf-ext API |

## Run it

1. **A Temporal server** (local dev):
   ```bash
   temporal server start-dev            # gRPC :7233, UI :8233
   ```

2. **wf-ext with an engine** pointed at that server:
   ```bash
   # from skel-wf/wf-ext — must include --engine.uri so start/resolve work
   ../../run-app.sh wf-ext io.syspulse.skel.wf.ext.App -- --engine.uri=temporal://
   ```

3. **The worker** (task queue `DEMO_WORKFLOW_QUEUE`):
   ```bash
   ./run-worker.sh                    # Demo + Demo-Human + dynamic catch-all (default)
   ./run-worker.sh static             # Demo + Demo-Human only
   ./run-worker.sh --check            # print registered WorkflowTypes and exit
   ./run-worker.sh dynamic my-ns      # connect to a specific Temporal namespace (2nd arg)
   ./run-worker.sh --events 1         # POST one Event per activity (default)
   ./run-worker.sh --events OFF       # do not POST /event
   ./run-worker.sh --auth.user=env://ACCESS_TOKEN --auth.admin=file://ACCESS_TOKEN_DEV_ADMIN
   ```

4. **Create + start** a run:
   ```bash
   ./create-and-start.sh              # WorkflowType Demo
   ./create-and-start.sh human        # WorkflowType Demo-Human (includes DemoHuman)
   ```

Each activity prints a START line (after a blank line), a `STATE` line (`id` / `steps` / `prev` /
`next` / `work`), and an END line; `DemoWork` sleeps for the input's `"n"` seconds. With the default
input `{"hello":"world","n":42}` you'll see:
```

[DemoStart] START cid=6
[DemoStart] STATE id=… steps=…,…. prev= next=… work=42
[DemoStart] END cid=6 order=[…]

[DemoWork] START cid=6
... sleeps n=42 seconds ...
[DemoWork] STATE id=… steps=… prev=… next=… work=420
[DemoWork] END cid=6 (slept 42s work=420)

[DemoReport] START cid=6
[DemoReport] STATE id=… steps=… prev=… next= work=420 report=420
[DemoReport] END cid=6 report=420 work=420
```
(The workflow gives `DemoWork` a `start_to_close_timeout` of `n + 30`s so the sleep never trips it.)

The workflow's return value is picked up by wf-ext's Resolve and stored back into
`WorkflowConfig.meta.result`.

## Config / env

Worker (`worker.py`):

| env | default | meaning |
|-----|---------|---------|
| `MODE` | `dynamic` | `dynamic` (any type) or `static` (`Demo` + `Demo-Human`); 1st CLI arg overrides |
| `WORKFLOW_NAME` | `Demo,Demo-Human` | extra static type names (CSV); `Demo` and `Demo-Human` are always registered |
| `TEMPORAL_TARGET` | `localhost:7233` | Temporal gRPC host:port |
| `TEMPORAL_NAMESPACE` | `default` | namespace (`NAMESPACE` alias; 2nd CLI arg `worker.py [mode] [namespace]` wins) |
| `TASK_QUEUE` | `DEMO_WORKFLOW_QUEUE` | task queue to poll |
| `TEMPORAL_TLS` | off | `1`/`true` to enable TLS |
| `TEMPORAL_AUTH_TOKEN` | — | JWT → `authorization: Bearer …` gRPC metadata |

Activities (`activities.py`) and `create-and-start.sh`:

| env | default | meaning |
|-----|---------|---------|
| `WF_EXT_URL` | `http://localhost:8080/api/v1/wf/ext` | WorkflowConfig / Event API base |
| `ACCESS_TOKEN` | `file://ACCESS_TOKEN` (demo/ or wf-ext/) | User JWT for GET `/config/{cid}?oid=`. Sequence: `env://ACCESS_TOKEN` → `file://ACCESS_TOKEN` → `--auth.user=` |
| `ACCESS_TOKEN_DEV_ADMIN` | `file://ACCESS_TOKEN_DEV_ADMIN` | Admin JWT for POST `/event`. Sequence: `env://ACCESS_TOKEN_DEV_ADMIN` → `file://ACCESS_TOKEN_DEV_ADMIN` → `--auth.admin=` |
| `OID` | JWT `oid` claim | oid query override when the JWT has no oid (admin) |
| `WF_EVENTS` | `1` | same as `--events` (`OFF` or `N`); CLI `--events` wins |

## Restricting which schemas a worker runs (dynamic vs. static)

The Temporal Workflow *Type* equals `WorkflowConfig.name` (defaults to `WorkflowSchema.name`). The
worker chooses how it matches types:

- **dynamic** (`Demo` + `Demo-Human` named types, plus `@workflow.defn(dynamic=True)` catch-all) —
  named types take precedence; any other WorkflowType hits the catch-all.
- **static** (`@workflow.defn(name=...)`) — serves **`Demo` and `Demo-Human`** only (plus extra
  names from `WORKFLOW_NAME`). No catch-all.

**For static mode, which names?** The registered names must equal the `WorkflowSchema.name` values
you want to serve (that's what becomes the WorkflowType). Defaults:

| WorkflowType | Schema | Activities |
|--------------|--------|------------|
| `Demo` | 3-step demo | `DemoStart` → `DemoWork` → `DemoReport` |
| `Demo-Human` | same + human gate | `DemoStart` → `DemoWork` → **`DemoHuman`** (CONTINUE) → `DemoReport` |

`DemoHuman` still only *runs* when a detector named `DemoHuman` is wired into that run's graph
(topology-aware). `Demo-Human` is the schema name whose graph includes that detector.

To also serve another schema from the same static worker:
```bash
WORKFLOW_NAME=OtherSchema ./run-worker.sh static   # still also registers Demo and Demo-Human
```

**Isolate it fully** by also giving each dedicated worker its own task queue and starting those schemas
onto it, e.g.:
```bash
# dedicated worker for the demo types on their queue
TASK_QUEUE=DEMO_WORKFLOW_QUEUE ./run-worker.sh static
# start onto that queue (WorkflowType is the schema name)
./wf-schema-start.sh <schemaId>   # from skel-wf/wf-ext, with TASK_QUEUE=DEMO_WORKFLOW_QUEUE
```
A run whose type isn't among the registered static names that lands on this worker's queue fails fast
with `Workflow class <Type> is not registered` — the intended guardrail. The task queue must always
match between start (`?tq=`) and worker (`TASK_QUEUE`).
