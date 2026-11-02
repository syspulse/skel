package io.syspulse.skel.pay.x402

import scala.util.{Try,Success,Failure}
import scala.concurrent.{Await,Future,ExecutionContext}
import scala.concurrent.duration._

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers
import org.scalatest.BeforeAndAfterAll

/** 
 * CLI commands (App.run) and Facilitator client flows against in-JVM mock server
 */
class AppSpec extends AnyWordSpec with Matchers with BeforeAndAfterAll {
  import TestKeys._

  implicit val ec:ExecutionContext = ExecutionContext.global

  val server = new MockX402Server("both",payTos = Map("service2" -> PAY_TO_2))

  override def beforeAll():Unit = server.start()
  override def afterAll():Unit = server.stop()

  def await[T](f:Future[T]):T = Await.result(f,30.seconds)

  def cfg(cmd:String,params:Seq[String] = Seq(),from:String = s"sk://${SK_0}") = 
    Config(uri = server.url,from = from,cmd = cmd,params = params,timeout = 10000L)

  "App commands" should {
    "list resources" in {
      val out = App.run(cfg("list"))
      out should include("service1")
      out should include("service2")
      out should include(s"${server.url}/api/v1/x402/service1")
      out should include("0.001@eip155:84532")
      out should include("0.01@eip155:84532")
    }

    "list resources with filter and JSON format" in {
      val out = App.run(cfg("list",Seq("service2")))
      out should include("service2")
      out should not include("service1")

      val j = ujson.read(App.run(cfg("list").copy(format = "json")))
      j.arr.size shouldBe 2
      j.arr.head("name").str shouldBe "service1"
    }

    "probe returns payment requirements without paying" in {
      val before = server.settledCount.get
      val out = App.run(cfg("probe",Seq(s"${server.url}/api/v1/x402/service1")))
      val j = ujson.read(out)
      j("x402Version").num.toInt shouldBe 2
      j("accepts")(0)("amount").str shouldBe "1000"
      j("accepts")(0)("payTo").str shouldBe PAY_TO
      server.settledCount.get shouldBe before
    }

    "probe free resource" in {
      App.run(cfg("probe",Seq(s"${server.url}/api/v1/x402/free"))) should include("free")
    }

    "pay service://" in {
      val before = server.settledCount.get
      val out = App.run(cfg("pay",Seq("service://service1","0.01")))
      out should include("paid content of service1")
      server.settledCount.get shouldBe (before + 1)
    }

    "pay addr://" in {
      val out = App.run(cfg("pay",Seq(s"addr://${PAY_TO_2}","0.05")))
      out should include("paid content of service2")
      J.str(server.lastPayment.get("accepted"),"payTo") shouldBe Some(PAY_TO_2)
    }

    "pay URL directly" in {
      App.run(cfg("pay",Seq(s"${server.url}/api/v1/x402/service2","0.05"))) should include("paid content of service2")
    }

    "pay with JSON output" in {
      val j = ujson.read(App.run(cfg("pay",Seq("service://service1","0.01")).copy(format = "json")))
      j("status").num.toInt shouldBe 200
      j("paid").bool shouldBe true
      j("amount").str shouldBe "1000"
      j("network").str shouldBe "eip155:84532"
      j("payTo").str shouldBe PAY_TO
      j("payer").str.toLowerCase shouldBe ADDR_0.toLowerCase
      j("settlement")("success").bool shouldBe true
      j("settlement")("transaction").str should fullyMatch regex "0x[0-9a-f]{64}"
      j("body")("service").str shouldBe "service1"
    }

    "pay with v1 protocol" in {
      val j = ujson.read(App.run(cfg("pay",Seq("service://service1","0.01")).copy(format = "json",x402 = "1")))
      j("x402Version").num.toInt shouldBe 1
      j("network").str shouldBe "base-sepolia"
    }

    "refuse to pay above amount" in {
      val before = server.settledCount.get
      val e = intercept[PaymentException] { App.run(cfg("pay",Seq("service://service2","0.005"))) }
      e.getMessage should include("exceeds max amount")
      server.settledCount.get shouldBe before
    }

    "require amount for pay" in {
      intercept[IllegalArgumentException] { App.run(cfg("pay",Seq("service://service1"))) }
    }

    "refuse invalid amount" in {
      intercept[IllegalArgumentException] { App.run(cfg("pay",Seq("service://service1","abc"))) }
    }

    "require wallet to sign" in {
      intercept[Exception] { App.run(cfg("pay",Seq("service://service1","0.01"),from = "")) }
      intercept[Exception] { App.run(cfg("pay",Seq("service://service1","0.01"),from = s"addr://${ADDR_1}")) }
    }

    "pay with ad hoc wallet (--from=sk://random)" in {
      val j1 = ujson.read(App.run(cfg("pay",Seq("service://service1","0.01"),from = "sk://random").copy(format = "json")))
      val j2 = ujson.read(App.run(cfg("pay",Seq("service://service1","0.01"),from = "sk://random").copy(format = "json")))
      j1("paid").bool shouldBe true
      j1("payer").str should fullyMatch regex "(?i)0x[0-9a-f]{40}"
      j1("payer").str should not be j2("payer").str
      j1("payer").str.toLowerCase should not be ADDR_0.toLowerCase
    }

    "get with max amount from config" in {
      val c = cfg("get",Seq(s"${server.url}/api/v1/x402/service1")).copy(max = "0.01")
      App.run(c) should include("paid content of service1")

      val c2 = cfg("get",Seq(s"${server.url}/api/v1/x402/service2")).copy(max = "0.001")
      intercept[PaymentException] { App.run(c2) }
    }

    "get free resource without wallet use" in {
      App.run(cfg("get",Seq(s"${server.url}/api/v1/x402/free"))) should include("free")
    }

    "facilitator supported" in {
      val j = ujson.read(App.run(cfg("supported")))
      j("kinds").arr.map(k => (k("x402Version").num.toInt,k("network").str)).toSet shouldBe 
        Set((1,"base-sepolia"),(2,"eip155:84532"))
    }

    "facilitator verify by URL" in {
      val j = ujson.read(App.run(cfg("verify",Seq(s"${server.url}/api/v1/x402/service1"))))
      j("isValid").bool shouldBe true
      j("payer").str.toLowerCase shouldBe ADDR_0.toLowerCase
    }

    "facilitator settle by URL" in {
      val before = server.settledCount.get
      val j = ujson.read(App.run(cfg("settle",Seq(s"${server.url}/api/v1/x402/service1"))))
      j("success").bool shouldBe true
      j("transaction").str should fullyMatch regex "0x[0-9a-f]{64}"
      server.settledCount.get shouldBe (before + 1)
    }

    "facilitator verify payload and requirements" in {
      val c = new Client402(ClientConfig("base-sepolia","2",10000L))
      val url = s"${server.url}/api/v1/x402/service1"
      val (_,pr) = await(c.probe(url))
      val req = c.select(pr.get).get
      val payload = c.payload(pr.get,req,Wallet.resolve(s"sk://${SK_0}").get,url).get

      val j = ujson.read(App.run(cfg("verify",Seq(payload.render(),req.toJson(2).render()))))
      j("isValid").bool shouldBe true

      // payload for another price is invalid
      val bad = req.copy(amount = BigInt(5000),raw = ujson.Null)
      val jb = ujson.read(App.run(cfg("verify",Seq(payload.render(),bad.toJson(2).render()))))
      jb("isValid").bool shouldBe false
      jb("invalidReason").str shouldBe "invalid_exact_evm_payload_authorization_value"
    }

    "facilitator url is derived from --uri" in {
      App.facilitatorUrl(Config(uri = "http://localhost:4021")) shouldBe "http://localhost:4021/facilitator"
      App.facilitatorUrl(Config(uri = "https://x402.example.com/bazaar")) shouldBe "https://x402.example.com/facilitator"
      App.facilitatorUrl(Config(uri = "coinbase://")) shouldBe "https://x402.org/facilitator"
      App.facilitatorUrl(Config(uri = "http://localhost:4021",facilitator = "http://f:1/x")) shouldBe "http://f:1/x"
    }

    "require --uri for list" in {
      intercept[IllegalArgumentException] { App.run(Config(cmd = "list")) }
    }
  }
}
