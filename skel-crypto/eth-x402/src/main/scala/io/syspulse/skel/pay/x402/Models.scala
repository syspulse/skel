package io.syspulse.skel.pay.x402

import scala.util.{Try,Success,Failure}
import java.util.Base64
import java.nio.charset.StandardCharsets

import io.syspulse.skel.HTTP

/** Small helpers for dynamic JSON (x402 v1 and v2 differ in field names, so schema is handled dynamically) */
object J {
  def obj(v:ujson.Value):Option[ujson.Obj] = v match {
    case o:ujson.Obj => Some(o)
    case _ => None
  }

  def get(v:ujson.Value,k:String):Option[ujson.Value] = obj(v).flatMap(_.obj.get(k)).filter(_ != ujson.Null)

  def str(v:ujson.Value,k:String):Option[String] = get(v,k).flatMap {
    case ujson.Str(s) => Some(s)
    case ujson.Num(n) => Some(BigDecimal(n).toBigInt.toString)
    case ujson.Bool(b) => Some(b.toString)
    case _ => None
  }

  def long(v:ujson.Value,k:String):Option[Long] = get(v,k).flatMap {
    case ujson.Num(n) => Some(n.toLong)
    case ujson.Str(s) => Try(s.toLong).toOption
    case _ => None
  }

  def bool(v:ujson.Value,k:String):Option[Boolean] = get(v,k).flatMap {
    case ujson.Bool(b) => Some(b)
    case ujson.Str(s) => Try(s.toBoolean).toOption
    case _ => None
  }

  def arr(v:ujson.Value,k:String):Seq[ujson.Value] = get(v,k).map {
    case a:ujson.Arr => a.arr.toSeq
    case _ => Seq()
  }.getOrElse(Seq())

  def mk(kv:(String,Option[ujson.Value])*):ujson.Obj = 
    ujson.Obj.from(kv.collect { case (k,Some(v)) => (k,v) })

  def s(v:Option[String]):Option[ujson.Value] = v.map(ujson.Str(_))

  def encode64(json:ujson.Value):String = 
    Base64.getEncoder.encodeToString(json.render().getBytes(StandardCharsets.UTF_8))

  def decode64(b64:String):Try[ujson.Value] = Try {
    val b = b64.trim
    val bytes = Try(Base64.getDecoder.decode(b)).getOrElse(Base64.getUrlDecoder.decode(b))
    ujson.read(new String(bytes,StandardCharsets.UTF_8))
  }
}

/**
 * Payment requirements: one of `accepts[]` of the 402 response
 * 
 * v1: { scheme, network: "base-sepolia", maxAmountRequired, resource, description, mimeType, payTo, maxTimeoutSeconds, asset, extra }
 * v2: { scheme, network: "eip155:84532", amount, asset, payTo, maxTimeoutSeconds, extra }
 */
