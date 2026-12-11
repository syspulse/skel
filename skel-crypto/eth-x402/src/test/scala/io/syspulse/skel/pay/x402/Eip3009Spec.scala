package io.syspulse.skel.pay.x402

import scala.util.{Try,Success,Failure}

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers

import io.syspulse.skel.crypto.Eth

object TestKeys {
  // Hardhat/Anvil account #0 and #1 (well-known test keys, real EVM addresses)
  val SK_0 = "0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80"
  val ADDR_0 = "0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266"
  val SK_1 = "0x59c6995e998f97a5a0044966f0945389dc9e86dae88c7a8412f4603b6b78690d"
  val ADDR_1 = "0x70997970C51812dc3A010C7d01b50e0d17dc79C8"

  // payTo from x402 specification example
  val PAY_TO = "0x209693Bc6afc0C5328bA36FaF03C514EF312287C"
  val PAY_TO_2 = "0x857b06519E91e3A54538791bDbb0E22373e36b66"
}

class Eip3009Spec extends AnyWordSpec with Matchers {
  import TestKeys._

  val net = Networks.BASE_SEPOLIA

  def auth(from:String,value:BigInt = 10000,now:Long = 1740672154L) = Eip3009.Authorization(
    from = from,
    to = PAY_TO,
    value = value,
    validAfter = now - 600,
    validBefore = now + 60,
    nonce = "0xf3746613c2d920b5fdabc0856f2aeb2d4f88ee6037b8cc5d04a71a4462f13480"
  )

  def req(amount:BigInt = 10000) = PaymentRequirements(2,"exact",net.caip2,amount,net.usdc,PAY_TO,60,
    ujson.Obj("name" -> net.usdcName, "version" -> net.usdcVersion))

  "Wallet" should {
    "resolve address of known private key" in {
      val w = Wallet.resolve(s"sk://${SK_0}").get
      w.address.toLowerCase shouldBe ADDR_0.toLowerCase
      w.canSign shouldBe true
    }

    "fail on private key from not existing environment variable" in {
      Wallet.resolve("sk://X402_TEST_NOT_EXISTING_VAR").isFailure shouldBe true
    }

    "resolve address only wallet" in {
      val w = Wallet.resolve(s"addr://${ADDR_1}").get
      w.address shouldBe ADDR_1
      w.canSign shouldBe false

      Wallet.resolve(ADDR_1).get.canSign shouldBe false
    }

    "fail on invalid wallet" in {
      Wallet.resolve("").isFailure shouldBe true
      Wallet.resolve("addr://0x123").isFailure shouldBe true
    }

    "generate ad hoc wallet for sk://random" in {
      val w1 = Wallet.resolve("sk://random").get
      val w2 = Wallet.resolve("SK://Random").get
      w1.canSign shouldBe true
      w1.address should fullyMatch regex "(?i)0x[0-9a-f]{40}"
      w1.address should not be w2.address
      Wallet.resolve(s"sk://${w1.sk.get}").get.address shouldBe w1.address
    }

    "generate random wallets with Eth.scala" in {
      val w1 = Wallet.random()
      val w2 = Wallet.random()
      w1.address should not be w2.address
      w1.address should fullyMatch regex "(?i)0x[0-9a-f]{40}"
      w1.canSign shouldBe true
      Wallet.resolve(s"sk://${w1.sk.get}").get.address shouldBe w1.address
    }
  }

