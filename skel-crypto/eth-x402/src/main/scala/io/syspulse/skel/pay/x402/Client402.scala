package io.syspulse.skel.pay.x402

import scala.util.{Try,Success,Failure}
import scala.concurrent.{Future,ExecutionContext}
import com.typesafe.scalalogging.Logger

import akka.http.scaladsl.model.{HttpMethod,HttpMethods}

import io.syspulse.skel.HTTP

case class ClientConfig(
  // chains which client is ready to pay on: "base_sepolia", "base,base_sepolia", "eip155:8453" or "any"
  chain:String = "base_sepolia",
  // protocol version: "auto" (prefer v2), "1", "2"
  x402:String = "auto",
  timeout:Long = 30000L,
)

case class PaidResult(
  response:HTTP.Resp,
  paid:Boolean = false,
  version:Int = 0,
  requirement:Option[PaymentRequirements] = None,
  payer:Option[String] = None,
  payload:Option[ujson.Value] = None,
  settlement:Option[Settlement] = None
)

class PaymentException(msg:String,val response:Option[HTTP.Resp] = None) extends Exception(msg)

/**
 * Async x402 client: 
 *  1. Request resource
 *  2. On HTTP 402 select payment requirements (exact/EVM/EIP-3009), sign `TransferWithAuthorization` 
 *  3. Repeat request with `PAYMENT-SIGNATURE` (v2) / `X-PAYMENT` (v1) header
 *  4. Return response with settlement from `PAYMENT-RESPONSE` / `X-PAYMENT-RESPONSE`
 */
class Client402(config:ClientConfig = ClientConfig())(implicit ec:ExecutionContext) {
  val log = Logger(s"${this}")

  def method(m:String):Try[HttpMethod] = 
    HttpMethods.getForKey(m.trim.toUpperCase).toRight(new IllegalArgumentException(s"unknown HTTP method: '${m}'")).toTry

  def chains:Try[Option[Set[Long]]] = Networks.parseFilter(config.chain)

  /**
   * Requests resource without paying. 
   * Returns response and payment requirements if server responded with 402 
   */
  def probe(url:String,meth:String = "GET",body:Option[String] = None,headers:Seq[(String,String)] = Seq()):Future[(HTTP.Resp,Option[PaymentRequired])] = {
    for {
      m <- Future.fromTry(method(meth))
      r <- HTTP.reqFull(url,m,body,headers,config.timeout)
      pr <- 
        if(r.status == 402) 
          Future.fromTry(PaymentRequired.fromResponse(r,config.x402)).map(Some(_))
        else
          Future.successful(None)
    } yield (r,pr)
  }

  /**
   * Selects payment requirements which client can pay
   * maxAmount - max price in token units (e.g. 0.01 USDC)
   * payTo - pay only to this address
   */
  def select(pr:PaymentRequired,maxAmount:Option[BigDecimal] = None,payTo:Option[String] = None):Try[PaymentRequirements] = {
    for {
      chains <- chains
      r <- {
        val exact = pr.accepts.filter(_.isExactEvm)
        val onChain = exact.filter(a => chains.forall(cc => a.chainId.exists(cc.contains(_))))
        val onPayTo = onChain.filter(a => payTo.forall(_.equalsIgnoreCase(a.payTo)))
        val cheap = onPayTo.filter(a => maxAmount.forall(a.amountDecimal <= _))

        if(pr.accepts.isEmpty)
          Failure(new PaymentException("server did not offer any payment options"))
        else if(exact.isEmpty)
          Failure(new PaymentException(s"no supported payment options (need exact/EVM/EIP-3009): offered: ${pr.accepts.map(a => s"${a.scheme}/${a.network}").mkString(",")}"))
        else if(onChain.isEmpty)
          Failure(new PaymentException(s"no payment options on chain '${config.chain}': offered: ${exact.map(_.network).distinct.mkString(",")}"))
        else if(onPayTo.isEmpty)
          Failure(new PaymentException(s"no payment options to address ${payTo.get}: offered: ${onChain.map(_.payTo).distinct.mkString(",")}"))
        else if(cheap.isEmpty)
          Failure(new PaymentException(s"price ${onPayTo.map(_.amountDecimal).min} exceeds max amount ${maxAmount.get}"))
        else 
          Success(cheap.head)
      }
    } yield r
  }

