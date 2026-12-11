package io.syspulse.skel.pay.x402

import scala.util.{Try,Success,Failure}
import scala.concurrent.{Await,Future,ExecutionContext}
import scala.concurrent.duration._

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers
import org.scalatest.BeforeAndAfterAll

import io.syspulse.skel.HTTP

class Client402Spec extends AnyWordSpec with Matchers with BeforeAndAfterAll {
  import TestKeys._

  implicit val ec:ExecutionContext = ExecutionContext.global

  // servers: v2, v1 and both protocol versions
  val s2 = new MockX402Server("2")
  val s1 = new MockX402Server("1")
  val sb = new MockX402Server("both")
  // multi chain server with different payTo for service2
  val sm = new MockX402Server("2",nets = Seq(Networks.BASE,Networks.BASE_SEPOLIA),payTos = Map("service2" -> PAY_TO_2))

  override def beforeAll():Unit = {
    Seq(s1,s2,sb,sm).foreach(_.start())
  }

  override def afterAll():Unit = {
    Seq(s1,s2,sb,sm).foreach(_.stop())
  }

  def await[T](f:Future[T]):T = Await.result(f,30.seconds)

  val wallet = Wallet.resolve(s"sk://${SK_0}").get

  def client(chain:String = "base-sepolia",x402:String = "auto") = new Client402(ClientConfig(chain,x402,10000L))

