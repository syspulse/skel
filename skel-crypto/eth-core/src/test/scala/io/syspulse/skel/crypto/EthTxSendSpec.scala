package io.syspulse.skel.crypto

import scala.util.{Try,Success,Failure}

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers

import org.web3j.protocol.core.methods.response.TransactionReceipt
import io.syspulse.skel.crypto.eth.Web3jTrace

class EthTxSendSpec extends AnyWordSpec with Matchers {

  // Anvil default account 0. Start anvil on http://localhost:8545 before running.
  implicit val web3: Web3jTrace = Eth.web3(rpcUri = "http://localhost:8545")

  val sk = "0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80"
  val to = "0xa0Ee7A142d267C1f36714E4a8F75612F20a79720"

  def included(r: Try[TransactionReceipt]): TransactionReceipt = {
    withClue(s"send failed: ${r}") {
      r shouldBe a[Success[_]]
    }
    val receipt = r.get
    receipt.getStatus shouldBe "0x1"

    val tx = web3.ethGetTransactionByHash(receipt.getTransactionHash).send().getTransaction
    tx.isPresent shouldBe true
    tx.get.getBlockHash shouldBe receipt.getBlockHash
    tx.get.getBlockNumber shouldBe receipt.getBlockNumber
    receipt
  }

  "Eth.resolveGas" should {
    "decode a direct fee and tip without calling the node" in {
      val dead = Eth.web3(rpcUri = "http://127.0.0.1:1")
      val g = Eth.resolveGas("2 gwei", "1 gwei")(dead)
      g should === (Success((BigInt("2000000000"), BigInt("1000000000"))))

      Eth.resolveGas("10", "100000000")(dead) should === (Success((BigInt(10), BigInt("100000000"))))
      Eth.resolveGas("10.5 wei", "0.005 eth")(dead) should === (Success((BigInt(11), BigInt("5000000000000000"))))
      Eth.resolveGas("10gwei", "2 GWEI")(dead) should === (Success((BigInt("10000000000"), BigInt("2000000000"))))
    }
  }

  "Eth.transaction against local anvil" should {

    "include a plain ETH transfer" in {
      val r = Eth.transaction(
        sk,
        to,
        value = "1 wei",
        gasPrice = "2 gwei",
        gasTip = "1 gwei",
        gasLimit = 21000L,
        data = None,
        chainId = 31337
      )
      val receipt = included(r)
      info(s"tx=${receipt.getTransactionHash} block=${receipt.getBlockNumber}")
    }

    "include a transfer with default gwei fee and tip" in {
      val r = Eth.transaction(
        sk,
        to,
        value = "1 wei",
        gasPrice = "1 gwei",
        gasTip = "0.5 gwei",
        gasLimit = 21000L,
        data = None,
        chainId = 31337
      )
      val receipt = included(r)
      info(s"tx=${receipt.getTransactionHash} block=${receipt.getBlockNumber}")
    }

    "include a transfer priced with market" in {
      val r = Eth.transaction(
        sk,
        to,
        value = "1 wei",
        gasPrice = "market",
        gasTip = "market",
        gasLimit = 21000L,
        data = None,
        chainId = 31337
      )
      val receipt = included(r)
      info(s"tx=${receipt.getTransactionHash} block=${receipt.getBlockNumber}")
    }
  }
}