  /**
   * Creates payment payload (v1: X-PAYMENT, v2: PAYMENT-SIGNATURE) with signed EIP-3009 authorization
   */
  def payload(pr:PaymentRequired,req:PaymentRequirements,wallet:Wallet,url:String,
              now:Long = System.currentTimeMillis() / 1000L):Try[ujson.Value] = {
    for {
      sk <- wallet.sk.toRight(new PaymentException(s"wallet ${wallet.address} cannot sign (address only)")).toTry
      chainId <- req.chainId.toRight(new PaymentException(s"unknown network: ${req.network}")).toTry
      name <- req.tokenName.toRight(new PaymentException("missing extra.name")).toTry
      version <- req.tokenVersion.toRight(new PaymentException("missing extra.version")).toTry
      p <- Try {
        val auth = Eip3009.Authorization(
          from = wallet.address,
          to = req.payTo,
          value = req.amount,
          validAfter = now - 600L,
          validBefore = now + req.maxTimeoutSeconds,
          nonce = Eip3009.randomNonce()
        )
        val sig = Eip3009.sign(sk,auth,name,version,chainId,req.asset)
        val inner = ujson.Obj("signature" -> sig, "authorization" -> auth.toJson)

        if(pr.version >= 2)
          J.mk(
            "x402Version" -> Some(ujson.Num(2)),
            "resource" -> Some(pr.resource.getOrElse(ResourceInfo(url)).toJson),
            "accepted" -> Some(req.accepted),
            "payload" -> Some(inner),
            "extensions" -> pr.extensions
          )
        else 
          J.mk(
            "x402Version" -> Some(ujson.Num(1)),
            "scheme" -> Some(ujson.Str(req.scheme)),
            "network" -> Some(ujson.Str(req.network)),
            "payload" -> Some(inner)
          )
      }
    } yield p
  }

  /**
   * Full x402 flow
   */
  def request(url:String,wallet:Wallet,
              meth:String = "GET",body:Option[String] = None,headers:Seq[(String,String)] = Seq(),
              maxAmount:Option[BigDecimal] = None,payTo:Option[String] = None):Future[PaidResult] = {
    
    for {
      (r0,pr0) <- probe(url,meth,body,headers)
      res <- pr0 match {
        case None => 
          log.info(s"payment not required: ${r0.status}: ${url}")
          Future.successful(PaidResult(r0))

        case Some(pr) =>
          for {
            req <- Future.fromTry(select(pr,maxAmount,payTo))
            _ = log.info(s"payment required: x402=${pr.version}: ${req.amountDecimal} (${req.amount}) ${req.network}: ${req.asset}: payTo=${req.payTo}")
            p <- Future.fromTry(payload(pr,req,wallet,url))
            m <- Future.fromTry(method(meth))
            h = headers :+ ((X402.paymentHeader(pr.version),J.encode64(p)))
            r1 <- HTTP.reqFull(url,m,body,h,config.timeout)
            res <- {
              val settlement = Settlement.fromResponse(r1)
              if(r1.status == 402) {
                val err = PaymentRequired.fromResponse(r1,config.x402).toOption.flatMap(_.error)
                  .orElse(settlement.flatMap(_.errorReason))
                  .getOrElse(r1.body.take(256))
                // payer is the signing wallet. tx (if the facilitator returns one) is the failed settlement transaction
                val detail = Seq(
                  Some(s"payer=${wallet.address}"),
                  Some(s"network=${req.network}"),
                  settlement.flatMap(_.transaction).map(tx => s"tx=${tx}")
                ).flatten.mkString(", ")
                Future.failed(new PaymentException(s"payment rejected: ${err} (${detail})",Some(r1)))
              } 
              else {
                log.info(s"payment accepted: ${r1.status}: settlement=${settlement}")
                Future.successful(PaidResult(r1,true,pr.version,Some(req),Some(wallet.address),Some(p),settlement))
              }
            }
          } yield res
      }
    } yield res
  }
}
