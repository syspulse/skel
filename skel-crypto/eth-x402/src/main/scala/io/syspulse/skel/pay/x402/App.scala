package io.syspulse.skel.pay.x402

import scala.util.{Try,Success,Failure}
import scala.concurrent.{Future,ExecutionContext,Await}
import scala.concurrent.duration._
import com.typesafe.scalalogging.Logger

import io.syspulse.skel.util.Util
import io.syspulse.skel.config._
import io.syspulse.skel.HTTP

case class Config(
  uri:String = "",
  from:String = "",
  chain:String = "base_sepolia",
  x402:String = "auto",
  facilitator:String = "",
  max:String = "",

  method:String = "GET",
  data:String = "",
  headers:Seq[String] = Seq(),

  limit:Int = 100,
  timeout:Long = 30000L,
  format:String = "body",

  cmd:String = "list",
  params:Seq[String] = Seq()
)

object App {
  val log = Logger(this.getClass)

  implicit val ec:ExecutionContext = ExecutionContext.global

  def main(args:Array[String]):Unit = {
    val d = Config()
    val c = Configuration.withPriority(Seq(
      new ConfigurationAkka,
      new ConfigurationProp,
      new ConfigurationEnv, 
      new ConfigurationArgs(args,"eth-x402","",
        ArgString('u', "uri",s"x402 server URI: [http://host:port, https://host/path, coinbase://] (def: '${d.uri}')"),
        ArgString('f', "from",s"Wallet [sk://<private key>, sk://<ENV_VAR>, sk://random, addr://0x..] (def: '${d.from}')"),
        ArgString('c', "chain",s"Pay on chain(s) [base_sepolia, base, eip155:8453, 'base,base_sepolia', any; base-sepolia also accepted] (def: ${d.chain})"),
        ArgString('_', "x402",s"x402 protocol version [auto, 1, 2] (def: ${d.x402})"),
        ArgString('_', "facilitator",s"Facilitator URL (def: <uri>/facilitator for http uri, else https://x402.org/facilitator)"),
        ArgString('_', "max",s"Max price in token units (e.g. 0.01 USDC) for get/pay (def: '${d.max}')"),

        ArgString('m', "method",s"HTTP method for get/pay (def: ${d.method})"),
        ArgString('d', "data",s"HTTP request body (can reference file://) (def: '${d.data}')"),
        ArgString('_', "header",s"HTTP headers 'Name:Value,Name2:Value2' (def: ${d.headers})"),

        ArgInt('l', "limit",s"Max number of discovered resources (def: ${d.limit})"),
        ArgLong('t', "timeout",s"HTTP timeout in msec (def: ${d.timeout})"),
        ArgString('_', "format",s"Output format [body,json] (def: ${d.format})"),

        ArgCmd("list","List available x402 resources: [filter]"),
        ArgCmd("pay","Pay for service: [service://<name> | addr://0x... | <url>] <amount>"),
        ArgCmd("get","Request URL and pay if 402 is returned: <url>"),
        ArgCmd("probe","Show payment requirements of URL without paying: <url>"),
        ArgCmd("supported","Facilitator supported schemes and networks"),
        ArgCmd("verify","Facilitator verify: <url> | <payload> <requirements>"),
        ArgCmd("settle","Facilitator settle: <url> | <payload> <requirements>"),

        ArgParam("<params>","..."),
        ArgLogging(),
        ArgConfig(),
      ).withExit(1)
    )).withLogging()

    val config = Config(
      uri = c.getString("uri").getOrElse(d.uri),
      from = c.getString("from").getOrElse(d.from),
      chain = c.getString("chain").getOrElse(d.chain),
      x402 = c.getString("x402").getOrElse(d.x402),
      facilitator = c.getString("facilitator").getOrElse(d.facilitator),
      max = c.getString("max").getOrElse(d.max),

      method = c.getString("method").getOrElse(d.method),
      data = c.getSmartString("data").getOrElse(d.data),
      headers = c.getListStringDumb("header",d.headers),

      limit = c.getInt("limit").getOrElse(d.limit),
      timeout = c.getLong("timeout").getOrElse(d.timeout),
      format = c.getString("format").getOrElse(d.format),

      cmd = c.getCmd().getOrElse(d.cmd),
      params = c.getParams()
    )

    Console.err.println(s"Config: ${config.copy(from = if(config.from.isEmpty) "" else config.from.take(6) + "***")}")

    val r = Try(run(config))

    r match {
      case Success(out) => 
        if(out.nonEmpty) Console.println(out)
        sys.exit(0)
      case Failure(e) =>
        Console.err.println(s"Error: ${e.getMessage}")
        log.debug("",e)
        sys.exit(1)
    }
  }

