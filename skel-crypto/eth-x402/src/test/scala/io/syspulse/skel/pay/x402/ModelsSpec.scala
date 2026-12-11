package io.syspulse.skel.pay.x402

import scala.util.{Try,Success,Failure}

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers

import io.syspulse.skel.HTTP

class ModelsSpec extends AnyWordSpec with Matchers {
  import TestKeys._

  val V1_BODY = s"""{
    "x402Version": 1,
    "error": "X-PAYMENT header is required",
    "accepts": [{
      "scheme": "exact",
      "network": "base-sepolia",
      "maxAmountRequired": "10000",
      "resource": "https://api.example.com/premium-data",
      "description": "Access to premium market data",
      "mimeType": "application/json",
      "payTo": "${PAY_TO}",
      "maxTimeoutSeconds": 60,
      "asset": "0x036CbD53842c5426634e7929541eC2318f3dCF7e",
      "extra": { "name": "USDC", "version": "2" }
    }]
  }"""

  val V2_JSON = s"""{
    "x402Version": 2,
    "error": "PAYMENT-SIGNATURE header is required",
    "resource": { "url": "https://api.example.com/premium-data", "description": "Access to premium market data", "mimeType": "application/json" },
    "accepts": [{
      "scheme": "exact",
      "network": "eip155:84532",
      "amount": "10000",
      "asset": "0x036CbD53842c5426634e7929541eC2318f3dCF7e",
      "payTo": "${PAY_TO}",
      "maxTimeoutSeconds": 60,
      "extra": { "name": "USDC", "version": "2" }
    }],
    "extensions": {}
  }"""

  def resp402(headers:Seq[(String,String)],body:String) = HTTP.Resp(402,headers,body)

  "Networks" should {
    "resolve chain ids" in {
      Networks.chainId("eip155:84532") shouldBe Some(84532L)
      Networks.chainId("base-sepolia") shouldBe Some(84532L)
      Networks.chainId("base-sepolia://") shouldBe Some(84532L)
      Networks.chainId("base_sepolia") shouldBe Some(84532L)
      Networks.chainId("base_sepolia://") shouldBe Some(84532L)
      Networks.chainId("base") shouldBe Some(8453L)
      Networks.chainId("84532") shouldBe Some(84532L)
      Networks.chainId("unknown") shouldBe None
    }

    "convert network id for version" in {
      Networks.networkId(84532L,1) shouldBe "base-sepolia"
      Networks.networkId(84532L,2) shouldBe "eip155:84532"
      Networks.networkId(999999L,1) shouldBe "eip155:999999"
    }

    "parse chain filter" in {
      Networks.parseFilter("any").get shouldBe None
      Networks.parseFilter("").get shouldBe None
      Networks.parseFilter("base-sepolia, base").get shouldBe Some(Set(84532L,8453L))
      Networks.parseFilter("base_sepolia,base").get shouldBe Some(Set(84532L,8453L))
      Networks.parseFilter("nonsense").isFailure shouldBe true
    }

    "have USDC for every network" in {
      Networks.ALL.foreach { n =>
        n.usdc should fullyMatch regex "0x[0-9a-fA-F]{40}"
        n.caip2 shouldBe s"eip155:${n.chainId}"
      }
      Networks.ALL.map(_.chainId).distinct.size shouldBe Networks.ALL.size
    }
  }

