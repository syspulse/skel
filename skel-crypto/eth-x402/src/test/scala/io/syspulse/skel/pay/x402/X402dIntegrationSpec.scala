package io.syspulse.skel.pay.x402

import scala.util.{Try,Success,Failure}
import scala.concurrent.{Await,Future,ExecutionContext}
import scala.concurrent.duration._
import scala.jdk.CollectionConverters._
import java.io.File
import java.net.ServerSocket

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers
import org.scalatest.BeforeAndAfterAll

import io.syspulse.skel.HTTP

/**
 * Integration tests against the real x402d (TypeScript) server.
 * 
 * - X402D_URL=http://localhost:4021 uses already running server
 * - otherwise x402d is started on random port (requires `npm install` in x402d, see run-x402d.sh)
 * - otherwise tests are canceled
 */
class X402dIntegrationSpec extends AnyWordSpec with Matchers with BeforeAndAfterAll {
  import TestKeys._

  implicit val ec:ExecutionContext = ExecutionContext.global

  var url:Option[String] = None
  var proc:Option[Process] = None

  def await[T](f:Future[T]):T = Await.result(f,30.seconds)

  def x402dDir:Option[File] = Seq("skel-crypto/eth-x402/x402d","eth-x402/x402d","x402d","../x402d")
    .map(new File(_)).find(d => new File(d,"src/server.ts").exists)

  def freePort():Int = { val s = new ServerSocket(0); try s.getLocalPort finally s.close() }

  def healthy(u:String):Boolean = 
    Try(await(HTTP.getFull(s"${u}/health",timeout = 2000L)).isSuccess).getOrElse(false)

  override def beforeAll():Unit = {
    url = sys.env.get("X402D_URL").filter(healthy(_)).orElse {
      for {
        dir <- x402dDir
        tsx = new File(dir,"node_modules/.bin/tsx") if tsx.exists
      } yield {
        val port = freePort()
        val pb = new ProcessBuilder(tsx.getAbsolutePath,"src/server.ts")
          .directory(dir)
          .redirectErrorStream(true)
          .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        pb.environment().put("PORT",port.toString)
        pb.environment().put("HOST","127.0.0.1")
        pb.environment().put("X402_VERSION","both")
        pb.environment().put("NETWORKS","base-sepolia,base")
        proc = Some(pb.start())
        s"http://127.0.0.1:${port}"
      }
    }.filter { u =>
      // wait for start
      (1 to 60).exists { _ => 
        val ok = healthy(u)
        if(!ok) Thread.sleep(500)
        ok
      }
    }
  }

  override def afterAll():Unit = {
    proc.foreach { p => 
      p.descendants().forEach(_.destroyForcibly())
      p.destroyForcibly()
    }
  }

  def cfg(cmd:String,params:Seq[String] = Seq(),from:String = s"sk://${SK_0}") = 
    Config(uri = url.getOrElse(""),from = from,cmd = cmd,params = params,timeout = 10000L)

  def x402d(test: => Unit):Unit = {
    assume(url.isDefined,"x402d is not available: run `npm install` in eth-x402/x402d or set X402D_URL")
    test
  }

