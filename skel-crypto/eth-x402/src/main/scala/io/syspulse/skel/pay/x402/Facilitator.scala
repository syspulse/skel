package io.syspulse.skel.pay.x402

import scala.util.{Try,Success,Failure}
import scala.concurrent.{Future,ExecutionContext}
import com.typesafe.scalalogging.Logger

import io.syspulse.skel.HTTP

case class VerifyResult(isValid:Boolean, invalidReason:Option[String] = None, payer:Option[String] = None, raw:ujson.Value = ujson.Null)

/**
 * Facilitator HTTP API client (async):
 *   GET  {url}/supported
 *   POST {url}/verify  { x402Version, paymentPayload, paymentRequirements } 
 *   POST {url}/settle  { x402Version, paymentPayload, paymentRequirements }
 */
class FacilitatorClient(url:String,timeout:Long = 30000L)(implicit ec:ExecutionContext) {
  val log = Logger(s"${this}")

  private val base = url.stripSuffix("/")

  private def json(r:HTTP.Resp,op:String):Future[ujson.Value] = {
    Try(ujson.read(r.body)) match {
      case Success(j) if(r.isSuccess || J.get(j,"isValid").isDefined || J.get(j,"success").isDefined) => Future.successful(j)
      case Success(_) => Future.failed(new Exception(s"facilitator ${op}: HTTP ${r.status}: ${r.body.take(512)}"))
      case Failure(e) => Future.failed(new Exception(s"facilitator ${op}: HTTP ${r.status}: invalid response: ${r.body.take(512)}"))
    }
  }

  def supported():Future[ujson.Value] = {
    HTTP.getFull(s"${base}/supported",timeout = timeout).flatMap(json(_,"supported"))
  }

  def body(version:Int,payload:ujson.Value,requirements:ujson.Value):String = 
    ujson.Obj(
      "x402Version" -> version,
      "paymentPayload" -> payload,
      "paymentRequirements" -> requirements
    ).render()

  def verify(version:Int,payload:ujson.Value,requirements:ujson.Value):Future[VerifyResult] = {
    log.info(s"verify: ${base}/verify")
    HTTP.postFull(s"${base}/verify",Some(body(version,payload,requirements)),Seq(("Content-Type","application/json")),timeout)
      .flatMap(json(_,"verify"))
      .map(j => VerifyResult(
        J.bool(j,"isValid").getOrElse(false),
        J.str(j,"invalidReason"),
        J.str(j,"payer"),
        j
      ))
  }

  def settle(version:Int,payload:ujson.Value,requirements:ujson.Value):Future[Settlement] = {
    log.info(s"settle: ${base}/settle")
    HTTP.postFull(s"${base}/settle",Some(body(version,payload,requirements)),Seq(("Content-Type","application/json")),timeout)
      .flatMap(json(_,"settle"))
      .map(Settlement.parse(_))
  }
}
