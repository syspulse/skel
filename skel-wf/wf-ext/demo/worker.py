"""
Temporal worker for the wf-ext Python demo.

Usage: worker.py [mode] [namespace] [--events OFF|1] [--auth.user=URI] [--auth.admin=URI]
  mode       (1st CLI arg, or MODE env; default "dynamic"):
    dynamic  register Demo + Demo-Human AND a dynamic catch-all (any other WorkflowType)
    static   register Demo + Demo-Human only (plus extra names in WORKFLOW_NAME)
  --check    print registered WorkflowTypes and exit (no Temporal connection)
  --events   OFF = do not POST /event; 1 (default) = one Event per activity; any N ≥ 0 is accepted
  --auth.user=URI    user token: env://VAR or file://path (after env://ACCESS_TOKEN, file://ACCESS_TOKEN)
  --auth.admin=URI   admin token: env://VAR or file://path (after env://ACCESS_TOKEN_DEV_ADMIN, file://ACCESS_TOKEN_DEV_ADMIN)
  namespace  (2nd CLI arg, or TEMPORAL_NAMESPACE/NAMESPACE env; default "default"):
             the Temporal namespace this worker connects to. It MUST match the namespace wf-ext starts
             the workflow in (the --engine=temporal://host/<ns> namespace, or the start `ns`).

Polls TASK_QUEUE and runs DemoWorkflow / DemoHumanWorkflow + DemoStart/DemoWork/DemoHuman/DemoReport.
Defaults to a local Temporal dev server (localhost:7233 / namespace 'default'); override via env
for a hosted server.

Env:
  MODE                 dynamic | static        (default dynamic; overridden by the 1st CLI arg)
  WORKFLOW_NAME        extra static type names, CSV (Demo and Demo-Human are always registered)
  TEMPORAL_TARGET      gRPC host:port           (default localhost:7233)
  TEMPORAL_NAMESPACE   namespace                (default default; NAMESPACE is an alias; 2nd CLI arg wins)
  TASK_QUEUE           task queue to poll       (default DEMO_WORKFLOW_QUEUE)
  TEMPORAL_TLS         "1"/"true" to enable TLS (default off)
  TEMPORAL_AUTH_TOKEN  JWT -> "authorization: Bearer <token>" gRPC metadata (optional)
  WF_EXT_URL           WorkflowConfig API base  (default http://localhost:8080/api/v1/wf/ext)  [activities]
  ACCESS_TOKEN         user Bearer JWT. Sequence: env://ACCESS_TOKEN, file://ACCESS_TOKEN, --auth.user=
  ACCESS_TOKEN_DEV_ADMIN  admin Bearer JWT. Sequence: env://ACCESS_TOKEN_DEV_ADMIN, file://ACCESS_TOKEN_DEV_ADMIN, --auth.admin=
  OID                  optional oid query override when the JWT has no oid claim
  WF_EVENTS            same as --events (OFF | N); --events wins
"""
import argparse
import asyncio
import logging
import os
import sys
from typing import Optional

from temporalio.client import Client
from temporalio.worker import Worker

from activities import (
    apply_auth_cli, demo_start, demo_work, demo_report, demo_human,
    print_auth_startup, token_source,
)
from demo_workflow import DemoWorkflowDynamic, STATIC_WORKFLOWS, WORKFLOW_NAMES
from temporalio.workflow import _Definition as _WfDef

TARGET = os.environ.get("TEMPORAL_TARGET", "localhost:7233")
TASK_QUEUE = os.environ.get("TASK_QUEUE", "DEMO_WORKFLOW_QUEUE")
REQUIRED_TYPES = ("Demo", "Demo-Human")


def parse_events(raw: str) -> int:
    """OFF / no / false / none → 0; otherwise a non-negative integer (default 1)."""
    s = (raw or "1").strip()
    if s.upper() in ("OFF", "NO", "FALSE", "NONE"):
        return 0
    try:
        n = int(s)
    except ValueError:
        sys.exit(f"invalid --events '{raw}' (use OFF or a non-negative integer, default 1)")
    if n < 0:
        sys.exit(f"invalid --events '{raw}' (use OFF or a non-negative integer, default 1)")
    return n


