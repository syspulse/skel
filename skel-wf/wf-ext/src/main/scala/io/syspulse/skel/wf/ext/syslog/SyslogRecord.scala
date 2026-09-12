package io.syspulse.skel.wf.ext.syslog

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
  obj: Map[String, Any]
)

object SyslogRecord {
  def of(wconf: WorkflowConfig, op: String, schemaName: String, extra: Map[String, Any] = Map.empty): SyslogRecord = {
    val obj = Map[String, Any](
      "name"  -> wconf.name,
      "title" -> wconf.title,
      "xid"   -> wconf.xid.getOrElse(""),
      "type"  -> schemaName,
    ) ++ extra
    SyslogRecord(eid = wconf.id, `type` = SyslogOp.TYPE_WORKFLOW, op = op, obj = obj)
  }
}

object SyslogRecordJson extends JsonCommon {
  implicit val jf_obj: JsonFormat[Map[String, Any]] = JsonMap.mapFormat
  implicit val jf_rec: RootJsonFormat[SyslogRecord] = jsonFormat4(SyslogRecord)
}