  "x402d" should {
    "list paid services" in x402d {
      val out = App.run(cfg("list"))
      out should include("service1")
      out should include("service2")
    }

    "return 402 with payment requirements (probe)" in x402d {
      val j = ujson.read(App.run(cfg("probe",Seq(s"${url.get}/api/v1/x402/service1"))))
      j("x402Version").num.toInt shouldBe 2
      j("accepts").arr.map(_("network").str) shouldBe Seq("eip155:84532","eip155:8453")
      j("accepts")(0)("amount").str shouldBe "1000"
    }

    "pay service1 (x402 v2)" in x402d {
      val j = ujson.read(App.run(cfg("pay",Seq("service://service1","0.001")).copy(format = "json")))
      j("status").num.toInt shouldBe 200
      j("paid").bool shouldBe true
      j("x402Version").num.toInt shouldBe 2
      j("amount").str shouldBe "1000"
      j("payer").str.toLowerCase shouldBe ADDR_0.toLowerCase
      j("settlement")("success").bool shouldBe true
      j("settlement")("transaction").str should fullyMatch regex "0x[0-9a-f]{64}"
      j("body")("service").str shouldBe "service1"
    }

    "pay service2 (x402 v1)" in x402d {
      val j = ujson.read(App.run(cfg("pay",Seq("service://service2","0.01")).copy(format = "json",x402 = "1")))
      j("paid").bool shouldBe true
      j("x402Version").num.toInt shouldBe 1
      j("network").str shouldBe "base-sepolia"
      j("amount").str shouldBe "10000"
      j("body")("service").str shouldBe "service2"
    }

    "pay to address (addr://)" in x402d {
      val j = ujson.read(App.run(cfg("pay",Seq(s"addr://${PAY_TO_2}","0.01")).copy(format = "json")))
      j("payTo").str shouldBe PAY_TO_2
      j("body")("service").str shouldBe "service2"
    }

    "pay on base network" in x402d {
      val j = ujson.read(App.run(cfg("pay",Seq("service://service1","0.001")).copy(format = "json",chain = "base")))
      j("network").str shouldBe "eip155:8453"
      j("asset").str shouldBe Networks.BASE.usdc
    }

    "refuse price above max" in x402d {
      intercept[PaymentException] { App.run(cfg("pay",Seq("service://service2","0.001"))) }
    }

    "pay with generated wallets (Eth.scala keys)" in x402d {
      for(i <- 1 to 3) {
        val w = Wallet.random()
        val j = ujson.read(App.run(cfg("pay",Seq("service://service1","0.001"),from = s"sk://${w.sk.get}").copy(format = "json")))
        j("payer").str.toLowerCase shouldBe w.address.toLowerCase
        j("settlement")("payer").str.toLowerCase shouldBe w.address.toLowerCase
      }
    }

    "pay concurrently" in x402d {
      val c = new Client402(ClientConfig("base-sepolia","auto",10000L))
      val w = Wallet.resolve(s"sk://${SK_0}").get
      val rr = await(Future.sequence((1 to 10).map(i => c.request(s"${url.get}/api/v1/x402/service${1 + i % 2}",w))))
      rr.forall(r => r.paid && r.response.status == 200) shouldBe true
      rr.map(_.settlement.get.transaction.get).distinct.size shouldBe 10
    }

    "not require payment for free resource" in x402d {
      val c = new Client402()
      val r = await(c.request(s"${url.get}/api/v1/x402/free",Wallet.random()))
      r.paid shouldBe false
      r.response.status shouldBe 200
    }

    "facilitator supported, verify and settle" in x402d {
      val sup = ujson.read(App.run(cfg("supported")))
      sup("kinds").arr.map(_("network").str) should contain allOf("base-sepolia","eip155:84532")

      val v = ujson.read(App.run(cfg("verify",Seq(s"${url.get}/api/v1/x402/service1"))))
      v("isValid").bool shouldBe true

      val s = ujson.read(App.run(cfg("settle",Seq(s"${url.get}/api/v1/x402/service1"))))
      s("success").bool shouldBe true
    }

    "server rejects payment signed for another price" in x402d {
      val c = new Client402(ClientConfig("base-sepolia","2",10000L))
      val u = s"${url.get}/api/v1/x402/service2"
      val (_,pr) = await(c.probe(u))
      val cheaper = pr.get.accepts.head.copy(amount = BigInt(1000),raw = ujson.Null)
      val p = c.payload(pr.get,cheaper,Wallet.resolve(s"sk://${SK_0}").get,u).get
      val r = await(HTTP.getFull(u,Seq((X402.paymentHeader(2),J.encode64(p))),10000L))
      r.status shouldBe 402
    }
  }
}
