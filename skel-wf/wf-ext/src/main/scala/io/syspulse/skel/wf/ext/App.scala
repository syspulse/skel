package io.syspulse.skel.wf.ext

import scala.util.{Success, Failure, Try}
import scala.concurrent.{Await, ExecutionContext}
import scala.concurrent.duration._

import io.syspulse.skel
import io.syspulse.skel.config._
import io.syspulse.skel.auth.jwt.AuthJwt

import io.syspulse.skel.wf.ext.store.{WorkflowStore, WorkflowStoreMem, WorkflowStoreDir, WorkflowStoreDB, WorkflowStoreMany, WorkflowRegistry, WorkflowAssembly, WorkflowCopy}
import io.syspulse.skel.wf.ext.server.WorkflowRoutes
import io.syspulse.skel.wf.ext.dsl.AssemblyDSL
import io.syspulse.skel.wf.ext.engine.{Engine, EngineMapper, EngineWorkflow, EngineStatus, WorkflowRuntimeView, TrackMapper}
import io.syspulse.skel.wf.ext.event.ElasticClients
import io.syspulse.skel.uri.ElasticURI
import io.syspulse.skel.wf.ext.syslog.{SyslogClient, SyslogOp}
import io.hacken.ext.wf.{WorkflowConfig, WorkflowSchema, WorkflowStatus}
import io.hacken.ext.detector.DetectorConfig

case class Config(
  host: String = "0.0.0.0",
  port: Int = 8080,
  uri: String = "/api/v1/wf/ext",

  datastore: String = "mem://",
  datastore2: String = "",     // --datastore2 : destination store for `copy`

  // Assembly DSL options
  wid: Option[Int] = None,    // --wid : WorkflowSchema id (default: next, starting at 0)
  wn: Option[String] = None,  // --wn  : WorkflowSchema name (default: random)

  // Engine options
  engine: Option[String] = None, // --engine : Engine URI (e.g. temporal://127.0.0.1:7233/default)
  ns: Option[String] = None,     // --ns     : Engine namespace override (e.g. default, '*')
  poll: Long = 3000,          // --poll: assembly-track polling interval in msec (def: 3000)
  tq: Option[String] = None,  // --tq  : Task queue override
  reason: Option[String] = None, // --reason : reason forwarded to the Engine on stop/cancel
  engineUrl:Option[String] = None, // --engine-url : Engine link to access Workflow (can be different from --engine)

  // Auth / permissions (JWT), mirrors skel-explain
  jwtUri: String = "hs512://",
  ownerAttr: String = "tenantId",          // JWT claim carrying the owner id (matched against WorkflowConfig.oid)
  rolesAttr: String = "groups[].",        // JWT claim path carrying roles
  serviceRole: String = "extractor-service",
  adminRole: String = "extractor-admin",
  permissions: String = "user",           // permissions mode: user | strict | <other>

  timeout: Long = 30000, // --timeout : Timeout for Engine operations

  elasticUri: String = "es://", // --elasticUri : OpenSearch URI (es://, ess://, http://, https://). Default index detector-alert-search

  syslogUri: String = "none://", // --syslog.uri : none:// | stderr:// | http(s)://
  syslogAuth: String = "file://ACCESS_TOKEN_DEV_ADMIN", // --syslog.auth : file://path | raw token

  cmd: String = "server",
  params: Seq[String] = Seq(),
)

object App extends skel.Server {

  def syslogAuth(uri: String): String = uri.split("://").toList match {
    case "file" :: path :: Nil => os.read(os.Path(path, os.pwd)).trim
    case _ => uri
  }

  // Known CLI commands. The shared arg parser only recognises a command when it is the
  // first non-option token, so we hoist it to the front - this lets options precede the
  // command (e.g. `--engine=temporal:// link <rid> <pipeline>` as in the requirements).
  private val KNOWN_CMDS = Set("server", "schema", "assembly", "link", "assembly-track", "runtime-get", "setup0", "start-schema", "stop", "cancel", "signal", "copy", "syslog")

