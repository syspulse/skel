package io.syspulse.skel.wf.ext.syslog

import scala.concurrent.{ExecutionContext, Future}
import scala.util.Try

import com.typesafe.scalalogging.Logger
import spray.json._

import io.syspulse.skel.HTTP
import io.syspulse.skel.config.Configuration
import io.hacken.ext.wf.WorkflowConfig
import io.syspulse.skel.wf.ext.store.WorkflowStore
import io.syspulse.skel.wf.ext.syslog.SyslogRecordJson._

/**
 * Workflow Syslog client. URI schemes:
 *   - `none://`     nop
 *   - `stderr://`   dump the record JSON to stderr
 *   - `http(s)://`  POST the record JSON with `Authorization: Bearer <token>`
 *
 * Submission failure is never fatal: [[emit]] logs a warning and continues.
 */
trait SyslogClient {
  def send(rec: SyslogRecord): Future[Unit]

  def emit(store: WorkflowStore, wconf: WorkflowConfig, op: String, extra: Map[String, Any] = Map.empty,
           tid: Option[Long] = None, pid: Option[Long] = None)
          (implicit ec: ExecutionContext): Future[Unit] = {
    val f = store.getWSchemaOpt(wconf.sid).flatMap { schema =>
      val schemaName = schema.map(_.name).getOrElse {
        SyslogClient.log.warn(s"syslog ${op} WorkflowConfig(${wconf.id}): WorkflowSchema(${wconf.sid}) not found")
        ""
      }
      send(SyslogRecord.of(wconf, op, schemaName, extra, tid, pid))
    }
    f.recover {
      case e =>
        SyslogClient.log.warn(s"syslog ${op} WorkflowConfig(${wconf.id}): ${e.getMessage}", e)
        ()
    }
  }
}

object SyslogNone extends SyslogClient {
  def send(rec: SyslogRecord): Future[Unit] = Future.successful(())
  override def emit(store: WorkflowStore, wconf: WorkflowConfig, op: String, extra: Map[String, Any] = Map.empty,
                    tid: Option[Long] = None, pid: Option[Long] = None)
                   (implicit ec: ExecutionContext): Future[Unit] = Future.successful(())
}

object SyslogStderr extends SyslogClient {
  def send(rec: SyslogRecord): Future[Unit] = Future.fromTry(Try {
    Console.err.println(rec.toJson.compactPrint)
  })
}

class SyslogHttp(url: String, token: String, timeout: Long = 10000L) extends SyslogClient {
  def send(rec: SyslogRecord): Future[Unit] = {
    val body = rec.toJson.compactPrint
    val headers = Seq("Content-Type" -> "application/json") ++
      Option(token).map(_.trim).filter(_.nonEmpty).map(t => "Authorization" -> s"Bearer ${t}").toSeq
    HTTP.post(url, Some(body), headers, timeout).map { rsp =>
      SyslogClient.log.info(s"${rec}: rsp='${rsp}'")
    }(ExecutionContext.global)
  }
}

object SyslogClient {
  val log = Logger(s"${this}")

  val none: SyslogClient = SyslogNone

  def apply(uri: String, auth: String = ""): SyslogClient = {
    val u = Configuration.withEnv(Option(uri).getOrElse("").trim)
    u.split("://").toList match {
      case "none" :: _ | "" :: _ | Nil => SyslogNone
      case "stderr" :: _ => SyslogStderr
      case ("http" | "https") :: _ =>
        if (auth.trim.isEmpty) log.warn(s"syslog HTTP ${u}: empty auth token")
        new SyslogHttp(u, auth)
      case other =>
        log.warn(s"Unknown syslog URI scheme '${other.headOption.getOrElse("")}' (uri='${uri}'), using none://")
        SyslogNone
    }
  }

  /** Parse optional CLI `key=value` / `key:value` tokens into Syslog.obj extras. */
  def parseObj(params: Seq[String]): Map[String, Any] =
    params.iterator.flatMap { p =>
      val eq = p.indexOf('=')
      val col = p.indexOf(':')
      val i =
        if (eq > 0 && (col < 0 || eq < col)) eq
        else if (col > 0) col
        else -1
      if (i > 0) Some(p.substring(0, i) -> (p.substring(i + 1): Any)) else None
    }.toMap

}
