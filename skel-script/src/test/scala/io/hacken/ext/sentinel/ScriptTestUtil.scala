package io.syspulse.skel.script

import scala.concurrent.{Await, Future}
import scala.concurrent.duration._

object ScriptTestUtil {
  def resultOf(data: Map[String, Any]): String =
    data.get("result").map(_.toString).get

  def awaitExec(f: Future[Map[String, Any]], timeout: Duration = 5.seconds): Map[String, Any] =
    Await.result(f, timeout)

  def awaitResult(f: Future[Map[String, Any]], timeout: Duration = 5.seconds): String =
    resultOf(awaitExec(f, timeout))

  def ok(data: Map[String, Any], result: String): Map[String, Any] =
    data + ("result" -> result)
}