  // Commands that take an Assembly DSL pipeline (which contains `->` tokens and spaces).
  private val DSL_CMDS = Set("schema", "assembly", "link", "assembly-track")

  /** A token that the arg parser treats as an option: `-x` / `--name[=..]`. `->` is NOT an option. */
  private def isOption(tok: String): Boolean = tok.matches("^-{1,2}[A-Za-z].*")

  /**
   * Normalize argv before handing it to the shared arg parser:
   *   1. hoist the command token to the front (so options may precede it);
   *   2. for DSL commands, merge the split pipeline tokens back into a SINGLE param.
   *
   * `run-app.sh` forwards args unquoted, so a quoted pipeline like '[PoO] -> [PoR]' arrives
   * word-split as `[PoO] -> [PoR]`; without step 2 the bare `->` tokens are rejected as
   * unknown options. link keeps its first param (runtimeId) separate.
   */
  private def preprocess(argv: Array[String]): Array[String] = {
    val idx = argv.indexWhere(KNOWN_CMDS.contains)
    if (idx < 0) return argv
    val cmd  = argv(idx)
    val rest = (argv.take(idx) ++ argv.drop(idx + 1)).toSeq
    if (!DSL_CMDS.contains(cmd)) return (cmd +: rest).toArray

    val (opts, params) = rest.partition(isOption)
    val mergedParams = cmd match {
      case "link" | "assembly-track" => params.toList match {
        case rid :: Nil        => Seq(rid)
        case rid :: pipeline   => Seq(rid, pipeline.mkString(" "))
        case Nil               => Seq()
      }
      case _ => if (params.isEmpty) Seq() else Seq(params.mkString(" "))
    }
    (cmd +: (opts ++ mergedParams)).toArray
  }

  // ANSI colors are a RENDERING concern only (App command output) - never stored on model fields.
  // Map a runtime status to an ANSI (foreground;background) code. Dark grey foreground
  // (256-color palette) is used on light backgrounds where black is hard to read.
  private val DARK_GREY = "38;5;238"
  private val statusAnsi: Map[String, String] = Map(
    //                         fg;bg
    WorkflowStatus.STARTING       -> "97;46",            // white on cyan (start initiated, not yet visible)
    EngineStatus.RUNNING          -> "97;44",            // white on blue
    WorkflowStatus.RUNNING_RETRY  -> "97;44",            // white on blue (retrying; not a failure)
    WorkflowStatus.RUNNING_FAILED -> "97;48;5;208",     // white on orange (running, a task has failed / no workers)
    EngineStatus.COMPLETED  -> s"${DARK_GREY};42", // dark grey on green
    EngineStatus.FAILED     -> "97;41",            // white on red
    EngineStatus.TERMINATED -> s"${DARK_GREY};43", // dark grey on yellow
    EngineStatus.CANCELED   -> s"${DARK_GREY};47", // dark grey on white
  )

  /** Wrap `text` in ANSI color codes for a runtime status (no-op when the status has no color). */
  def colorize(text: String, status: String): String = statusAnsi.get(status) match {
    case Some(code) => s"\u001b[${code}m${text}${Console.RESET}"
    case None           => text
  }