def parse_cli():
    parser = argparse.ArgumentParser(description="Temporal worker for the wf-ext Python demo")
    parser.add_argument(
        "mode", nargs="?", default=None,
        help="dynamic | static (default: MODE env or dynamic)",
    )
    parser.add_argument(
        "namespace", nargs="?", default=None,
        help="Temporal namespace (default: TEMPORAL_NAMESPACE / NAMESPACE / default)",
    )
    parser.add_argument(
        "--events", default=None, metavar="OFF|N",
        help="produce Events per activity: OFF (none) or N (default 1)",
    )
    parser.add_argument(
        "--auth.user", dest="auth_user", default=None, metavar="URI",
        help="user token URI: env://VAR or file://path (after env://ACCESS_TOKEN and file://ACCESS_TOKEN)",
    )
    parser.add_argument(
        "--auth.admin", dest="auth_admin", default=None, metavar="URI",
        help="admin token URI: env://VAR or file://path (after env://ACCESS_TOKEN_DEV_ADMIN and file://ACCESS_TOKEN_DEV_ADMIN)",
    )
    parser.add_argument(
        "--check", action="store_true",
        help="print registered WorkflowTypes and exit",
    )
    return parser.parse_args()


def resolve_mode(cli_mode: Optional[str] = None) -> str:
    mode = (cli_mode or os.environ.get("MODE", "dynamic")).strip().lower()
    if mode not in ("dynamic", "static"):
        sys.exit(f"invalid mode '{mode}' (use: dynamic | static)")
    return mode


def resolve_namespace(cli_ns: Optional[str] = None) -> str:
    if cli_ns and cli_ns.strip():
        return cli_ns.strip()
    return (os.environ.get("TEMPORAL_NAMESPACE") or os.environ.get("NAMESPACE") or "default").strip()


def apply_events(cli_events: Optional[str]) -> int:
    raw = cli_events if cli_events is not None else os.environ.get("WF_EVENTS", "1")
    n = parse_events(raw)
    os.environ["WF_EVENTS"] = "OFF" if n == 0 else str(n)
    return n


def workflows_for_mode(mode: str):
    """Workflow classes this worker registers. Demo and Demo-Human are always included."""
    workflows = list(STATIC_WORKFLOWS)
    if mode != "static":
        workflows.append(DemoWorkflowDynamic)
    return workflows


def registered_type_names(mode: str) -> list:
    names = []
    for cls in workflows_for_mode(mode):
        dfn = _WfDef.must_from_class(cls)
        names.append("<dynamic>" if getattr(dfn, "name", None) in (None, "") else dfn.name)
    return names


def served_label(mode: str) -> str:
    types = ", ".join(WORKFLOW_NAMES)
    if mode == "static":
        return f"static: WorkflowTypes {types}"
    return f"Demo + Demo-Human + dynamic (any other type)"


async def main(mode: str, namespace: str, events: int):
    logging.basicConfig(level=logging.INFO)
    print_auth_startup()

    tls = os.environ.get("TEMPORAL_TLS", "").lower() in ("1", "true", "yes")
    token = os.environ.get("TEMPORAL_AUTH_TOKEN", "").strip()
    rpc_metadata = {"authorization": f"Bearer {token}"} if token else {}

    client = await Client.connect(
        TARGET, namespace=namespace, tls=tls, rpc_metadata=rpc_metadata,
    )

    # Always register Demo + Demo-Human. dynamic mode also adds a catch-all for any other type.
    workflows = workflows_for_mode(mode)
    served = served_label(mode)
    missing = [t for t in REQUIRED_TYPES if t not in registered_type_names(mode)]
    if missing:
        raise RuntimeError(f"worker does not register required WorkflowTypes: {missing}")

    worker = Worker(
        client,
        task_queue=TASK_QUEUE,
        workflows=workflows,
        activities=[demo_start, demo_work, demo_report, demo_human],
    )
    logging.info(
        "worker polling '%s' @ %s (ns=%s, tls=%s, events=%s, auth.user=%s, auth.admin=%s) [%s]",
        TASK_QUEUE, TARGET, namespace, tls, "OFF" if events == 0 else events,
        token_source("user"), token_source("admin"), served,
    )
    await worker.run()


def check_types() -> None:
    """Print registered WorkflowTypes for both modes; exit non-zero if Demo or Demo-Human is missing."""
    ok = True
    for mode in ("dynamic", "static"):
        names = registered_type_names(mode)
        missing = [t for t in REQUIRED_TYPES if t not in names]
        status = "OK" if not missing else f"MISSING {missing}"
        print(f"mode={mode:8} types={names}  {status}")
        if missing:
            ok = False
    acts = ["DemoStart", "DemoWork", "DemoHuman", "DemoReport"]
    print(f"activities={acts}")
    if not ok:
        sys.exit(1)
    print("ok: Demo and Demo-Human are registered in both modes")


if __name__ == "__main__":
    args = parse_cli()
    apply_auth_cli(args.auth_user, args.auth_admin)
    if args.check:
        check_types()
    else:
        events = apply_events(args.events)
        asyncio.run(main(resolve_mode(args.mode), resolve_namespace(args.namespace), events))
