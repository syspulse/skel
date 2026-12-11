package io.syspulse.skel.pay.x402

import scala.util.{Try,Success,Failure}
import scala.concurrent.{Future,ExecutionContext}
import com.typesafe.scalalogging.Logger

import io.syspulse.skel.HTTP

/**
 * x402 resources discovery (Bazaar)
 * 
 * Response format (Coinbase CDP and x402d):
 * {
 *   "x402Version": 2,
 *   "items": [ { "resource": "https://...", "type": "http", "x402Version": 2, "accepts": [ {...} ], "description": "...", "serviceName": "...", "tags": [] } ],
 *   "pagination": { "limit": 20, "offset": 0, "total": 100 }
 * }
 */
class Discovery(endpoint:String, timeout:Long = 30000L)(implicit ec:ExecutionContext) {
  val log = Logger(s"${this}")

  val PAGE_MAX = 100

  def list(limit:Int = 100):Future[Seq[Resource]] = {
    
    def page(offset:Int,acc:Seq[Resource]):Future[Seq[Resource]] = {
      val size = Math.min(limit - acc.size,PAGE_MAX)
      if(size <= 0) 
        Future.successful(acc)
      else {
        val sep = if(endpoint.contains("?")) "&" else "?"
        val url = s"${endpoint}${sep}type=http&limit=${size}&offset=${offset}"
        log.info(s"discovery: ${url}")

        HTTP.getFull(url,Seq(("Accept","application/json")),timeout).flatMap { r =>
          if(!r.isSuccess) 
            Future.failed(new Exception(s"discovery: HTTP ${r.status}: ${url}: ${r.body.take(256)}"))
          else 
            Future.fromTry(Try(ujson.read(r.body))).flatMap { j =>
              val items = J.arr(j,"items").flatMap(Discovery.parseItem(_))
              val total = J.get(j,"pagination").flatMap(J.long(_,"total")).getOrElse(0L)
              val acc1 = acc ++ items
              val next = offset + J.arr(j,"items").size
              if(J.arr(j,"items").isEmpty || next >= total || acc1.size >= limit) 
                Future.successful(acc1.take(limit))
              else 
                page(next,acc1)
            }
        }
      }
    }

    page(0,Seq())
  }

  /** 
   * Resolves service name into resource. Name is matched (case insensitive) with: 
   * - last path segment of resource URL: "service1" for ".../api/v1/x402/service1"
   * - service name
   */
  def resolve(name:String,limit:Int = 100):Future[Resource] = {
    list(limit).flatMap { rr =>
      val n = name.trim.toLowerCase
      rr.find(_.name.toLowerCase == n)
        .orElse(rr.find(_.service.exists(_.toLowerCase == n)))
        .orElse(rr.find(_.url.toLowerCase == n)) match {
          case Some(r) => Future.successful(r)
          case None => Future.failed(new Exception(s"service not found: '${name}' (searched: ${rr.size} resources)"))
        }
    }
  }
}

object Discovery {
  val COINBASE = "https://api.cdp.coinbase.com/platform/v2/x402/discovery/resources"
  val HTTP_PATH = "/api/v1/x402/discovery/resources"

  /**
   * Resolves `--uri` into discovery endpoint:
   *   coinbase://          - Coinbase CDP Bazaar
   *   http://host:port     - x402d (host:port/api/v1/x402/discovery/resources)
   *   http://host/path     - host/path/discovery/resources
   *   http://host/.../resources - as is
   */
  def endpoint(uri:String):Try[String] = {
    val u = uri.trim
    u.split("://",2).toList match {
      case "coinbase" :: _ => Success(COINBASE)
      case ("http" | "https") :: _ =>
        val p = Try(new java.net.URI(u)).map(_.getPath).getOrElse("")
        if(p == null || p.isEmpty || p == "/") Success(u.stripSuffix("/") + HTTP_PATH)
        else if(p.stripSuffix("/").endsWith("/resources")) Success(u)
        else Success(u.stripSuffix("/") + "/discovery/resources")
      case _ => Failure(new IllegalArgumentException(s"unsupported uri: '${uri}': expected coinbase:// or http(s)://"))
    }
  }

  def apply(uri:String,timeout:Long = 30000L)(implicit ec:ExecutionContext):Try[Discovery] = 
    endpoint(uri).map(new Discovery(_,timeout))

  def nameOf(url:String):String = {
    val p = Try(new java.net.URI(url).getPath).getOrElse("")
    val s = Option(p).getOrElse("").split("/").filter(!_.isEmpty).lastOption
    s.getOrElse(Try(new java.net.URI(url).getHost).getOrElse(url))
  }

  def parseItem(v:ujson.Value):Option[Resource] = {
    val version = J.long(v,"x402Version").map(_.toInt).getOrElse(1)
    for {
      url <- J.str(v,"resource")
    } yield {
      val accepts = J.arr(v,"accepts").flatMap(a => PaymentRequirements.parse(a,version).toOption)
      Resource(
        name = nameOf(url),
        url = url,
        version = version,
        accepts = accepts,
        description = J.str(v,"description"),
        service = J.str(v,"serviceName"),
        tags = J.arr(v,"tags").collect { case ujson.Str(s) => s }
      )
    }
  }
}