  "PaymentRequired" should {
    "parse v1 body" in {
      val pr = PaymentRequired.fromResponse(resp402(Seq(),V1_BODY)).get
      pr.version shouldBe 1
      pr.error shouldBe Some("X-PAYMENT header is required")
      pr.accepts.size shouldBe 1
      val a = pr.accepts.head
      a.scheme shouldBe "exact"
      a.network shouldBe "base-sepolia"
      a.chainId shouldBe Some(84532L)
      a.amount shouldBe BigInt(10000)
      a.amountDecimal shouldBe BigDecimal("0.01")
      a.payTo shouldBe PAY_TO
      a.tokenName shouldBe Some("USDC")
      a.tokenVersion shouldBe Some("2")
      a.isExactEvm shouldBe true
    }

    "parse v2 header" in {
      val pr = PaymentRequired.fromResponse(resp402(Seq((X402.HEADER_V2_REQUIRED,J.encode64(ujson.read(V2_JSON)))),"{}")).get
      pr.version shouldBe 2
      pr.resource.map(_.url) shouldBe Some("https://api.example.com/premium-data")
      pr.accepts.head.network shouldBe "eip155:84532"
      pr.accepts.head.chainId shouldBe Some(84532L)
      pr.accepts.head.amount shouldBe BigInt(10000)
    }

    "prefer v2 header over v1 body in auto mode" in {
      val h = Seq((X402.HEADER_V2_REQUIRED,J.encode64(ujson.read(V2_JSON))))
      PaymentRequired.fromResponse(resp402(h,V1_BODY),"auto").get.version shouldBe 2
      PaymentRequired.fromResponse(resp402(h,V1_BODY),"2").get.version shouldBe 2
      PaymentRequired.fromResponse(resp402(h,V1_BODY),"1").get.version shouldBe 1
    }

    "fail when mode does not match" in {
      PaymentRequired.fromResponse(resp402(Seq(),V1_BODY),"2").isFailure shouldBe true
      PaymentRequired.fromResponse(resp402(Seq(),"{}"),"auto").isFailure shouldBe true
      PaymentRequired.fromResponse(resp402(Seq(),"not json"),"auto").isFailure shouldBe true
    }

    "accept header names case insensitive" in {
      val h = Seq(("payment-required",J.encode64(ujson.read(V2_JSON))))
      PaymentRequired.fromResponse(resp402(h,"")).get.version shouldBe 2
    }

    "round trip JSON for both versions" in {
      val pr1 = PaymentRequired.fromResponse(resp402(Seq(),V1_BODY)).get
      val pr1b = PaymentRequired.parse(pr1.toJson,1).get
      pr1b.accepts.head.amount shouldBe BigInt(10000)
      pr1b.accepts.head.network shouldBe "base-sepolia"

      val pr2 = PaymentRequired.parse(ujson.read(V2_JSON),2).get
      val pr2b = PaymentRequired.parse(pr2.toJson,2).get
      pr2b.accepts.head.amount shouldBe BigInt(10000)
      pr2b.accepts.head.network shouldBe "eip155:84532"
    }

    "detect unsupported payment options" in {
      val sol = ujson.read("""{"scheme":"exact","network":"solana:5eykt4UsFv8P8NJdTREpY1vzqKqZKvdp","amount":"1000","asset":"EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v","payTo":"5Wxg3V6gcmFmmP6SXmGZQAUZPFYsSwoeN2Qewt5BotWz"}""")
      PaymentRequirements.parse(sol,2).get.isExactEvm shouldBe false

      val upto = ujson.read(s"""{"scheme":"upto","network":"eip155:8453","amount":"1000","asset":"${Networks.BASE.usdc}","payTo":"${PAY_TO}","extra":{"name":"USD Coin","version":"2"}}""")
      PaymentRequirements.parse(upto,2).get.isExactEvm shouldBe false

      val permit2 = ujson.read(s"""{"scheme":"exact","network":"eip155:8453","amount":"1000","asset":"${Networks.BASE.usdc}","payTo":"${PAY_TO}","extra":{"name":"USD Coin","version":"2","assetTransferMethod":"permit2"}}""")
      PaymentRequirements.parse(permit2,2).get.isExactEvm shouldBe false
    }
  }

  "Settlement" should {
    "parse PAYMENT-RESPONSE and X-PAYMENT-RESPONSE" in {
      val j = ujson.Obj("success" -> true, "transaction" -> "0xabc", "network" -> "eip155:84532", "payer" -> ADDR_0)
      val s2 = Settlement.fromResponse(HTTP.Resp(200,Seq((X402.HEADER_V2_RESPONSE,J.encode64(j))),"")).get
      s2.success shouldBe true
      s2.transaction shouldBe Some("0xabc")
      s2.payer shouldBe Some(ADDR_0)

      val s1 = Settlement.fromResponse(HTTP.Resp(200,Seq((X402.HEADER_V1_RESPONSE,J.encode64(j))),"")).get
      s1.success shouldBe true
    }

    "return None without header" in {
      Settlement.fromResponse(HTTP.Resp(200,Seq(),"")) shouldBe None
    }

    "parse failure" in {
      val j = ujson.Obj("success" -> false, "errorReason" -> "insufficient_funds", "transaction" -> "")
      val s = Settlement.fromResponse(HTTP.Resp(402,Seq((X402.HEADER_V2_RESPONSE,J.encode64(j))),"")).get
      s.success shouldBe false
      s.errorReason shouldBe Some("insufficient_funds")
      s.transaction shouldBe None
    }
  }
}
