package io.syspulse.skel.pay.x402

import scala.util.{Try,Success,Failure}
import scala.concurrent.{Await,Future,ExecutionContext}
import scala.concurrent.duration._

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers
import org.scalatest.BeforeAndAfterAll

class DiscoverySpec extends AnyWordSpec with Matchers with BeforeAndAfterAll {
  import TestKeys._

  implicit val ec:ExecutionContext = ExecutionContext.global

  val server = new MockX402Server("2",payTos = Map("service2" -> PAY_TO_2))

  override def beforeAll():Unit = server.start()
  override def afterAll():Unit = server.stop()

  def await[T](f:Future[T]):T = Await.result(f,30.seconds)

  "Discovery" should {
    "resolve endpoint from URI" in {
      Discovery.endpoint("coinbase://").get shouldBe Discovery.COINBASE
      Discovery.endpoint("http://localhost:4021").get shouldBe "http://localhost:4021/api/v1/x402/discovery/resources"
      Discovery.endpoint("http://localhost:4021/").get shouldBe "http://localhost:4021/api/v1/x402/discovery/resources"
      Discovery.endpoint("https://x402.example.com/bazaar").get shouldBe "https://x402.example.com/bazaar/discovery/resources"
      Discovery.endpoint("https://x402.example.com/bazaar/discovery/resources").get shouldBe "https://x402.example.com/bazaar/discovery/resources"
      Discovery.endpoint("ftp://x").isFailure shouldBe true
      Discovery.endpoint("nonsense").isFailure shouldBe true
    }

    "derive service name from URL" in {
      Discovery.nameOf("http://localhost:4021/api/v1/x402/service1") shouldBe "service1"
      Discovery.nameOf("https://www.api-xpay.com/x402/quote") shouldBe "quote"
      Discovery.nameOf("https://example.com") shouldBe "example.com"
    }

    "parse discovery item (Coinbase Bazaar format)" in {
      val item = ujson.read(s"""{
        "resource": "https://www.api-xpay.com/x402/quote",
        "type": "http",
        "x402Version": 2,
        "description": "Payment quote",
        "serviceName": "X Pay",
        "tags": ["payment","quote"],
        "accepts": [{
          "scheme": "exact", "network": "eip155:8453", "amount": "5000",
          "asset": "${Networks.BASE.usdc}", "payTo": "${PAY_TO}", "maxTimeoutSeconds": 60,
          "extra": {"name": "USD Coin", "version": "2"}
        }]
      }""")
      val r = Discovery.parseItem(item).get
      r.name shouldBe "quote"
      r.service shouldBe Some("X Pay")
      r.tags shouldBe Seq("payment","quote")
      r.accepts.size shouldBe 1
      r.accepts.head.amountDecimal shouldBe BigDecimal("0.005")
    }

    "list resources of the server" in {
      val d = Discovery(server.url).get
      val rr = await(d.list())
      rr.map(_.name) shouldBe Seq("service1","service2")
      rr.head.url shouldBe s"${server.url}/api/v1/x402/service1"
      rr.head.accepts.head.amount shouldBe BigInt(1000)
      rr(1).accepts.head.payTo shouldBe PAY_TO_2
    }

    "limit listed resources" in {
      await(Discovery(server.url).get.list(1)).size shouldBe 1
    }

    "resolve service by name" in {
      val d = Discovery(server.url).get
      await(d.resolve("service2")).url shouldBe s"${server.url}/api/v1/x402/service2"
      await(d.resolve("SERVICE1")).name shouldBe "service1"
      // by service name
      await(d.resolve("mock-service1")).name shouldBe "service1"
    }

    "fail on unknown service" in {
      val e = intercept[Exception] { await(Discovery(server.url).get.resolve("nope")) }
      e.getMessage should include("service not found")
    }

    "fail on not available server" in {
      val e = intercept[Exception] { await(Discovery("http://127.0.0.1:1",2000L).get.list()) }
      e should not be null
    }
  }

  "App target resolution" should {
    def config = Config(uri = server.url)

    "resolve service://" in {
      App.target(config,"service://service1",None) shouldBe ((s"${server.url}/api/v1/x402/service1",None))
    }

    "fallback to default path for server without discovery" in {
      // server without discovery endpoint: path of x402d
      val c = Config(uri = s"${server.url}/nodiscovery")
      App.target(c,"service://service1",None)._1 shouldBe s"${server.url}/nodiscovery/api/v1/x402/service1"
    }

    "resolve addr://" in {
      App.target(config,s"addr://${PAY_TO_2}",None) shouldBe ((s"${server.url}/api/v1/x402/service2",Some(PAY_TO_2)))
      App.target(config,s"addr://${PAY_TO.toLowerCase}",None)._1 shouldBe s"${server.url}/api/v1/x402/service1"
    }

    "fail on address without resources" in {
      intercept[IllegalArgumentException] { App.target(config,s"addr://${ADDR_1}",None) }
      intercept[IllegalArgumentException] { App.target(config,"addr://0x123",None) }
    }

    "pass URL as is" in {
      App.target(config,"http://localhost:4021/api/v1/x402/service1",None) shouldBe (("http://localhost:4021/api/v1/x402/service1",None))
    }

    "fail on unknown target" in {
      intercept[IllegalArgumentException] { App.target(config,"nonsense://x",None) }
    }
  }
}