case class PaymentRequirements(
  version:Int,
  scheme:String,
  network:String,
  amount:BigInt,
  asset:String,
  payTo:String,
  maxTimeoutSeconds:Long = 60L,
  extra:ujson.Value = ujson.Obj(),
  resource:Option[String] = None,
  description:Option[String] = None,
  mimeType:Option[String] = None,
  // original JSON (echoed back in v2 `accepted`)
  raw:ujson.Value = ujson.Null
) {
  def chainId:Option[Long] = Networks.chainId(network)
  def extraStr(k:String):Option[String] = J.str(extra,k)

  def tokenName:Option[String] = extraStr("name")
  def tokenVersion:Option[String] = extraStr("version")
  def decimals:Int = J.long(extra,"decimals").map(_.toInt).getOrElse(6)

  def isEvm:Boolean = chainId.isDefined && asset.startsWith("0x") && asset.length == 42 
  
  // EIP-3009 (transferWithAuthorization) is the default transfer method for the exact EVM scheme
  def isEip3009:Boolean = extraStr("assetTransferMethod").forall(_ == "eip3009") && 
                          tokenName.isDefined && tokenVersion.isDefined

  def isExactEvm:Boolean = scheme == "exact" && isEvm && isEip3009

  // amount in token units (e.g. USDC)
  def amountDecimal:BigDecimal = BigDecimal(amount) / BigDecimal(BigInt(10).pow(decimals))

  def toJson(version:Int = this.version):ujson.Value = 
    if(version >= 2)
      J.mk(
        "scheme" -> Some(ujson.Str(scheme)),
        "network" -> Some(ujson.Str(chainId.map(Networks.networkId(_,2)).getOrElse(network))),
        "amount" -> Some(ujson.Str(amount.toString)),
        "asset" -> Some(ujson.Str(asset)),
        "payTo" -> Some(ujson.Str(payTo)),
        "maxTimeoutSeconds" -> Some(ujson.Num(maxTimeoutSeconds.toDouble)),
        "extra" -> Some(extra),
      )
    else
      J.mk(
        "scheme" -> Some(ujson.Str(scheme)),
        "network" -> Some(ujson.Str(chainId.map(Networks.networkId(_,1)).getOrElse(network))),
        "maxAmountRequired" -> Some(ujson.Str(amount.toString)),
        "resource" -> J.s(resource),
        "description" -> Some(ujson.Str(description.getOrElse(""))),
        "mimeType" -> Some(ujson.Str(mimeType.getOrElse(""))),
        "payTo" -> Some(ujson.Str(payTo)),
        "maxTimeoutSeconds" -> Some(ujson.Num(maxTimeoutSeconds.toDouble)),
        "asset" -> Some(ujson.Str(asset)),
        "extra" -> Some(extra),
      )

  // as echoed by client in v2 `accepted`
  def accepted:ujson.Value = if(raw == ujson.Null) toJson(2) else raw
}

object PaymentRequirements {
  def parse(v:ujson.Value,version:Int):Try[PaymentRequirements] = Try {
    val scheme = J.str(v,"scheme").getOrElse(throw new Exception("missing 'scheme'"))
    val network = J.str(v,"network").getOrElse(throw new Exception("missing 'network'"))
    val amount = J.str(v,"amount").orElse(J.str(v,"maxAmountRequired"))
      .map(a => Try(BigInt(a)).getOrElse(throw new Exception(s"invalid amount: '${a}'")))
      .getOrElse(throw new Exception("missing 'amount'"))
    val asset = J.str(v,"asset").getOrElse(throw new Exception("missing 'asset'"))
    val payTo = J.str(v,"payTo").getOrElse(throw new Exception("missing 'payTo'"))

    PaymentRequirements(
      version = version,
      scheme = scheme,
      network = network,
      amount = amount,
      asset = asset,
      payTo = payTo,
      maxTimeoutSeconds = J.long(v,"maxTimeoutSeconds").getOrElse(60L),
      extra = J.get(v,"extra").getOrElse(ujson.Obj()),
      resource = J.str(v,"resource"),
      description = J.str(v,"description"),
      mimeType = J.str(v,"mimeType"),
      raw = v
    )
  }
}

case class ResourceInfo(url:String, description:Option[String] = None, mimeType:Option[String] = None) {
  def toJson:ujson.Value = J.mk(
    "url" -> Some(ujson.Str(url)),
    "description" -> J.s(description),
    "mimeType" -> J.s(mimeType)
  )
}

/**
 * 402 Response
 * v2: header `PAYMENT-REQUIRED`: base64({ x402Version:2, error, resource:{url,description,mimeType}, accepts:[...], extensions })
 * v1: body { x402Version:1, error, accepts:[...] }
 */
case class PaymentRequired(
  version:Int,
  accepts:Seq[PaymentRequirements],
  error:Option[String] = None,
  resource:Option[ResourceInfo] = None,
  extensions:Option[ujson.Value] = None
) {
  def toJson:ujson.Value = J.mk(
    "x402Version" -> Some(ujson.Num(version)),
    "error" -> J.s(error),
    "resource" -> (if(version >= 2) resource.map(_.toJson) else None),
    "accepts" -> Some(ujson.Arr(accepts.map(_.toJson(version)):_*)),
    "extensions" -> (if(version >= 2) extensions else None)
  )
}

object PaymentRequired {
  