  "Eip3009" should {
    "sign TransferWithAuthorization and recover signer" in {
      val a = auth(ADDR_0)
      val sig = Eip3009.sign(SK_0,a,net.usdcName,net.usdcVersion,net.chainId,net.usdc)

      sig should startWith("0x")
      sig.length shouldBe 132

      val signer = Eip3009.recover(sig,a,net.usdcName,net.usdcVersion,net.chainId,net.usdc).get
      signer.toLowerCase shouldBe ADDR_0.toLowerCase
    }

    "produce deterministic signature" in {
      val a = auth(ADDR_0)
      val s1 = Eip3009.sign(SK_0,a,net.usdcName,net.usdcVersion,net.chainId,net.usdc)
      val s2 = Eip3009.sign(SK_0,a,net.usdcName,net.usdcVersion,net.chainId,net.usdc)
      s1 shouldBe s2
    }

    "sign with generated keys (Eth.scala)" in {
      for(i <- 1 to 5) {
        val w = Wallet.random()
        val a = auth(w.address)
        val sig = Eip3009.sign(w.sk.get,a,net.usdcName,net.usdcVersion,net.chainId,net.usdc)
        Eip3009.recover(sig,a,net.usdcName,net.usdcVersion,net.chainId,net.usdc).get.toLowerCase shouldBe w.address.toLowerCase
      }
    }

    "use domain: signature for another chain recovers to another address" in {
      val a = auth(ADDR_0)
      val sig = Eip3009.sign(SK_0,a,net.usdcName,net.usdcVersion,net.chainId,net.usdc)
      val signer = Eip3009.recover(sig,a,Networks.BASE.usdcName,Networks.BASE.usdcVersion,Networks.BASE.chainId,Networks.BASE.usdc).get
      signer.toLowerCase should not be ADDR_0.toLowerCase
    }

    "sign large uint256 values without precision loss" in {
      val big = BigInt("115792089237316195423570985008687907853269984665640564039457584007913129639935")
      val a = auth(ADDR_0,big)
      val sig = Eip3009.sign(SK_0,a,net.usdcName,net.usdcVersion,net.chainId,net.usdc)
      val a2 = a.copy(value = big - 1)
      Eip3009.recover(sig,a,net.usdcName,net.usdcVersion,net.chainId,net.usdc).get.toLowerCase shouldBe ADDR_0.toLowerCase
      Eip3009.recover(sig,a2,net.usdcName,net.usdcVersion,net.chainId,net.usdc).get.toLowerCase should not be ADDR_0.toLowerCase
    }

    "verify valid authorization" in {
      val now = 1740672154L
      val a = auth(ADDR_0,10000,now)
      val sig = Eip3009.sign(SK_0,a,net.usdcName,net.usdcVersion,net.chainId,net.usdc)
      Eip3009.verify(a,sig,req(10000),now).get.toLowerCase shouldBe ADDR_0.toLowerCase
    }

    "reject authorization with wrong signer" in {
      val now = 1740672154L
      // signed by SK_1, but `from` is ADDR_0
      val a = auth(ADDR_0,10000,now)
      val sig = Eip3009.sign(SK_1,a,net.usdcName,net.usdcVersion,net.chainId,net.usdc)
      Eip3009.verify(a,sig,req(10000),now).failed.get.getMessage shouldBe "invalid_exact_evm_payload_signature"
    }

    "reject wrong amount, recipient and expired authorization" in {
      val now = 1740672154L
      val a = auth(ADDR_0,10000,now)
      val sig = Eip3009.sign(SK_0,a,net.usdcName,net.usdcVersion,net.chainId,net.usdc)

      Eip3009.verify(a,sig,req(20000),now).failed.get.getMessage shouldBe "invalid_exact_evm_payload_authorization_value"
      Eip3009.verify(a.copy(to = PAY_TO_2),sig,req(10000),now).failed.get.getMessage shouldBe "invalid_exact_evm_payload_recipient_mismatch"
      Eip3009.verify(a,sig,req(10000),now + 3600).failed.get.getMessage shouldBe "invalid_exact_evm_payload_authorization_valid_before"
      Eip3009.verify(a,sig,req(10000),now - 3600).failed.get.getMessage shouldBe "invalid_exact_evm_payload_authorization_valid_after"
    }

    "generate unique bytes32 nonces" in {
      val nn = (1 to 100).map(_ => Eip3009.randomNonce()).toSet
      nn.size shouldBe 100
      nn.foreach(_ should fullyMatch regex "0x[0-9a-f]{64}")
    }
  }
}