  def main(argv: Array[String]): Unit = {
    val args = preprocess(argv)
    log.info(s"args: '${args.mkString(",")}'")
    implicit val ec: ExecutionContext = ExecutionContext.global

    val d = Config()
    val c = Configuration.withPriority(Seq(
      new ConfigurationAkka,
      new ConfigurationProp,
      new ConfigurationEnv,
      new ConfigurationArgs(args, "wf-ext", "",
        ArgString('h', "http.host", s"listen host (def: ${d.host})"),
        ArgInt('p', "http.port", s"listen port (def: ${d.port})"),
        ArgString('u', "http.uri", s"api uri (def: ${d.uri})"),

        ArgString('d', "datastore", s"Datastore [mem://,dir://] (def: ${d.datastore})"),
        ArgString('_', "datastore2", s"Destination datastore for copy [mem://,dir://,postgres://] (def: none)"),

        ArgString('_', "wid", s"WorkflowSchema id for schema/assembly (def: next id, starts at 0)"),
        ArgString('_', "wn", s"WorkflowSchema name for schema/assembly (def: random)"),

        ArgString('_', "engine.uri", s"Engine URI (e.g. temporal://127.0.0.1:7233/default)"),
        ArgString('_', "engine.url", s"Engine URL to access Workflow in Engine UI"),
        ArgString('_', "ns", s"Engine namespace override (e.g. default, '*' for all)"),
        ArgLong('_', "poll", s"assembly-track polling interval in msec (def: ${d.poll})"),
        ArgString('_', "tq", s"Task queue override"),
        ArgString('_', "reason", s"Reason forwarded to the Engine on stop/cancel"),

        ArgString('_', "jwt.uri", s"JWT Uri [hs512://secret,rs512://pk/key] (def: ${d.jwtUri})"),
        ArgString('_', "owner.attr", s"Owner attribute in JWT (def: ${d.ownerAttr})"),
        ArgString('_', "service.role", s"Service role in JWT (def: ${d.serviceRole})"),
        ArgString('_', "admin.role", s"Admin role in JWT (def: ${d.adminRole})"),
        ArgString('_', "permissions", s"Permissions mode (def: ${d.permissions})"),
        ArgString('_', "roles.attr", s"Roles attribute in JWT (def: ${d.rolesAttr})"),

        ArgLong('_', "timeout", s"Timeout for Engine operations (def: ${d.timeout})"),

        ArgString('_', "elastic.uri", s"OpenSearch URI [es://,ess://,http://,https://] (def: ${d.elasticUri}; index defaults to detector-alert-search)"),

        ArgString('_', "syslog.uri", s"Workflow Syslog URI [none://,stderr://,http(s)://] (def: ${d.syslogUri})"),
        ArgString('_', "syslog.auth", s"Workflow Syslog auth [file://path, token] (def: ${d.syslogAuth})"),

        ArgCmd("server", s"Start Workflow REST server"),
        ArgCmd("schema", s"Create a WorkflowSchema from an Assembly DSL pipeline (param: pipeline)"),
        ArgCmd("assembly", s"Create a WorkflowConfig (+ WorkflowSchema) from an Assembly DSL pipeline (param: pipeline)"),
        ArgCmd("link", s"Build a WorkflowConfig from DSL referencing EXISTING DetectorConfigs by name (latest version) and link it to an Engine runtime; creates no Detectors (params: <runtimeId> <pipeline>)"),
        ArgCmd("assembly-track", s"assembly + poll the Engine runtime, rendering topology + step statuses (params: <runtimeId> <pipeline>)"),
        ArgCmd("runtime-get", s"Get Engine runtime workflow(s) (param: optional <runtimeId>); requires --engine"),
        ArgCmd("setup0", s"Bootstrap the default placement in the datastore: project id=0 + contract id=0 (for contractId=0 DetectorConfigs)"),
        ArgCmd("start-schema", s"Create a WorkflowConfig from a WorkflowSchema and start an Engine (Temporal) execution (WorkflowType == schema.name, WorkflowId == [wid]|config.title|name); sets xid=RunId (params: <schemaId> [wid], --tq <taskQueue>); requires --engine"),
        ArgCmd("stop", s"Stop (terminate) a WorkflowConfig's running Engine workflow -> status=TERMINATED (param: <configId>, --reason <reason>); requires --engine"),
        ArgCmd("cancel", s"Cancel (request-cancel) a WorkflowConfig's running Engine workflow -> status=CANCELED (param: <configId>, --reason <reason>); requires --engine"),
        ArgCmd("signal", s"Signal a WorkflowConfig's running Engine workflow (params: <configId> [signalName=CONTINUE] [payloadJson]); requires --engine"),
        ArgCmd("copy", s"Copy from --datastore <src> to --datastore2 <dst> (params: <type> [id]; type: all | WorkflowSchema | WorkflowConfig | DetectorSchema | DetectorConfig)"),
        ArgCmd("syslog", s"Send a Workflow Syslog record (params: <op> <configId> [tid=N] [pid=N] [key=value ...]; op: CREATE|UPDATE|DELETE)"),

        ArgParam("<params>", "DSL pipeline, e.g. 'Detector.a -> Detector.b -> Detector.c'"),
        ArgLogging(),
        ArgConfig(),
      ).withExit(1)
    )).withLogging()

    val config = Config(
      host = c.getString("http.host").getOrElse(d.host),
      port = c.getInt("http.port").getOrElse(d.port),
      uri = c.getString("http.uri").getOrElse(d.uri),

      datastore = c.getString("datastore").getOrElse(d.datastore),
      datastore2 = c.getString("datastore2").getOrElse(d.datastore2),

      wid = c.getString("wid").map(_.toInt),
      wn = c.getString("wn"),      
      engine = c.getString("engine.uri").filter(_.nonEmpty),
      engineUrl = c.getString("engine.url").filter(_.nonEmpty),
      ns = c.getString("ns").filter(_.nonEmpty),
      poll = c.getLong("poll").getOrElse(d.poll),
      tq = c.getString("tq").filter(_.nonEmpty),
      reason = c.getString("reason").filter(_.nonEmpty),

      jwtUri = c.getString("jwt.uri").getOrElse(d.jwtUri),
      ownerAttr = c.getString("owner.attr").getOrElse(d.ownerAttr),
      serviceRole = c.getString("service.role").getOrElse(d.serviceRole).stripPrefix("'").stripSuffix("'"),
      adminRole = c.getString("admin.role").getOrElse(d.adminRole).stripPrefix("'").stripSuffix("'"),
      permissions = c.getString("permissions").getOrElse(d.permissions),
      rolesAttr = c.getString("roles.attr").getOrElse(d.rolesAttr),

      timeout = c.getLong("timeout").getOrElse(d.timeout),

      elasticUri = c.getString("elastic.uri").getOrElse(d.elasticUri),

      syslogUri = c.getString("syslog.uri").getOrElse(d.syslogUri),
      syslogAuth = c.getString("syslog.auth").getOrElse(d.syslogAuth),

      cmd = c.getCmd().getOrElse(d.cmd),
      params = c.getParams(),
    )

    log.info(s"Config: ${config}")

    // initialize the JWT verifier used by the route authorizers (no-op if blank)
    if (!config.jwtUri.isBlank) AuthJwt(config.jwtUri)

    def getStore(uri: String): WorkflowStore = uri.split("://").toList match {
      case "mem" :: Nil | "cache" :: Nil => new WorkflowStoreMem()
      case "dir" :: Nil                  => new WorkflowStoreDir("store/")
      case "dir" :: dir :: Nil           => new WorkflowStoreDir(dir)
      case "postgres" :: Nil             => new WorkflowStoreDB(c, "postgres://postgres")
      case "postgres" :: db :: Nil       => new WorkflowStoreDB(c, s"postgres://${db}")
      case "jdbc" :: _                   => new WorkflowStoreDB(c, uri)
      // many://a,b,c -> fold over the sub-stores, first success wins (fail only if all fail)
      case "many" :: _                   => WorkflowStoreMany.resolve(uri, getStore)
      case _ =>
        Console.err.println(s"Unknown datastore: '${uri}', using mem://")
        new WorkflowStoreMem()
    }

    val store = getStore(config.datastore)

    // Engine URI: explicit --engine, or defaulted to temporal:// for the engine-only commands.
    def engineUri(default: String = "temporal://"): String = config.engine.getOrElse(default)
    def newEngine(): Engine = Engine(engineUri(), config.engineUrl)

    val engine = newEngine()
    val syslog = SyslogClient(config.syslogUri,
      if (config.syslogUri.startsWith("http")) syslogAuth(config.syslogAuth) else "")

    // Render an EngineWorkflow tree for CLI output.
    def renderWorkflow(w: EngineWorkflow, indent: String = ""): String = {
      val times = (w.startedAt.map(t => s" start=${t}").getOrElse("")) + (w.closedAt.map(t => s" close=${t}").getOrElse(""))
      val head = s"${indent}${colorize(s"[${w.status}]", w.status)} ${w.name} wid=${w.id} rid=${w.runtimeId} ns=${w.namespace}${times}"
      val acts = w.activities.map(a => s"${indent}  - ${colorize(s"(${a.status})", a.status)} ${a.kind} ${a.name} id=${a.id}").mkString("\n")
      val kids = w.children.map(child => renderWorkflow(child, indent + "  ")).mkString("\n")
      Seq(head, acts, kids).filter(_.nonEmpty).mkString("\n")
    }

    // Resolve cid -> DetectorConfig for a wconf's graph nodes (for status correlation by name).
    def loadDConfs(wconf: WorkflowConfig): scala.concurrent.Future[Map[Int, DetectorConfig]] = {
      val cids = wconf.graph.nodes.values.flatMap(_.cid).toSet.toSeq
      scala.concurrent.Future.sequence(cids.map(id => store.getDConf(id).map(_.map(id -> _))))
        .map(_.flatten.toMap)
    }

    def ts(): String = System.currentTimeMillis().toString

    // Render one tracking poll as a SINGLE line:
    //   {WorkflowConfig.name},{WorkflowConfig.xid},{WorkflowConfig.status}: [{step.name},{step.status}] -> ...
    // Only the `status` tokens are colored.
    def renderTrack(wconf: WorkflowConfig, view: WorkflowRuntimeView): String = {
      val steps = view.steps.map(s => s"[${s.name},${colorize(s.status, s.status)}]").mkString(" -> ")
      s"${ts()}: [${wconf.name},${wconf.xid.getOrElse("")},${colorize(view.status, view.status)}]: ${steps}"
    }

    val r = config.cmd match {
      case "server" =>
        Console.err.println(s"Store: ${store}")
        Console.err.println(s"Engine: ${engineUri()}${config.engineUrl.map(u => s" url=${u}").getOrElse("")}")
        
        val elasticUri = ElasticURI(config.elasticUri)
        val elastic = ElasticClients.connect(elasticUri)
        val elasticIndex = ElasticClients.resolveIndex(elasticUri)
        Console.err.println(s"Elastic: ${elasticUri.url} index=${elasticIndex}")
        Console.err.println(s"Syslog: ${config.syslogUri}")

        // --engine URI (default temporal://); --engine.url is the optional HTTPS panel base.
        // skel Server.parseUriPath only uses 3 path segments (api/v1/wf) for the prefix and drops
        // the 4th ("ext"), so re-add it via Routeable.withSuffix -> /api/v1/wf/ext/{schema,config,graf,engine,event}
        run(config.host, config.port, config.uri, c,
          Seq(
            (WorkflowRegistry(store, engine, elastic, elasticIndex, syslog), "WorkflowRegistry", (actor, ac) => new WorkflowRoutes(actor, engine)(ac, config).withSuffix("ext"))
          )
        )
        s"Server: http://${config.host}:${config.port}${config.uri}"

      case "setup0" =>
        Try(Await.result(store.setup0(), 30.seconds)) match {
          case Success(_) => "setup0: default placement ready (project id=0, contract id=0)"
          case Failure(e) => s"Failed setup0: ${e.getMessage}"
        }

      case "schema" =>
        val pipeline = AssemblyDSL.normalizePipeline(config.params.mkString(" "))
        val f = AssemblyDSL.buildSchema(pipeline, store, config.wid, config.wn)
        Try(Await.result(f, 30.seconds)) match {
          case Success(res) =>
            s"WorkflowSchema created: id=${res.schema.id}, name='${res.schema.name}', " +
              s"nodes=${res.schema.graph.nodes.size}, links=${res.schema.graph.links.size}, " +
              s"DetectorSchemas=${res.detectorSchemas.map(dschema => s"${dschema.id}:${dschema.name}").mkString(",")}"
          case Failure(e) => s"Failed to create WorkflowSchema: ${e.getMessage}"
        }

      case "assembly" =>
        val pipeline = AssemblyDSL.normalizePipeline(config.params.mkString(" "))
        val f = AssemblyDSL.assembly(pipeline, store, config.wid, config.wn)
        Try(Await.result(f, 30.seconds)) match {
          case Success(res) =>
            s"WorkflowConfig assembled: configId=${res.config.map(_.id).getOrElse(-1)}, schemaId=${res.schema.id}, " +
              s"name='${res.schema.name}', nodes=${res.schema.graph.nodes.size}, links=${res.schema.graph.links.size}, " +
              s"DetectorSchemas=[${res.detectorSchemas.map(dschema => s"${dschema.id}:${dschema.name}").mkString(",")}], " +
              s"DetectorConfigs=[${res.detectorConfigs.map(dconf => s"${dconf.id}:${dconf.name}").mkString(",")}]"
          case Failure(e) => s"Failed to assembly WorkflowConfig: ${e.getMessage}"
        }

      case "runtime-get" =>
        
        try {
          val out = config.params.headOption match {
            case Some(runtimeId) =>
              // single runtime instance, fully expanded (activities + child workflows)
              Await.result(engine.getRuntime(config.ns, runtimeId), 60.seconds) match {
                case Some(w) => s"Runtime ${runtimeId}:\n${renderWorkflow(w)}"
                case None    => s"Runtime not found: ${runtimeId} (ns=${config.ns})"
              }
            case None =>
              // all runtimes (summary)
              val ws = Await.result(engine.getRuntimes(config.ns), 60.seconds)
              s"Runtimes (${ws.size}):\n" + ws.map(w => s"  ${colorize(s"[${w.status}]", w.status)} ${w.name} wid=${w.id} rid=${w.runtimeId} ns=${w.namespace}").mkString("\n")
          }
          out
        } catch {
          case e: Exception => s"Failed runtime-get: ${e.getMessage}"
        } finally engine.close()

      case "link" =>
        config.params.toList match {
          case id :: rest if rest.nonEmpty =>
            //val engine = newEngine()
            try {
              // link references EXISTING DetectorConfigs by name (latest version) - creates no Detector*
              val f = WorkflowAssembly.linkFromTemporal(id, rest.mkString(" "), engine, store, config.ns, config.wid, config.wn)
              Try(Await.result(f, 60.seconds)) match {
                case Success(wconf) =>
                  log.info(wconf.toString)
                  s"WorkflowConfig linked: configId=${wconf.id}, xid=${wconf.xid.getOrElse("")}, " +
                    s"name='${wconf.name}', nodes=${wconf.graph.nodes.size}, links=${wconf.graph.links.size}"
                case Failure(e) => s"Failed link: ${e.getMessage}"
              }
            } finally engine.close()
          case _ =>
            s"Usage: link <workflowId|runtimeId> <pipeline>  (e.g. link 019e7473-... '[PoO] -> [PoR] -> [Report]')"
        }

      case "assembly-track" =>
        config.params.toList match {
          case id :: rest if rest.nonEmpty =>
            // val engine = newEngine()
            // modular resolution: UUID -> track a fixed run (RunId); else -> track latest run of a WorkflowId
            val mapper = TrackMapper.of(id)
            try {
              // assembly + bind to the resolved runtime (same shared logic as /temporal/assembly)
              Try(Await.result(WorkflowAssembly.assemblyFromTemporal(id, rest.mkString(" "), engine, store, config.ns, config.wid, config.wn), 60.seconds)) match {
                case Success(wconf0) =>
                  var wconf = wconf0
                  val dconfs = Await.result(loadDConfs(wconf), 30.seconds)
                  Console.err.println(s"Tracking by ${mapper.kind}=${mapper.key} configId=${wconf.id} poll=${config.poll}ms")
                  // poll indefinitely, one status line per poll
                  while (true) {
                    Try(Await.result(mapper.resolve(engine, config.ns), 60.seconds)) match {
                      case Success(Some(w)) =>
                        // re-bind when the runtime changed (e.g. WorkflowId restart -> new RunId/xid)
                        if (!WorkflowAssembly.isBound(wconf, w)) {
                          wconf = WorkflowAssembly.bind(wconf, w)
                          Await.result(store.addWConf(wconf), 30.seconds)
                          log.info(wconf.toString)
                        }
                        Console.out.println(renderTrack(wconf, EngineMapper.map(w, Some(wconf), dconfs)))
                      case Success(None) =>
                        Console.out.println(s"${ts()}: [${wconf.name},${wconf.xid.getOrElse(mapper.key)},${EngineStatus.UNKNOWN}]: (Workflow Runtime not found)")
                      case Failure(e) =>
                        Console.out.println(s"${ts()}: [${wconf.name},${wconf.xid.getOrElse(mapper.key)},${EngineStatus.UNKNOWN}]: (poll error: ${e.getMessage})")
                    }
                    Thread.sleep(config.poll)
                  }
                  ""
                case Failure(e) => s"Failed assembly-track: ${e.getMessage}"
              }
            } finally engine.close()
          case _ =>
            s"Usage: assembly-track <workflowId|runtimeId> <pipeline>  " +
              "(e.g. assembly-track PoR-DefaultProject-... '[ProofOfOwnership] -> [ProofOfReserve] -> [Report] -> [Commit]')"
        }

      case "start-schema" =>
        config.params.toList match {
          case idStr :: rest =>
            //val engine = newEngine()
            try {
              // create a WorkflowConfig FROM the schema, then start it (WorkflowType == schema.name,
              // WorkflowId == <wid>|config.title|name); payload = meta.input_data view else meta.input
              val widOverride = rest.headOption.filter(_.nonEmpty)
              val f = for {
                wconf  <- store.createWConfFromWSchema(idStr.toInt)
                tq      = config.tq.getOrElse(WorkflowAssembly.DEFAULT_TASK_QUEUE)
                saved  <- WorkflowRegistry.startWithResolvedInput(store, engine, wconf, None, tq, config.ns, widOverride, syslog)
              } yield saved
              Try(Await.result(f, config.timeout.millis)) match {
                case Success(wconf) if wconf.status == WorkflowStatus.FAILED =>
                  s"Failed start-schema: id=${wconf.id} status=FAILED err=${wconf.meta.flatMap(_.get("err")).getOrElse("")}"
                case Success(wconf) =>
                  s"Started WorkflowConfig: id=${wconf.id}, name='${wconf.name}', schema=${wconf.sid}, " +
                    s"wid=${wconf.meta.flatMap(_.get("wid")).getOrElse("")}, xid=${wconf.xid.getOrElse("")}"
                case Failure(e) => s"Failed start-schema: ${e.getMessage}"
              }
            } finally engine.close()
          case _ =>
            s"Usage: start-schema <schemaId> [wid] (--tq <taskQueue>)  (requires --engine=temporal://...)"
        }

      case "stop" | "cancel" =>
        config.params.headOption match {
          case Some(idStr) =>
            //val engine = newEngine()
            try {
              val f = store.getWConf(idStr.toInt).flatMap { wconf =>
                if (config.cmd == "stop") WorkflowAssembly.stop(wconf, engine, store, config.reason, config.ns, syslog)
                else                      WorkflowAssembly.cancel(wconf, engine, store, config.reason, config.ns, syslog)
              }
              Try(Await.result(f, config.timeout.millis)) match {
                case Success(wconf) => s"${config.cmd}: WorkflowConfig id=${wconf.id}, name='${wconf.name}', xid=${wconf.xid.getOrElse("")} -> status=${wconf.status}"
                case Failure(e) => s"Failed ${config.cmd}: ${e.getMessage}"
              }
            } finally engine.close()
          case None =>
            s"Usage: ${config.cmd} <configId> (--reason <reason>)  (requires --engine=temporal://...)"
        }

      case "signal" =>
        config.params.toList match {
          case idStr :: rest =>
            val sigName = rest.headOption.map(_.trim).filter(_.nonEmpty).getOrElse("CONTINUE")
            val payload = rest.drop(1) match { case Nil => None; case ps => Some(ps.mkString(" ")) }
            //val engine = newEngine()
            try {
              val f = store.getWConf(idStr.toInt).flatMap(wconf => WorkflowAssembly.signal(wconf, engine, store, sigName, payload, config.ns))
              Try(Await.result(f, config.timeout.millis)) match {
                case Success(wconf) => s"signal: WorkflowConfig id=${wconf.id}, name='${wconf.name}', xid=${wconf.xid.getOrElse("")} <- signal='${sigName}' sent"
                case Failure(e)     => s"Failed signal: ${e.getMessage}"
              }
            } finally engine.close()
          case _ =>
            s"Usage: signal <configId> [signalName=CONTINUE] [payloadJson]  (requires --engine=temporal://...)"
        }

      case "copy" =>
        if (config.datastore2.isBlank) {
          s"copy requires --datastore2=<uri> (destination)"
        } else {
          val store2 = getStore(config.datastore2)
          Console.err.println(s"Copy: ${config.datastore} -> ${config.datastore2}")
          config.params.toList match {
            case typ :: Nil =>
              Try(Await.result(WorkflowCopy(store, store2, typ, None), config.timeout.millis)) match {
                case Success(r) => r.summary
                case Failure(e) => s"Failed copy: ${e.getMessage}"
              }
            case typ :: _ if typ.equalsIgnoreCase("all") =>
              s"copy all does not take an id"
            case typ :: idStr :: Nil =>
              Try(idStr.toInt).toOption match {
                case Some(id) =>
                  Try(Await.result(WorkflowCopy(store, store2, typ, Some(id)), config.timeout.millis)) match {
                    case Success(r) => r.summary
                    case Failure(e) => s"Failed copy: ${e.getMessage}"
                  }
                case None => s"Invalid id: '${idStr}'"
              }
            case _ =>
              s"copy: missing <type> [id]"
          }
        }

      case "syslog" =>
        
        def parseArgs(params: Seq[String]): (Map[String, Any], Option[Long], Option[Long]) = {
          val kv = SyslogClient.parseObj(params)
          def lng(k: String): Option[Long] = kv.get(k).flatMap(v => Try(v.toString.toLong).toOption)
          (kv - "tid" - "pid", lng("tid"), lng("pid"))
        }

        config.params.toList match {
          case op :: id :: extra if op.trim.nonEmpty =>
            val (kv, tid, pid) = parseArgs(extra)
            val f = store.getWConf(id.toInt).flatMap(wconf => syslog.emit(store, wconf, op.trim.toUpperCase, kv, tid, pid))
            Try(Await.result(f, config.timeout.millis)) match {
              case Success(slog) => s"Syslog: ${slog}"
              case Failure(e) => throw e
            }
          case _ =>
            s"Usage: syslog <op> <configId> [tid=N] [pid=N] [key=value ...]  (op: ${SyslogOp.CREATE}|${SyslogOp.UPDATE}|${SyslogOp.DELETE})"
        }

      case x =>
        s"Unknown command: '${x}'"
    }

    Console.out.println(s"${r}")
  }
}