  def await[T](f:Future[T],config:Config):T = Await.result(f,(config.timeout * 4).millis)

  def fail(msg:String):Nothing = throw new IllegalArgumentException(msg)

  def clientConfig(config:Config) = ClientConfig(config.chain,config.x402,config.timeout)

  def headers(config:Config):Seq[(String,String)] = config.headers.flatMap(h => h.split(":",2).toList match {
    case k :: v :: Nil => Some((k.trim,v.trim))
    case _ => None
  })

  def body(config:Config):Option[String] = Option(config.data).filter(_.nonEmpty)

  def wallet(config:Config):Wallet = {
    val w = Wallet.resolve(config.from).get
    if(!w.canSign) fail(s"wallet ${w.address} cannot sign: use --from=sk://...")
    if(Wallet.isRandom(config.from))
      // ad hoc key is lost on exit: print it, so the wallet can be funded and reused with --from=sk://<key>
      Console.err.println(s"wallet: ${w.address} (generated: sk=${w.sk.get})")
    else
      Console.err.println(s"wallet: ${w.address}")
    w
  }

  def maxAmount(config:Config,param:Option[String]):Option[BigDecimal] = {
    param.orElse(Option(config.max).filter(_.nonEmpty)).map(a => 
      Try(BigDecimal(a)).getOrElse(fail(s"invalid amount: '${a}'"))
    )
  }

  def discovery(config:Config):Discovery = {
    if(config.uri.isEmpty) fail("--uri is not specified: use --uri=http://localhost:4021 or --uri=coinbase://")
    Discovery(config.uri,config.timeout).get
  }

  // facilitator by default is mounted on x402d server
  def facilitatorUrl(config:Config):String = {
    if(config.facilitator.nonEmpty) config.facilitator
    else if(config.uri.startsWith("http://") || config.uri.startsWith("https://")) {
      val u = new java.net.URI(config.uri)
      s"${u.getScheme}://${u.getAuthority}/facilitator"
    }
    else "https://x402.org/facilitator"
  }

  /**
   * Resolves pay target into (url, payTo filter)
   *  service://<name>   - service name from discovery
   *  addr://0x1111      - resource which is paid to the address
   *  http(s)://         - direct URL
   */
  def target(config:Config,t:String,max:Option[BigDecimal]):(String,Option[String]) = {
    t.split("://",2).toList match {
      case "service" :: name :: Nil => 
        val r = Try(await(discovery(config).resolve(name,config.limit),config)) match {
          case Success(r) => r.url
          case Failure(e) if(config.uri.startsWith("http")) => 
            // server without discovery
            val u = s"${config.uri.stripSuffix("/")}/api/v1/x402/${name}"
            log.warn(s"discovery failed: ${e.getMessage}: using: ${u}")
            u
          case Failure(e) => throw e
        }
        (r,None)

      case "addr" :: addr :: Nil => 
        if(!(addr.startsWith("0x") && addr.length == 42)) fail(s"invalid address: '${addr}'")
        val rr = await(discovery(config).list(config.limit),config)
          .filter(_.accepts.exists(_.payTo.equalsIgnoreCase(addr)))
        val r = rr.find(r => max.forall(m => r.accepts.exists(a => a.payTo.equalsIgnoreCase(addr) && a.amountDecimal <= m)))
          .orElse(rr.headOption)
          .getOrElse(fail(s"no resources found for address: ${addr}"))
        (r.url,Some(addr))

      case ("http" | "https") :: _ => 
        (t,None)

      case _ => 
        fail(s"unknown target: '${t}': expected service://<name>, addr://0x... or URL")
    }
  }

  def amountStr(r:PaymentRequirements):String = s"${r.amountDecimal.bigDecimal.stripTrailingZeros.toPlainString} (${r.amount} atomic)"