  def parse(v:ujson.Value,defaultVersion:Int):Try[PaymentRequired] = Try {
    val version = J.long(v,"x402Version").map(_.toInt).getOrElse(defaultVersion)
    val accepts = J.arr(v,"accepts")
    if(accepts.isEmpty) throw new Exception("empty 'accepts'")

    PaymentRequired(
      version = version,
      accepts = accepts.flatMap(a => PaymentRequirements.parse(a,version).toOption),
      error = J.str(v,"error"),
      resource = J.get(v,"resource").flatMap(r => J.str(r,"url").map(url => 
        ResourceInfo(url,J.str(r,"description"),J.str(r,"mimeType"))
      )),
      extensions = J.get(v,"extensions")
    )
  }

  /**
   * Parses HTTP 402 response. 
   * mode: "auto" - prefer v2 header and fallback to body, "1" - body only, "2" - header (or v2 body)
   */
  def fromResponse(r:HTTP.Resp,mode:String = "auto"):Try[PaymentRequired] = {
    val fromHeader = r.header(X402.HEADER_V2_REQUIRED).map(h => J.decode64(h).flatMap(parse(_,2)))
    val fromBody = Try(ujson.read(r.body)).filter(b => J.get(b,"accepts").isDefined).flatMap(parse(_,1))

    val r0 = mode match {
      case "1" => fromBody.filter(_.version == 1)
      case "2" => fromHeader.getOrElse(fromBody).filter(_.version >= 2)
      case _ => fromHeader.getOrElse(fromBody)
    }
    
    r0 match {
      case Failure(e) => Failure(new Exception(s"failed to parse 402 payment requirements (x402=${mode}): ${e.getMessage}"))
      case s => s
    }
  }
}

/** Settlement response: header `PAYMENT-RESPONSE` (v2) / `X-PAYMENT-RESPONSE` (v1) */
case class Settlement(
  success:Boolean,
  transaction:Option[String] = None,
  network:Option[String] = None,
  payer:Option[String] = None,
  errorReason:Option[String] = None
) {
  def toJson:ujson.Value = J.mk(
    "success" -> Some(ujson.Bool(success)),
    "errorReason" -> J.s(errorReason),
    "payer" -> J.s(payer),
    "transaction" -> Some(ujson.Str(transaction.getOrElse(""))),
    "network" -> J.s(network)
  )
}

object Settlement {
  def parse(v:ujson.Value):Settlement = Settlement(
    success = J.bool(v,"success").getOrElse(false),
    transaction = J.str(v,"transaction").orElse(J.str(v,"transactionHash")).filter(!_.isEmpty),
    network = J.str(v,"network"),
    payer = J.str(v,"payer"),
    errorReason = J.str(v,"errorReason").orElse(J.str(v,"error"))
  )

  def fromResponse(r:HTTP.Resp):Option[Settlement] = 
    r.header(X402.HEADER_V2_RESPONSE).orElse(r.header(X402.HEADER_V1_RESPONSE))
      .flatMap(h => J.decode64(h).toOption)
      .map(parse(_))
}

object X402 {
  // v1
  val HEADER_V1_PAYMENT = "X-PAYMENT"
  val HEADER_V1_RESPONSE = "X-PAYMENT-RESPONSE"
  // v2
  val HEADER_V2_REQUIRED = "PAYMENT-REQUIRED"
  val HEADER_V2_SIGNATURE = "PAYMENT-SIGNATURE"
  val HEADER_V2_RESPONSE = "PAYMENT-RESPONSE"

  def paymentHeader(version:Int):String = if(version >= 2) HEADER_V2_SIGNATURE else HEADER_V1_PAYMENT
}

/** Resource found in discovery (Bazaar) */
case class Resource(
  name:String,
  url:String,
  version:Int,
  accepts:Seq[PaymentRequirements],
  description:Option[String] = None,
  service:Option[String] = None,
  tags:Seq[String] = Seq()
) {
  def toJson:ujson.Value = J.mk(
    "name" -> Some(ujson.Str(name)),
    "service" -> J.s(service),
    "resource" -> Some(ujson.Str(url)),
    "x402Version" -> Some(ujson.Num(version)),
    "description" -> J.s(description),
    "accepts" -> Some(ujson.Arr(accepts.map(_.toJson(version)):_*))
  )
}
