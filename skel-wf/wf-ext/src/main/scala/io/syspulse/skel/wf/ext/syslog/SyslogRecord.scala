package io.syspulse.skel.wf.ext.syslog

import scala.util.Try

import spray.json._
import io.syspulse.skel.service.{JsonCommon, JsonMap}
import io.hacken.ext.wf.WorkflowConfig

object SyslogOp {
  val CREATE = "CREATE" // Starting Workflow
  val UPDATE = "UPDATE" // Cancelling Workflow
  val DELETE = "DELETE" // Terminating Workflow
  val TYPE_WORKFLOW = "Workflow"
}

final case class SyslogRecord(
  eid: Int,            // WorkflowConfig.id
  `type`: String,      // always "Workflow"
  op: String,          // CREATE | UPDATE | DELETE
  obj: Map[String, Any],
  tid: Long,
  pid: Long,
)

object SyslogRecord {
  def of(wconf: WorkflowConfig, op: String, schemaName: String, extra: Map[String, Any] = Map.empty,
         tid: Option[Long] = None, pid: Option[Long] = None): SyslogRecord = {
    val obj = Map[String, Any](
      "name"  -> wconf.name,
      "title" -> wconf.title,
      "xid"   -> wconf.xid.getOrElse(""),
      "type"  -> schemaName,
    ) ++ extra
    SyslogRecord(
      eid = wconf.id, 
      `type` = SyslogOp.TYPE_WORKFLOW, 
      op = op, 
      obj = obj,
      tid = tid.orElse(wconf.oid.flatMap(v => Try(v.toLong).toOption)).getOrElse(0L),
      pid = pid.orElse(wconf.pid.flatMap(v => Try(v.toLong).toOption)).getOrElse(0L),
    )
  }
}

object SyslogRecordJson extends JsonCommon {
  implicit val jf_obj: JsonFormat[Map[String, Any]] = JsonMap.mapFormat
  implicit val jf_rec: RootJsonFormat[SyslogRecord] = jsonFormat6(SyslogRecord)
}