  def pretty(r:PaidResult,format:String):String = {
    format match {
      case "json" => 
        val j = J.mk(
          "status" -> Some(ujson.Num(r.response.status)),
          "paid" -> Some(ujson.Bool(r.paid)),
          "x402Version" -> Some(ujson.Num(r.version)),
          "network" -> J.s(r.requirement.map(_.network)),
          "asset" -> J.s(r.requirement.map(_.asset)),
          "amount" -> J.s(r.requirement.map(_.amount.toString)),
          "payTo" -> J.s(r.requirement.map(_.payTo)),
          "payer" -> J.s(r.payer),
          "settlement" -> r.settlement.map(_.toJson),
          "body" -> Some(Try(ujson.read(r.response.body)).getOrElse(ujson.Str(r.response.body)))
        )
        j.render(indent = 2)
      case _ => 
        r.requirement.foreach(q => 
          Console.err.println(s"paid: ${amountStr(q)} ${q.network} -> ${q.payTo}: tx=${r.settlement.flatMap(_.transaction).getOrElse("-")}")
        )
        r.response.body
    }
  }

  def run(config:Config):String = {
    val client = new Client402(clientConfig(config))

    config.cmd match {
      case "list" =>
        val filter = config.params.headOption.map(_.toLowerCase)
        val rr = await(discovery(config).list(config.limit),config)
          .filter(r => filter.forall(f => 
            r.name.toLowerCase.contains(f) || r.url.toLowerCase.contains(f) || 
            r.description.exists(_.toLowerCase.contains(f)) || r.tags.exists(_.toLowerCase.contains(f))
          ))
        
        if(config.format == "json")
          ujson.Arr(rr.map(_.toJson):_*).render(indent = 2)
        else
          rr.map(r => {
            val prices = r.accepts.map(a => s"${a.amountDecimal.bigDecimal.stripTrailingZeros.toPlainString}@${a.network}").mkString(",")
            f"${r.name}%-20s ${prices}%-40s ${r.url} ${r.description.map(d => s"# ${d.take(60)}").getOrElse("")}"
          }).mkString("\n")

      case "probe" =>
        val url = config.params.headOption.getOrElse(fail("probe: <url>"))
        val (r,pr) = await(client.probe(url,config.method,body(config),headers(config)),config)
        pr match {
          case Some(pr) => 
            Console.err.println(s"HTTP ${r.status}: payment required: x402=${pr.version}")
            pr.toJson.render(indent = 2)
          case None => 
            Console.err.println(s"HTTP ${r.status}: payment is not required")
            r.body
        }

      case "get" =>
        val url = config.params.headOption.getOrElse(fail("get: <url>"))
        val r = await(client.request(url,wallet(config),config.method,body(config),headers(config),maxAmount(config,None)),config)
        pretty(r,config.format)

      case "pay" =>
        if(config.params.isEmpty) fail("pay: [service://<name> | addr://0x... | <url>] <amount>")
        val max = maxAmount(config,config.params.lift(1))
        if(max.isEmpty) fail("pay: <amount> is required (max price in token units, e.g. 0.01)")

        val (url,payTo) = target(config,config.params(0),max)
        Console.err.println(s"resource: ${url}")
        val r = await(client.request(url,wallet(config),config.method,body(config),headers(config),max,payTo),config)
        pretty(r,config.format)

      case "supported" =>
        val f = new FacilitatorClient(facilitatorUrl(config),config.timeout)
        await(f.supported(),config).render(indent = 2)

      case "verify" | "settle" =>
        val f = new FacilitatorClient(facilitatorUrl(config),config.timeout)

        val (version,payload,requirements) = config.params.toList match {
          case url :: _ if(url.startsWith("http://") || url.startsWith("https://")) =>
            // create payload from 402 response of the resource
            val (r,pr) = await(client.probe(url,config.method,body(config),headers(config)),config)
            val prr = pr.getOrElse(fail(s"payment is not required: HTTP ${r.status}"))
            val req = client.select(prr,maxAmount(config,None)).get
            val p = client.payload(prr,req,wallet(config),url).get
            (prr.version,p,req.toJson(prr.version))

          case p :: rq :: _ => 
            val payload = ujson.read(file(p))
            val req = ujson.read(file(rq))
            (J.long(payload,"x402Version").map(_.toInt).getOrElse(1),payload,req)

          case _ => 
            fail(s"${config.cmd}: <url> | <payload> <requirements>")
        }

        if(config.cmd == "verify") {
          val r = await(f.verify(version,payload,requirements),config)
          r.raw.render(indent = 2)
        } else {
          val r = await(f.settle(version,payload,requirements),config)
          r.toJson.render(indent = 2)
        }
    }
  }

  // JSON or file://
  def file(s:String):String = 
    if(s.startsWith("file://")) os.read(os.Path(s.stripPrefix("file://"),os.pwd)) else s
}
