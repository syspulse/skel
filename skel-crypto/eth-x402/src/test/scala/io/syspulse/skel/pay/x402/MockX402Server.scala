package io.syspulse.skel.pay.x402

import scala.util.{Try,Success,Failure}
import scala.concurrent.Await
import scala.concurrent.duration._
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

import akka.actor.ActorSystem
import akka.http.scaladsl.Http
import akka.http.scaladsl.model._
import akka.http.scaladsl.model.headers.RawHeader
import akka.http.scaladsl.server.Directives._
import akka.http.scaladsl.server.Route

import io.syspulse.skel.util.Util

/**
 * In-JVM x402 resource server + mock facilitator for tests (the same protocol as TypeScript x402d)
 * 
 * mode: "1" - v1 only, "2" - v2 only, "both" - v2 header + v1 body
 */
class MockX402Server(
  val mode:String = "2",
  val payTo:String = "0x209693Bc6afc0C5328bA36FaF03C514EF312287C",
  val nets:Seq[Networks.Net] = Seq(Networks.BASE_SEPOLIA),
  val prices:Map[String,BigInt] = Map("service1" -> BigInt(1000), "service2" -> BigInt(10000)),
  val payTos:Map[String,String] = Map(),
) {
  implicit val system:ActorSystem = ActorSystem("mock-x402")
  import system.dispatcher

  @volatile var port:Int = 0
  def url:String = s"http://127.0.0.1:${port}"

  // replay protection (nonce used)
  val nonces = new ConcurrentHashMap[String,String]()
  val settledCount = new AtomicInteger(0)
  val requests = new AtomicInteger(0)
  @volatile var failSettle = false
  @volatile var lastPayment:Option[ujson.Value] = None

  def payToOf(service:String):String = payTos.getOrElse(service,payTo)

  def requirements(service:String,version:Int):Seq[PaymentRequirements] = nets.map { n =>
    PaymentRequirements(
      version = version,
      scheme = "exact",
      network = Networks.networkId(n.chainId,version),
      amount = prices(service),
      asset = n.usdc,
      payTo = payToOf(service),
      maxTimeoutSeconds = 60,
      extra = ujson.Obj("name" -> n.usdcName, "version" -> n.usdcVersion),
      resource = Some(s"${url}/api/v1/x402/${service}"),
      description = Some(s"Mock ${service}"),
      mimeType = Some("application/json")
    )
  }

  def required(service:String,error:Option[String]):HttpResponse = {
    val resource = ResourceInfo(s"${url}/api/v1/x402/${service}",Some(s"Mock ${service}"),Some("application/json"))
    val v2 = PaymentRequired(2,requirements(service,2),error,Some(resource))
    val v1 = PaymentRequired(1,requirements(service,1),error)

    mode match {
      case "1" => 
        HttpResponse(StatusCodes.PaymentRequired,entity = HttpEntity(ContentTypes.`application/json`,v1.toJson.render()))
      case "2" => 
        HttpResponse(StatusCodes.PaymentRequired,
          headers = Seq(RawHeader(X402.HEADER_V2_REQUIRED,J.encode64(v2.toJson))),
          entity = HttpEntity(ContentTypes.`application/json`,"{}"))
      case _ => 
        HttpResponse(StatusCodes.PaymentRequired,
          headers = Seq(RawHeader(X402.HEADER_V2_REQUIRED,J.encode64(v2.toJson))),
          entity = HttpEntity(ContentTypes.`application/json`,v1.toJson.render()))
    }
  }

  // verifies payment payload against requirements. Returns payer
  def verify(version:Int,payload:ujson.Value,service:String):Try[(PaymentRequirements,String)] = Try {
    val inner = J.get(payload,"payload").getOrElse(throw new Exception("missing payload"))
    val sig = J.str(inner,"signature").getOrElse(throw new Exception("missing signature"))
    val auth = Eip3009.Authorization.parse(J.get(inner,"authorization").getOrElse(throw new Exception("missing authorization"))).get

    val reqs = requirements(service,version)
    val req = (if(version >= 2) {
      val acc = J.get(payload,"accepted").getOrElse(throw new Exception("missing accepted"))
      reqs.find(r => J.str(acc,"network").contains(r.network) && J.str(acc,"payTo").exists(_.equalsIgnoreCase(r.payTo)) && J.str(acc,"amount").contains(r.amount.toString))
    } else {
      reqs.find(r => J.str(payload,"network").contains(r.network) && J.str(payload,"scheme").contains(r.scheme))
    }).getOrElse(throw new Exception("unsupported_payment_requirements"))

    val payer = Eip3009.verify(auth,sig,req).get
    if(nonces.containsKey(auth.nonce)) throw new Exception("nonce_already_used")
    (req,payer)
  }

  def settle(payload:ujson.Value,req:PaymentRequirements,payer:String):Settlement = {
    val nonce = J.str(J.get(J.get(payload,"payload").get,"authorization").get,"nonce").get
    if(failSettle) 
      Settlement(false,None,Some(req.network),Some(payer),Some("settlement_failed"))
    else {
      nonces.put(nonce,payer)
      settledCount.incrementAndGet()
      Settlement(true,Some(Util.hex(Eth0.random32())),Some(req.network),Some(payer))
    }
  }

  def paid(service:String):Route = extractRequest { req =>
    requests.incrementAndGet()
    val h2 = req.headers.find(_.is(X402.HEADER_V2_SIGNATURE.toLowerCase)).map(_.value())
    val h1 = req.headers.find(_.is(X402.HEADER_V1_PAYMENT.toLowerCase)).map(_.value())

    h2.orElse(h1) match {
      case None => 
        complete(required(service,Some(if(mode == "1") "X-PAYMENT header is required" else "PAYMENT-SIGNATURE header is required")))

      case Some(h) => 
        val r = for {
          payload <- J.decode64(h)
          version = J.long(payload,"x402Version").map(_.toInt).getOrElse(1)
          rp <- verify(version,payload,service)
        } yield (payload,rp._1,rp._2)

        r match {
          case Failure(e) => 
            complete(required(service,Some(e.getMessage)))
          case Success((payload,req,payer)) => 
            lastPayment = Some(payload)
            val s = settle(payload,req,payer)
            if(!s.success) 
              complete(required(service,s.errorReason))
            else {
              val enc = J.encode64(s.toJson)
              respondWithHeaders(RawHeader(X402.HEADER_V2_RESPONSE,enc),RawHeader(X402.HEADER_V1_RESPONSE,enc)) {
                complete(HttpEntity(ContentTypes.`application/json`,ujson.Obj("service" -> service, "payer" -> payer, "data" -> s"paid content of ${service}").render()))
              }
            }
        }
    }
  }

  def discovery:Route = {
    val items = prices.keys.toSeq.sorted.map { s =>
      ujson.Obj(
        "resource" -> s"${url}/api/v1/x402/${s}",
        "type" -> "http",
        "x402Version" -> 2,
        "accepts" -> ujson.Arr(requirements(s,2).map(_.toJson(2)):_*),
        "description" -> s"Mock ${s}",
        "serviceName" -> s"mock-${s}"
      )
    }
    complete(HttpEntity(ContentTypes.`application/json`,ujson.Obj(
      "x402Version" -> 2,
      "items" -> ujson.Arr(items:_*),
      "pagination" -> ujson.Obj("limit" -> 100, "offset" -> 0, "total" -> items.size)
    ).render()))
  }

  // facilitator
  def facilitator:Route = pathPrefix("facilitator") {
    path("supported") {
      get {
        val kinds = nets.flatMap(n => Seq(
          ujson.Obj("x402Version" -> 1, "scheme" -> "exact", "network" -> n.name),
          ujson.Obj("x402Version" -> 2, "scheme" -> "exact", "network" -> n.caip2)
        ))
        complete(HttpEntity(ContentTypes.`application/json`,ujson.Obj("kinds" -> ujson.Arr(kinds:_*)).render()))
      }
    } ~
    path("verify") {
      post {
        entity(as[String]) { body =>
          val r = Try {
            val j = ujson.read(body)
            val version = J.long(j,"x402Version").map(_.toInt).getOrElse(1)
            val payload = J.get(j,"paymentPayload").get
            val reqJ = J.get(j,"paymentRequirements").get
            val req = PaymentRequirements.parse(reqJ,version).get
            val inner = J.get(payload,"payload").get
            val auth = Eip3009.Authorization.parse(J.get(inner,"authorization").get).get
            Eip3009.verify(auth,J.str(inner,"signature").get,req).get
          }
          val out = r match {
            case Success(payer) => ujson.Obj("isValid" -> true, "payer" -> payer)
            case Failure(e) => ujson.Obj("isValid" -> false, "invalidReason" -> e.getMessage)
          }
          complete(HttpEntity(ContentTypes.`application/json`,out.render()))
        }
      }
    } ~ 
    path("settle") {
      post {
        entity(as[String]) { body =>
          val j = ujson.read(body)
          val payload = J.get(j,"paymentPayload").get
          val version = J.long(j,"x402Version").map(_.toInt).getOrElse(1)
          val req = PaymentRequirements.parse(J.get(j,"paymentRequirements").get,version).get
          val inner = J.get(payload,"payload").get
          val auth = Eip3009.Authorization.parse(J.get(inner,"authorization").get).get
          val s = Eip3009.verify(auth,J.str(inner,"signature").get,req) match {
            case Success(payer) => settle(payload,req,payer)
            case Failure(e) => Settlement(false,None,Some(req.network),None,Some(e.getMessage))
          }
          complete(HttpEntity(ContentTypes.`application/json`,s.toJson.render()))
        }
      }
    }
  }

  val route:Route = 
    pathPrefix("api" / "v1" / "x402") {
      path("discovery" / "resources") { get { discovery } } ~
      path("free") { get { complete(HttpEntity(ContentTypes.`application/json`,"""{"service":"free"}""")) } } ~
      path(Segment) { s => 
        if(prices.contains(s)) paid(s) else complete(StatusCodes.NotFound) 
      }
    } ~ 
    facilitator ~
    path("health") { complete("OK") }

  def start():MockX402Server = {
    val b = Await.result(Http().newServerAt("127.0.0.1",0).bind(route),10.seconds)
    port = b.localAddress.getPort
    this
  }

  def stop():Unit = {
    Await.result(system.terminate(),10.seconds)
  }
}

object Eth0 {
  def random32():Array[Byte] = {
    val b = new Array[Byte](32)
    io.syspulse.skel.crypto.Eth.rnd0.nextBytes(b)
    b
  }
}