  "Client402" should {
    
    "pass through resources which do not require payment" in {
      val r = await(client().request(s"${s2.url}/api/v1/x402/free",wallet))
      r.paid shouldBe false
      r.response.status shouldBe 200
      r.response.body should include("free")
      r.settlement shouldBe None
    }

    "pay v2 resource: 402 -> sign -> PAYMENT-SIGNATURE -> 200" in {
      val before = s2.settledCount.get
      val r = await(client().request(s"${s2.url}/api/v1/x402/service1",wallet))

      r.paid shouldBe true
      r.version shouldBe 2
      r.response.status shouldBe 200
      r.response.body should include("paid content of service1")
      r.requirement.get.amount shouldBe BigInt(1000)
      r.requirement.get.network shouldBe "eip155:84532"
      r.payer.map(_.toLowerCase) shouldBe Some(ADDR_0.toLowerCase)
      r.settlement.get.success shouldBe true
      r.settlement.get.transaction.get should fullyMatch regex "0x[0-9a-f]{64}"
      r.settlement.get.payer.map(_.toLowerCase) shouldBe Some(ADDR_0.toLowerCase)
      s2.settledCount.get shouldBe (before + 1)
    }

    "send v2 PaymentPayload with resource, accepted and EIP-3009 authorization" in {
      await(client().request(s"${s2.url}/api/v1/x402/service2",wallet))
      val p = s2.lastPayment.get
      J.long(p,"x402Version") shouldBe Some(2L)
      J.str(J.get(p,"resource").get,"url").get should endWith("/api/v1/x402/service2")
      J.str(J.get(p,"accepted").get,"amount") shouldBe Some("10000")
      J.str(J.get(p,"accepted").get,"payTo") shouldBe Some(PAY_TO)
      val inner = J.get(p,"payload").get
      J.str(inner,"signature").get.length shouldBe 132
      val auth = J.get(inner,"authorization").get
      J.str(auth,"from").get.toLowerCase shouldBe ADDR_0.toLowerCase
      J.str(auth,"to") shouldBe Some(PAY_TO)
      J.str(auth,"value") shouldBe Some("10000")
      J.str(auth,"nonce").get should fullyMatch regex "0x[0-9a-f]{64}"
      val now = System.currentTimeMillis / 1000L
      J.long(auth,"validAfter").get should be <= now
      J.long(auth,"validBefore").get should be > now
    }

    "pay v1 resource: 402 body -> X-PAYMENT -> 200" in {
      val r = await(client().request(s"${s1.url}/api/v1/x402/service1",wallet))
      r.paid shouldBe true
      r.version shouldBe 1
      r.requirement.get.network shouldBe "base-sepolia"
      r.response.body should include("paid content of service1")
      r.settlement.get.success shouldBe true

      val p = s1.lastPayment.get
      J.long(p,"x402Version") shouldBe Some(1L)
      J.str(p,"scheme") shouldBe Some("exact")
      J.str(p,"network") shouldBe Some("base-sepolia")
      J.get(p,"accepted") shouldBe None
    }

    "negotiate version with server supporting both (auto prefers v2)" in {
      await(client("base-sepolia","auto").request(s"${sb.url}/api/v1/x402/service1",wallet)).version shouldBe 2
      await(client("base-sepolia","2").request(s"${sb.url}/api/v1/x402/service1",wallet)).version shouldBe 2
      await(client("base-sepolia","1").request(s"${sb.url}/api/v1/x402/service1",wallet)).version shouldBe 1
    }

    "fail when forced version is not offered by server" in {
      val e = intercept[Exception] { await(client("base-sepolia","1").request(s"${s2.url}/api/v1/x402/service1",wallet)) }
      e.getMessage should include("402")
    }

    "probe without paying" in {
      val before = s2.settledCount.get
      val (r,pr) = await(client().probe(s"${s2.url}/api/v1/x402/service1"))
      r.status shouldBe 402
      pr.get.version shouldBe 2
      pr.get.accepts.head.amount shouldBe BigInt(1000)
      pr.get.error.get should include("PAYMENT-SIGNATURE")
      s2.settledCount.get shouldBe before
    }

    "refuse to pay more than max amount" in {
      val before = s2.settledCount.get
      // service2 costs 0.01 USDC
      val e = intercept[PaymentException] { 
        await(client().request(s"${s2.url}/api/v1/x402/service2",wallet,maxAmount = Some(BigDecimal("0.005")))) 
      }
      e.getMessage should include("exceeds max amount")
      s2.settledCount.get shouldBe before
    }

    "pay when price is equal to max amount" in {
      val r = await(client().request(s"${s2.url}/api/v1/x402/service2",wallet,maxAmount = Some(BigDecimal("0.01"))))
      r.paid shouldBe true
      r.requirement.get.amountDecimal shouldBe BigDecimal("0.01")
    }

    "refuse chain which is not offered" in {
      val e = intercept[PaymentException] { 
        await(client("base").request(s"${s2.url}/api/v1/x402/service1",wallet)) 
      }
      e.getMessage should include("no payment options on chain")
    }

    "select the chain from multiple offers" in {
      val rs = await(client("base-sepolia").request(s"${sm.url}/api/v1/x402/service1",wallet))
      rs.requirement.get.network shouldBe "eip155:84532"
      rs.requirement.get.asset shouldBe Networks.BASE_SEPOLIA.usdc

      val rb = await(client("base").request(s"${sm.url}/api/v1/x402/service1",wallet))
      rb.requirement.get.network shouldBe "eip155:8453"
      rb.requirement.get.asset shouldBe Networks.BASE.usdc

      val ra = await(client("eip155:8453,eip155:84532").request(s"${sm.url}/api/v1/x402/service1",wallet))
      ra.paid shouldBe true

      val rany = await(client("any").request(s"${sm.url}/api/v1/x402/service1",wallet))
      rany.paid shouldBe true
    }

    "pay only to requested address" in {
      // service2 on `sm` is paid to PAY_TO_2
      val r = await(client().request(s"${sm.url}/api/v1/x402/service2",wallet,payTo = Some(PAY_TO_2)))
      r.requirement.get.payTo shouldBe PAY_TO_2

      val e = intercept[PaymentException] { 
        await(client().request(s"${sm.url}/api/v1/x402/service2",wallet,payTo = Some(PAY_TO))) 
      }
      e.getMessage should include("no payment options to address")
    }

    "not sign with address only wallet" in {
      val w = Wallet.resolve(s"addr://${ADDR_1}").get
      val e = intercept[PaymentException] { await(client().request(s"${s2.url}/api/v1/x402/service1",w)) }
      e.getMessage should include("cannot sign")
    }

    "report payment rejected by server" in {
      s2.failSettle = true
      try {
        val e = intercept[PaymentException] { await(client().request(s"${s2.url}/api/v1/x402/service1",wallet)) }
        e.getMessage should include("payment rejected")
        e.getMessage should include("settlement_failed")
        e.response.get.status shouldBe 402
      } finally {
        s2.failSettle = false
      }
    }

    "pay with generated wallet" in {
      val w = Wallet.random()
      val r = await(client().request(s"${s2.url}/api/v1/x402/service1",w))
      r.paid shouldBe true
      r.settlement.get.payer.map(_.toLowerCase) shouldBe Some(w.address.toLowerCase)
    }

    "not reuse nonce: every payment is a new authorization" in {
      val before = s2.nonces.size
      await(client().request(s"${s2.url}/api/v1/x402/service1",wallet))
      await(client().request(s"${s2.url}/api/v1/x402/service1",wallet))
      s2.nonces.size shouldBe (before + 2)
    }

    "be rejected by server on replayed payment" in {
      val c = client()
      val url = s"${s2.url}/api/v1/x402/service1"
      val (_,pr) = await(c.probe(url))
      val req = c.select(pr.get).get
      val p = c.payload(pr.get,req,wallet,url).get
      val h = Seq((X402.paymentHeader(2),J.encode64(p)))

      val r1 = await(HTTP.getFull(url,h,10000L))
      r1.status shouldBe 200
      val r2 = await(HTTP.getFull(url,h,10000L))
      r2.status shouldBe 402
      PaymentRequired.fromResponse(r2).get.error shouldBe Some("nonce_already_used")
    }

    "be rejected by server on tampered amount" in {
      val c = client()
      val url = s"${s2.url}/api/v1/x402/service2"
      val (_,pr) = await(c.probe(url))
      // client pays less than required: signs for price of service1
      val cheaper = pr.get.accepts.head.copy(amount = BigInt(1000),raw = ujson.Null)
      val p = c.payload(pr.get,cheaper,wallet,url).get
      val r = await(HTTP.getFull(url,Seq((X402.paymentHeader(2),J.encode64(p))),10000L))
      r.status shouldBe 402
    }

    "be rejected by server on invalid signature" in {
      val c = client()
      val url = s"${s2.url}/api/v1/x402/service1"
      val (_,pr) = await(c.probe(url))
      val req = c.select(pr.get).get
      val p = c.payload(pr.get,req,wallet,url).get
      p("payload")("signature") = "0x" + "11" * 65
      val r = await(HTTP.getFull(url,Seq((X402.paymentHeader(2),J.encode64(p))),10000L))
      r.status shouldBe 402
    }

    "pay many resources concurrently (async)" in {
      val before = s2.settledCount.get
      val c = client()
      val ff = (1 to 20).map { i =>
        val svc = if(i % 2 == 0) "service1" else "service2"
        c.request(s"${s2.url}/api/v1/x402/${svc}",wallet)
      }
      val rr = await(Future.sequence(ff))
      rr.forall(_.paid) shouldBe true
      rr.map(_.settlement.get.transaction.get).distinct.size shouldBe 20
      s2.settledCount.get shouldBe (before + 20)
    }

    "fail for unknown method" in {
      intercept[IllegalArgumentException] {
        await(client().request(s"${s2.url}/api/v1/x402/service1",wallet,meth = "NONSENSE"))
      }
    }
  }
}
