package io.syspulse.skel.pay.x402

import scala.util.{Try,Success,Failure}
import com.typesafe.scalalogging.Logger

import org.web3j.crypto.{Credentials,Sign,Keys,StructuredDataEncoder}
import org.web3j.utils.Numeric

import io.syspulse.skel.util.Util
import io.syspulse.skel.crypto.Eth
import io.syspulse.skel.crypto.tool.AppEvm

/** 
 * Wallet: signer for x402 payments. 
 * `sk` is None for address-only wallets (can be used for balance/probe, but not for signing)
 */
case class Wallet(address:String, sk:Option[String] = None) {
  def canSign:Boolean = sk.isDefined
  override def toString = s"Wallet(${address},${if(sk.isDefined) "sk=***" else "readonly"})"
}

object Wallet {
  
  /**
   * Resolves wallet with the same syntax as `skel-crypto` AppEvm `--from`:
   *   sk://<0x64hex>   - private key
   *   sk://<ENV_NAME>  - private key from environment variable
   *   addr://0x...     - address only (cannot sign)
   *   0x...            - address only (cannot sign)
   *   sk://random      - new random key is generated (ad hoc)
   */
  def resolve(from:String):Try[Wallet] = {
    if(from == null || from.trim.isEmpty) 
      return Failure(new IllegalArgumentException("wallet is not specified: use --from=sk://<private key>|sk://<ENV_VAR>|sk://random"))

    if(isRandom(from)) 
      return Try(random())

    AppEvm.resolveFrom(from.trim).map { v =>
      if(AppEvm.isRawKey(v)) 
        Wallet(Credentials.create(v).getAddress(),Some(v))
      else 
        Wallet(v,None)
    }
  }

  def isRandom(from:String):Boolean = from != null && from.trim.equalsIgnoreCase("sk://random")

  def fromKey(sk:String):Wallet = {
    val k = if(sk.startsWith("0x")) sk else "0x"+sk
    Wallet(Credentials.create(k).getAddress(),Some(k))
  }

  // new random wallet (Eth.scala keys)
  def random():Wallet = {
    val kp = Eth.random().get
    fromKey(Util.hex(kp.sk))
  }
}

/**
 * EIP-3009 `TransferWithAuthorization` signing (x402 `exact` scheme on EVM)
 * 
 * Signed with Eth.signEIP712
 */
object Eip3009 {
  val log = Logger(s"${this}")

  val PRIMARY_TYPE = "TransferWithAuthorization"

  val TYPES:Map[String,List[Map[String,String]]] = Map(
    PRIMARY_TYPE -> List(
      Map("name" -> "from", "type" -> "address"),
      Map("name" -> "to", "type" -> "address"),
      Map("name" -> "value", "type" -> "uint256"),
      Map("name" -> "validAfter", "type" -> "uint256"),
      Map("name" -> "validBefore", "type" -> "uint256"),
      Map("name" -> "nonce", "type" -> "bytes32"),
    )
  )

  case class Authorization(
    from:String,
    to:String,
    value:BigInt,
    validAfter:Long,
    validBefore:Long,
    nonce:String
  ) {
    // all numbers are strings to avoid precision loss (uint256)
    def values:Map[String,Any] = Map(
      "from" -> from,
      "to" -> to,
      "value" -> value.toString,
      "validAfter" -> validAfter.toString,
      "validBefore" -> validBefore.toString,
      "nonce" -> nonce
    )

    def toJson:ujson.Value = ujson.Obj(
      "from" -> from,
      "to" -> to,
      "value" -> value.toString,
      "validAfter" -> validAfter.toString,
      "validBefore" -> validBefore.toString,
      "nonce" -> nonce
    )
  }

  object Authorization {
    def parse(v:ujson.Value):Try[Authorization] = Try {
      def s(k:String) = J.str(v,k).getOrElse(throw new Exception(s"missing authorization.${k}"))
      Authorization(s("from"),s("to"),BigInt(s("value")),s("validAfter").toLong,s("validBefore").toLong,s("nonce"))
    }
  }

  def randomNonce():String = {
    val b = new Array[Byte](32)
    Eth.rnd0.nextBytes(b)
    Util.hex(b)
  }

  /** 
   * Signs authorization. 
   * name,version - EIP-712 domain of the token (from `extra`), asset - token contract
   */
  def sign(sk:String,auth:Authorization,name:String,version:String,chainId:Long,asset:String):String = {
    Eth.signEIP712(name,version,chainId,asset,None,TYPES,auth.values,PRIMARY_TYPE,sk)
  }

  /** 
   * Recovers signer address from the signature (used for verification) 
   */
  def recover(sig:String,auth:Authorization,name:String,version:String,chainId:Long,asset:String):Try[String] = Try {
    val json = Eth.toEIP712Message(name,version,chainId,asset,None,TYPES,auth.values,PRIMARY_TYPE)
    val hash = new StructuredDataEncoder(json).hashStructuredData()
    val b = Numeric.hexStringToByteArray(sig)
    if(b.length != 65) throw new Exception(s"invalid signature length: ${b.length}")
    
    val v = if(b(64) < 27) (b(64) + 27).toByte else b(64)
    val sd = new Sign.SignatureData(v,b.slice(0,32),b.slice(32,64))
    val pk = Sign.signedMessageHashToKey(hash,sd)
    "0x" + Keys.getAddress(pk)
  }

  /** 
   * Local verification of payment payload (the same checks which mock facilitator does)
   * Returns payer address
   */
  def verify(auth:Authorization,sig:String,req:PaymentRequirements,now:Long = System.currentTimeMillis() / 1000L):Try[String] = {
    for {
      chainId <- req.chainId.toRight(new Exception(s"unknown network: ${req.network}")).toTry
      name <- req.tokenName.toRight(new Exception("missing extra.name")).toTry
      version <- req.tokenVersion.toRight(new Exception("missing extra.version")).toTry
      _ <- if(auth.to.equalsIgnoreCase(req.payTo)) Success(()) else Failure(new Exception("invalid_exact_evm_payload_recipient_mismatch"))
      _ <- if(auth.value == req.amount) Success(()) else Failure(new Exception("invalid_exact_evm_payload_authorization_value"))
      _ <- if(now >= auth.validAfter) Success(()) else Failure(new Exception("invalid_exact_evm_payload_authorization_valid_after"))
      _ <- if(now < auth.validBefore) Success(()) else Failure(new Exception("invalid_exact_evm_payload_authorization_valid_before"))
      signer <- recover(sig,auth,name,version,chainId,req.asset)
      _ <- if(signer.equalsIgnoreCase(auth.from)) Success(()) else Failure(new Exception("invalid_exact_evm_payload_signature"))
    } yield signer
  }
}
