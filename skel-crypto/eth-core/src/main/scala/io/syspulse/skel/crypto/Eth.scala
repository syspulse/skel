package io.syspulse.skel.crypto

import scala.jdk.CollectionConverters._
import scala.util.{Try,Success,Failure}
import scala.concurrent.{Future,ExecutionContext}
import scala.jdk.FutureConverters._
import os._
import com.typesafe.scalalogging.Logger
import scala.jdk.CollectionConverters
import java.math.BigInteger

import org.bouncycastle.jcajce.provider.digest.Keccak;
import org.bouncycastle.jcajce.provider.digest.SHA3;
import org.bouncycastle.jcajce.provider.asymmetric.ec.BCECPrivateKey

import java.security.Security

import io.syspulse.skel.util.Util
import io.syspulse.skel.crypto.key
import io.syspulse.skel.crypto.eth.abi3.Abi
import java.io.File

import java.nio.charset.StandardCharsets

import org.web3j.crypto.{ECKeyPair,ECDSASignature,Sign,Credentials,WalletUtils,Bip32ECKeyPair,MnemonicUtils,Keys,RawTransaction,TransactionEncoder}
import org.web3j.utils.{Numeric}
import org.web3j.abi.datatypes.generated.Uint8
import org.web3j.crypto
import org.web3j.utils.Convert
import org.web3j.tx.gas.DefaultGasProvider

import org.web3j.protocol.http.HttpService
import org.web3j.tx.TransactionManager
import org.web3j.tx.RawTransactionManager
import org.web3j.tx.response.TransactionReceiptProcessor
import org.web3j.tx.response.PollingTransactionReceiptProcessor
import org.web3j.protocol.core.methods.response.TransactionReceipt
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.methods.request.Transaction
import org.web3j.abi.datatypes
import org.web3j.abi.FunctionEncoder
import org.web3j.abi.TypeReference
import org.web3j.protocol.core.DefaultBlockParameter
import org.web3j.abi.FunctionReturnDecoder
import io.syspulse.skel.crypto.eth.Solidity
import java.security.SecureRandom
import org.web3j.protocol.core.DefaultBlockParameterNumber
import org.web3j.protocol.core.methods.response.EthBlock.Block
import io.syspulse.skel.crypto.eth.SolidityTuple

// Use Web3jTrace instead of Web3j
//import org.web3j.protocol.Web3j
import io.syspulse.skel.crypto.eth.Web3jTrace

object Eth {
  val log = Logger(s"${this}")

  val rnd0 = new SecureRandom()
  import key._
  
  def presig(m:String):Array[Byte] = presig(m.getBytes())
  def presig(m:Array[Byte]):Array[Byte] = {
    val p = "\u0019Ethereum Signed Message:\n" + m.size; 
    Hash.keccak256((Numeric.hexStringToByteArray(p) ++ m).toArray)
  }
  
  def normalize(b0:Array[Byte],sz:Int):Array[Byte] = {
    val b1:Array[Byte] = b0.size match {
      case _ if(b0.size == sz -1) => b0.toArray.+:(0)
      case `sz` => b0
      case _ if(b0.size == sz + 1)  => b0.drop(1)
      case _ => Array.fill(sz - b0.size)(0.toByte) ++ b0
    }
    b1
  }

  def denormalize(sk:SK,pk:PK): ECKeyPair = {
    val sk1:SK = if(sk(0) < 0) Array[Byte](0) ++ sk else sk
    val pk1:PK = if(pk(0) < 0) Array[Byte](0) ++ pk else pk
    new ECKeyPair(new BigInteger(sk1),new BigInteger(pk1)) 
  }

  def normalize(kk:ECKeyPair):(SK,PK) = {
    val skb = kk.getPrivateKey().toByteArray
    val sk:Array[Byte] = skb.size match {
      case 31 => skb.toArray.+:(0)
      case 32 => skb
      case 33 => skb.drop(1)
      case _ => Array.fill(32 - skb.size)(0.toByte) ++ skb
    }
    val pkb = kk.getPublicKey().toByteArray
    val pk:Array[Byte] = pkb.size match {
      case 63 => pkb.toArray.+:(0)
      case 64 => pkb
      case 65 => pkb.drop(1)
      case _ => Array.fill(64 - pkb.size)(0.toByte) ++ pkb
    }
    (sk,pk) 
  }

  def generate(sk:Array[Byte]):Try[KeyPair] = { 
    val kk = ECKeyPair.create(sk)
    val nkk = normalize(kk)
    Success(KeyECDSA(nkk._1,nkk._2))
  }
  
  def generate(sk:String):Try[KeyPair] = { 
    generate(Numeric.hexStringToByteArray(sk))    
  }

  // generate random
  def generateRandom():Try[KeyPair] = { 
    val kk = Keys.createEcKeyPair(); 
    val nkk = normalize(kk)
    Success(KeyECDSA(nkk._1,nkk._2))
  }

  // BouncyCastle has a problem with random keys in tests  
  def random():Try[KeyPair] = { 
    val sk = Array.fill(32)(rnd0.nextInt(256).toByte)
    generate(sk)
  }

  // derive new Secure Keys from PrivateKey
  def deriveKey(sk:String, msg:String, nonce:Long = -1L):String = {
    val sig = sign(msg,(if(nonce == -1L) msg else s"${msg}:${nonce}"))
    Util.sha256(sig)
  }

  def address(pk:String):String = address(Numeric.hexStringToByteArray(pk))
  def address(pk:PK):String = Util.hex(Hash.keccak256(pk).takeRight(20))

  // compatible with OpenSSL signature encoding
  def fromSig(rs:String):(String,String) = { 
    if(rs==null || rs.trim.isBlank || !rs.contains(":")) return ("","")
    val (r,s) = rs.split(":").toList match { 
      case r::s::Nil => (r,s)
      case r::s::_ => (r,s)
      case _ => ("","")
    }
    (r,s)
  }

  def toSig(sig: ECDSASignature):String = s"${Util.hex(sig.r.toByteArray)}:${Util.hex(sig.s.toByteArray)}"

  def sign(m:String,sk:String):String = {
    if(m==null) return ""
    sign(m.getBytes(),Numeric.hexStringToByteArray(sk))
  }

  def sign(m:String,sk:SK):String = {
    if(m==null) return ""
    sign(m.getBytes(),sk)
  }

  def sign(m:Array[Byte],sk:SK):String = {
    if(m==null || sk==null) return ""
    
    val kk = ECKeyPair.create(sk)
    toSig(kk.sign(presig(m)))
  }

  def verify(m:String,sig:String,pk:String):Boolean = verify(m.getBytes(),sig,pk)
  def verify(m:String,sig:String,pk:PK):Boolean = verify(m.getBytes(),sig,Util.hex(pk))
  def verify(m:Array[Byte],sig:String,pk:PK):Boolean = verify(m,sig,Util.hex(pk))  
  
  def verify(m:Array[Byte],sig:String,pk:String):Boolean = verifyAddress(m,sig,address(pk))  
  def verifyAddress(m:String,sig:String,addr:String):Boolean = verifyAddress(m.getBytes(),sig,addr)

  def verifyAddress(m:Array[Byte],sig:String,addr0:String):Boolean = {
    if(m==null || sig==null || sig.isEmpty || addr0==null || addr0.isEmpty ) return false

    val addr = addr0.toLowerCase
    val rs = Eth.fromSig(sig)
    try {
        val signature = new ECDSASignature(new BigInteger(Numeric.hexStringToByteArray(rs._1)),new BigInteger(Numeric.hexStringToByteArray(rs._2)))
        val h = presig(m)
        val r1 = Sign.recoverFromSignature(0,signature,h)
        val r2 = Sign.recoverFromSignature(1,signature,h)
      
        //The right way is probably to migrate to signed BigInteger(1,r1.toByteArray)
        address(normalize(r1.toByteArray,64)) == addr || address(normalize(r2.toByteArray,64)) == addr
    } catch {
      case e:Exception => false
    }
  }

  // return (SK,PK)
  def readKeystore(keystorePass:String,keystoreFile:String):Try[KeyPair] = {
    try {
      val c = WalletUtils.loadCredentials(keystorePass, keystoreFile)
      // I have no idea why web3j adds extra 00 to make PK 65 bytes !?
      Success(KeyECDSA(c.getEcKeyPair().getPrivateKey().toByteArray,c.getEcKeyPair().getPublicKey().toByteArray.takeRight(64)))
    }catch {
      case e:Exception => Failure(e)
    }
  }

  // some "magic" to move generated file
  def writeKeystore(sk:SK,pk:PK,keystorePass:String,keystoreFile:String):Try[String] = {
    try {
      val f = new File(keystoreFile)
      val dir = Option(f.getParent()).getOrElse("./")
      val file = f.getName()
      val generatedFileName = 
        WalletUtils.generateWalletFile(keystorePass,Eth.denormalize(sk,pk),new File(dir),! keystorePass.isBlank)
      
      f.delete()
      val newFile = dir + "/" + generatedFileName
      os.move(Path(newFile,os.pwd),Path(keystoreFile,os.pwd),true)

      Success(Path(keystoreFile,os.pwd).toString())

    }catch {
      case e:Exception => Failure(e)
    }
  }

  def generateFromMnemo(mnemonic:String,mnemoPass:String = null):Try[KeyPair] = {
    try {
      val c = WalletUtils.loadBip39Credentials(mnemoPass, mnemonic)
      // I have no idea why web3j adds extra 00 to make PK 65 bytes !?
      Success(KeyECDSA(c.getEcKeyPair().getPrivateKey().toByteArray,c.getEcKeyPair().getPublicKey().toByteArray.takeRight(64)))
    }catch {
      case e:Exception => Failure(e)
    }
  }

  def generateFromMnemoMetamask(mnemonic:String):Try[KeyPair] = 
    generateFromMnemoPath(mnemonic,"m/44'/60'/0'/0")

  def generateFromMnemoPath(mnemonic:String,derivation:String, mnemoPass:String = null):Try[KeyPair] = {
    // def   m/44'/60'/0'/1
    //       m/44'/60'/0'/0
    val ss = derivation.split("/")
    
    if(ss.size < 2) return Failure(new Exception(s"invalid derivation path: '${derivation}'"))
    if(ss(0) != "m") return Failure(new Exception(s"invalid derivation path start: '${derivation}'"))

    val derivationPath = ss.tail.foldLeft(Array[Int]())( (path,part) => {
      val bits = 
        if(part.endsWith("'")) 
          part.stripSuffix("'").toInt | Bip32ECKeyPair.HARDENED_BIT 
        else 
          part.toInt
      path :+ bits
    }) :+ 0

    //println(s"${derivationPath.toList}")
    //val derivationPath = Seq(44 | Bip32ECKeyPair.HARDENED_BIT, 60 | Bip32ECKeyPair.HARDENED_BIT, 0 | Bip32ECKeyPair.HARDENED_BIT, 0, 0).toArray
    //println(s"${Seq(44 | Bip32ECKeyPair.HARDENED_BIT, 60 | Bip32ECKeyPair.HARDENED_BIT, 0 | Bip32ECKeyPair.HARDENED_BIT, 0, 0).toList}")

    try {
      val master = Bip32ECKeyPair.generateKeyPair(MnemonicUtils.generateSeed(mnemonic, mnemoPass));
      val  derived = Bip32ECKeyPair.deriveKeyPair(master, derivationPath);

      val c = Credentials.create(derived)
      // I have no idea why web3j adds extra 00 to make PK 65 bytes !?
      Success(KeyECDSA(c.getEcKeyPair().getPrivateKey().toByteArray,c.getEcKeyPair().getPublicKey().toByteArray.takeRight(64)))
    }
    catch {
      case e:Exception => Failure(e)
    }
  }

  def parseMetamaskSignatureData(sig:Array[Byte]):SignatureEth = {
    var v = sig(64)
    if (v < 27) {
      v = (v.toInt + 27).toByte
    }

    val r = sig.take(32)
    val s = sig.drop(32).take(32)
    //new Sign.SignatureData(v, r, s)
    SignatureEth(r,s,v)
  }
  
  def signMetamask(msg:String,kp:KeyPair) = {
    val ecKP = ECKeyPair.create(kp.sk)
    val sig:Sign.SignatureData = Sign.signPrefixedMessage(msg.getBytes(), ecKP);
    SignatureEth(sig.getR(),sig.getS(),sig.getV())
  }

  def recoverMetamask(msg:String,sigData:Array[Byte]):Try[PK] = {
    recoverMetamask(msg,parseMetamaskSignatureData(sigData))
  }

  def recoverMetamask(msg:String,sig:SignatureEth):Try[PK] = {
    val sigData:Sign.SignatureData = new Sign.SignatureData(sig.getV(),sig.r,sig.s)
    val key = Sign.signedPrefixedMessageToKey(msg.getBytes(),sigData)
    Success(Eth.normalize(key.toByteArray(),64))
  }

  // =============================================================================== Wallet ========

  def web3(rpcUri:String = "http://localhost:8545"):Web3jTrace = {
    Web3jTrace.build(new HttpService(rpcUri))
  }

  def percentageToWei(v:BigInt,percentage:String):Double = {
    val current = v.toDouble
    val gasNew = if(percentage.trim.startsWith("+") || percentage.trim.startsWith("-")) {
      current + current * (percentage.trim.stripSuffix("%").toDouble / 100.0 )
    } else {
      current * (percentage.trim.stripSuffix("%").toDouble / 100.0 )
    }
    if(gasNew < 0.0)
      0.0
    else
      gasNew
  }

  // "10" and "100000000" are wei. "10.5 wei", "2 gwei", "0.005 eth" name the unit.
  // A fractional wei amount rounds to the nearest wei.
  private val Amount = """^([+-]?(?:\d+(?:\.\d+)?|\.\d+))([a-z]+)?$""".r

  def amountToWei(amount:String, unit:Convert.Unit):BigInt =
    BigInt(Convert.toWei(amount, unit).setScale(0, java.math.RoundingMode.HALF_UP).toBigInteger)

  def unitToWei(amount:String, unit:String):Try[BigInt] = unit match {
    case "eth" | "ether" =>
      Success(amountToWei(amount, Convert.Unit.ETHER))
    case u =>
      Try(Convert.Unit.fromString(u)).map(unit => amountToWei(amount, unit))
  }

  def strToWei(v:String)(implicit web3:Web3jTrace):Try[BigInt] = {
    v.trim.toLowerCase.split("\\s+").toList match {
      case "" :: Nil | "0" :: Nil =>
        Success(0)

      case ("current" | "market") :: Nil =>
        getGasPrice()(web3)

      case percentage :: Nil if percentage.endsWith("%") =>
        getGasPrice()(web3).map { price =>
          BigDecimal.valueOf(percentageToWei(price, percentage)).toBigInt
        }

      case amount :: unit :: _ =>
        unitToWei(amount, unit)

      case Amount(amount, null) :: Nil =>
        Success(amountToWei(amount, Convert.Unit.WEI))

      case Amount(amount, unit) :: Nil =>
        unitToWei(amount, unit)

      case _ =>
        Failure(new IllegalArgumentException(s"invalid amount: ${v}"))
    }
  }

  // Fee and tip use the same units as value: wei when omitted, otherwise wei/gwei/eth.
  def strGasToWei(v:String)(implicit web3:Web3jTrace):Try[BigInt] = strToWei(v)

  // 11155111 - Sepolia
  def signTx(sk:String, to:String, value:String, nonce:Long = 0, 
             gasPrice:String = "20 gwei", gasTip:String = "5 gwei", gasLimit:Long = 21000,
             data:Option[String] = None,
             chainId:Long = 11155111)(implicit web3:Web3jTrace):Try[String] = 
    for {
      nonceTx <- if(nonce == -1 ) getNonce(Credentials.create(sk).getAddress()) else Success(nonce)
      value <- strToWei(value)
      gas <- resolveGas(gasPrice, gasTip)
      hash <- signTransaction(sk,
             to, 
             value,
             nonceTx, 
             gas._1, 
             gas._2,
             gasLimit,
             data,
             chainId)
    } yield hash
  
  def signTransaction(sk:String, to:String, value:BigInt, nonce:Long, 
             gasPrice:BigInt, gasTip:BigInt, gasLimit:Long = 21000,
             data:Option[String] = None,
             chainId:Long = 11155111):Try[String] = {
    
    val rawTx: RawTransaction = if(data.isDefined)
      RawTransaction.createTransaction(
        chainId,
        BigInteger.valueOf(nonce), 
        BigInteger.valueOf(gasLimit), 
        to,            
        value.bigInteger,
        data.get,
        gasTip.bigInteger,
        gasPrice.bigInteger
      )
    else 
      RawTransaction.createEtherTransaction(
        chainId,
        BigInteger.valueOf(nonce), 
        BigInteger.valueOf(gasLimit),
        to,            
        value.bigInteger,
        gasTip.bigInteger,
        gasPrice.bigInteger
      )
    
    val signedMessage = TransactionEncoder.signMessage(
      rawTx, 
      chainId, 
      Credentials.create(sk)
    )

    Success(Numeric.toHexString(signedMessage))
  }

  def transaction(sk:String, to:String, value:String, 
             gasPrice:String = "20 gwei", gasTip:String = "5 gwei", gasLimit:Long = 21000,
             data:Option[String] = None, nonce:Long = -1,
             chainId:Long = 11155111)(implicit web3:Web3jTrace):Try[TransactionReceipt] = {
    
    val cred: Credentials = Credentials.create(sk)

    for {
      nonceTx <- if(nonce == -1 ) getNonce(cred.getAddress()) else Success(nonce)
      valueWei <- strToWei(value)
      gas <- resolveGas(gasPrice, gasTip)
      sig <- {
        log.info(s"signTransaction: ${sk}, ${to}, value=${valueWei}, nonce=${nonceTx}, fee.base=${gas._1}, fee.tip=${gas._2}, limit=${gasLimit}, data=${data}, chainId=${chainId}")
        signTransaction(sk,
             to, 
             valueWei,
             nonceTx, 
             gas._1, 
             gas._2,
             gasLimit,
             data,
             chainId)
      }
      r <- transaction(sig)
    } yield r
  }

  // Raw transaction (Blocking until hash is returned !)
  def transaction(sig:String)(implicit web3:Web3jTrace):Try[TransactionReceipt] = {
        
    for {
      r <- Success(web3.ethSendRawTransaction(sig).send())
      
      txHash <- {    
        val txHash = r.getTransactionHash()

        if(txHash == null) {
          //log.error(s"Tx[${to},${valueWei},${gasPriceWei}/${gasTipWei}]: ${r.getError().getMessage()}")
          throw new Exception(r.getError().getMessage())
        } 
        
        log.info(s"Tx(${sig}): txHash = ${txHash}")
        Success(txHash)
      }
      
      txReceipt <- {
        val receiptProcessor:TransactionReceiptProcessor = new PollingTransactionReceiptProcessor(
          web3, 
          TransactionManager.DEFAULT_POLLING_FREQUENCY, 
          TransactionManager.DEFAULT_POLLING_ATTEMPTS_PER_TX_HASH
        )
        
        val txReceipt:TransactionReceipt = receiptProcessor.waitForTransactionReceipt(txHash)
        log.debug(s"Tx(${txHash}): receipt = ${txReceipt}")
        
        if(txReceipt.getStatus() != "0x1") {
          new Exception(s"${txHash}: failed with status=${txReceipt.getStatus()}")
        } 
        Success(txReceipt)
      }
    } yield txReceipt
    
  }

  def send(sig:String)(implicit web3:Web3jTrace):Try[String] = {
    for {
      r <- Success(web3.ethSendRawTransaction(sig).send())
      
      txHash <- {    
        val txHash = r.getTransactionHash()

        if(txHash == null) {
          //log.error(s"Tx[${to},${valueWei},${gasPriceWei}/${gasTipWei}]: ${r.getError().getMessage()}")
          throw new Exception(r.getError().getMessage())
        } 
        
        log.info(s"txHash: ${txHash}")
        Success(txHash)
      }      
    } yield txHash
  }

  def receipt(txHash:String)(implicit web3:Web3jTrace):Try[TransactionReceipt] = Try {
    val response = web3.ethGetTransactionReceipt(txHash).send()
    if(response.hasError())
      throw new Exception(s"${txHash}: ${response.getError().getMessage()}")

    val found = response.getTransactionReceipt()
    val txReceipt = if(found.isPresent()) found.get() else {
      val pending = Try(web3.ethGetTransactionByHash(txHash).send().getTransaction().isPresent()).getOrElse(false)
      if(pending)
        throw new Exception(s"${txHash}: pending, receipt not available")
      else
        throw new Exception(s"${txHash}: receipt not found")
    }
    log.info(s"txReceipt: ${txReceipt}")
    txReceipt
  }

  // -----------------------------------------------------------------------------
  def contract(sk:String, contract:String, data:String,  value:String,
             gasPrice:String, gasTip:String, gasLimit:Long = 21000,             
             chainId:Long = 11155111, rpcUri:String = "http://localhost:8545") = 
    sendContract(sk,
             contract, data,
             Convert.toWei(value,Convert.Unit.ETHER).toBigInteger(),
             Convert.toWei(gasPrice,Convert.Unit.GWEI).toBigInteger(), 
             Convert.toWei(gasTip,Convert.Unit.GWEI).toBigInteger(),
             gasLimit,
             chainId,
             rpcUri) 


  def sendContract(sk:String, contract:String, data:String,value:BigInt,
             gasPrice:BigInt, gasTip:BigInt, gasLimit:Long = 21000,             
             chainId:Long = 11155111, rpcUri:String = "http://localhost:8545"):Try[TransactionReceipt] = {
    
    val web3 = Eth.web3(rpcUri)
    val ver = web3.web3ClientVersion().send()
    val id = web3.netVersion().send().getNetVersion();
    log.info(s"web3: ${ver}/${id}")

    val cred: Credentials = Credentials.create(sk)
    
    val txManager:TransactionManager = new RawTransactionManager(web3, cred, chainId)

    val r = try {
      txManager.sendEIP1559Transaction(
        chainId,
        gasTip.bigInteger,
        gasPrice.bigInteger,
        BigInteger.valueOf(gasLimit),
        contract,
        data,
        value.bigInteger,
        true
      )
    } catch {
      case e:Exception =>
        return Failure(e)
    }

    val txHash = r.getTransactionHash()

    if(txHash == null) {
      log.error(s"Tx[${contract},${value},${gasPrice}/${gasTip}]: ${r.getError().getMessage()}")
      return(Failure(new Exception(r.getError().getMessage())))
    }

    log.info(s"txHash: ${txHash}")
    
    val receiptProcessor:TransactionReceiptProcessor = new PollingTransactionReceiptProcessor(
      web3, 
      TransactionManager.DEFAULT_POLLING_FREQUENCY, 
      TransactionManager.DEFAULT_POLLING_ATTEMPTS_PER_TX_HASH
    )
    
    val txReceipt:TransactionReceipt = receiptProcessor.waitForTransactionReceipt(txHash)
    if(txReceipt.getStatus() != "0x1") {
      return Failure(new Exception(s"${txHash}: failed with status=${txReceipt.getStatus()}"))
    }
    Success(txReceipt)
  }
  
  def getGasPrice(rpcUri:String = "http://localhost:8545"):Try[BigInt] = { 
    getGasPrice()(Eth.web3(rpcUri))
  }

  // Base fee of the block Anvil is about to mine. A max fee below this is left in the pool
  // while eth_sendRawTransaction still mines an empty block.
  def getBlockBaseFee(tag:DefaultBlockParameter)(implicit web3:Web3jTrace):Option[BigInt] =
    Try {
      val block = web3.ethGetBlockByNumber(tag, false).send().getBlock()
      if(block == null || block.getBaseFeePerGasRaw() == null) None
      else Some(BigInt(block.getBaseFeePerGas()))
    }.getOrElse(None)

  def maxPriorityFee()(implicit web3:Web3jTrace):Try[BigInt] = Try {
    val r = web3.ethMaxPriorityFeePerGas().send()
    if(r.hasError()) throw new Exception(r.getError().getMessage())
    BigInt(r.getMaxPriorityFeePerGas())
  }

  // A direct fee or tip is decoded to wei with no RPC. "market"/"current", "base", and "%"
  // are the only forms that read the node: market uses eth_gasPrice / eth_maxPriorityFeePerGas,
  // base uses the pending block base fee, and % is a fraction of eth_gasPrice.
  def resolveGas(gasPrice:String, gasTip:String)(implicit web3:Web3jTrace):Try[(BigInt,BigInt)] = {
    def kind(v:String): String = v.trim.toLowerCase match {
      case "market" | "current" => "market"
      case "base" => "base"
      case s if s.endsWith("%") => "%"
      case _ => "wei"
    }

    if(kind(gasPrice) == "wei" && kind(gasTip) == "wei") {
      for {
        fee <- strGasToWei(gasPrice)
        tip <- strGasToWei(gasTip)
      } yield {
        log.info(s"gas maxFeePerGas=${fee} maxPriorityFeePerGas=${tip} (fee='${gasPrice}', tip='${gasTip}')")
        (fee, tip)
      }
    } else {
      val base = getBlockBaseFee(DefaultBlockParameterName.PENDING)
        .orElse(getBlockBaseFee(DefaultBlockParameterName.LATEST))
        .getOrElse(BigInt(0))

      for {
        tip0 <- kind(gasTip) match {
          case "market" => maxPriorityFee().recover { case _ => BigInt("1000000000") }
          case "base" => Success(base)
          case _ => strGasToWei(gasTip)
        }
        fee0 <- kind(gasPrice) match {
          case "market" => getGasPrice().map(_.max(base * 2 + tip0)).recover { case _ => base * 2 + tip0 }
          case "base" => Success(base)
          case _ => strGasToWei(gasPrice)
        }
      } yield {
        val fee = fee0.max(base + tip0)
        val room = (fee - base).max(BigInt(0))
        val tip = if(tip0 > room) room else tip0
        log.info(s"gas baseFee=${base} maxFeePerGas=${fee} maxPriorityFeePerGas=${tip} (fee='${gasPrice}', tip='${gasTip}')")
        (fee, tip)
      }
    }
  }

  def getBaseFee(gasPrice:BigInt, gasTip:BigInt)(implicit web3:Web3jTrace):BigInt = {
    val base = getBlockBaseFee(DefaultBlockParameterName.PENDING)
      .orElse(getBlockBaseFee(DefaultBlockParameterName.LATEST))
      .getOrElse(BigInt(0))
    val need = base + gasTip
    if(gasPrice >= need) gasPrice
    else {
      log.info(s"raise maxFeePerGas ${gasPrice} -> ${need} to cover baseFee ${base}")
      need
    }
  }

  def getGasPrice()(implicit web3:Web3jTrace):Try[BigInt] = {     
    // val ver = web3.web3ClientVersion().send()
    // val id = web3.netVersion().send().getNetVersion();
    // log.info(s"web3: ${ver}/${id}")
    
    val r = try {
      web3.ethGasPrice().send()
    } catch {
      case e:Exception => return Failure(e)
    }

    r.hasError() match {
      case false => 
        Success(BigInt(r.getGasPrice()))
      case true =>
        Failure(new Exception(r.getResult()))
    }
  }

  def getNonce(addr:String,block:Option[Long] = None)(implicit web3:Web3jTrace):Try[Long] = {
    val nonce = try {
      Success(
        web3.ethGetTransactionCount(addr,web3Block(block)).send().getTransactionCount().longValue()
      )
    } catch {
      case e:Exception => Failure(e)
    }
    nonce
  }

  def getBalance(addr:String,block:Option[Long] = None)(implicit web3:Web3jTrace):Try[BigInt] = {
    val bal = try {
      Success(
        BigInt(web3.ethGetBalance(addr,web3Block(block)).send().getBalance())
      )
    } catch {
      case e:Exception => Failure(e)
    }
    bal
  }

  def getBalanceAsync(addr:String,block:Option[Long] = None)(implicit web3:Web3jTrace,ec: ExecutionContext):Future[BigInt] = {
    web3
      .ethGetBalance(addr,web3Block(block)).sendAsync()
      .asScala
      .map(r => BigInt(r.getBalance()))
  }

  // input is calldata and must be already encoded
  def estimateGas(from:String,contractAddress:String,input:String)(implicit web3:Web3jTrace):Try[BigInt] = {
    val tx = Transaction.createEthCallTransaction(from, contractAddress, input)

    for {
      r <- Success(web3.ethEstimateGas(tx).send())
      
      cost <- {
        if(r.hasError()) {
          throw new Exception(s"RPC error: [${contractAddress}]: ${r.getError().getCode()}: ${r.getError().getMessage()}")
        }

        val cost = r.getAmountUsed()

        if(cost == null) {
          //log.error(s"Tx[${to},${valueWei},${gasPriceWei}/${gasTipWei}]: ${r.getError().getMessage()}")
          throw new Exception(r.getError().getMessage())
        } 
        
        log.info(s"${contractAddress}: ${input}: cost=${cost}")
        Success(cost)
      }      
    } yield cost
  }

  //
  def estimateFunc(
    from:String,
    contractAddress:String,
    func:String,
    abiDef:String,
    inputs:Seq[Any]    
    )(implicit web3:Web3jTrace):Try[BigInt] = {

    val abi = Abi.parse(abiDef)
    val inputsParsed:Seq[datatypes.Type[_]] = abi.getInputs(func,inputs)
    val outputsParsed:Seq[TypeReference[_]] = abi.getOutputs(func)

    estimateFunc(from,contractAddress,func,inputsParsed,outputsParsed)
  }

  protected def estimateFunc(
    from:String,
    contractAddress:String,
    func:String,
    inputs:Seq[datatypes.Type[_]],
    outputs:Seq[TypeReference[_]]
    )(implicit web3:Web3jTrace):Try[BigInt] = {

    // val inputParameters = List[datatypes.Type[_]]().asJava
    // val outputParameters = List[TypeReference[_]](new TypeReference[datatypes.generated.Uint256](){}).asJava
    val inputParameters = inputs.asJava
    val outputParameters = outputs.asJava
    val function = new datatypes.Function(func, inputParameters , outputParameters)
    val encodedFunction = FunctionEncoder.encode(function)

    estimateGas(from,contractAddress,encodedFunction)    
  }

  def web3Block(block:Option[Long] = None)(implicit web3:Web3jTrace):DefaultBlockParameter = {
    block match {
      case Some(b) if(b == -2L) => DefaultBlockParameterName.PENDING
      case Some(b) if(b == -1L) => DefaultBlockParameterName.EARLIEST
      case Some(b) => new DefaultBlockParameterNumber(b)
      case None => DefaultBlockParameterName.LATEST
    }
  }

  def call(from:String, contractAddress:String, inputData:String, outputType:Option[String] = None, block:Option[Long] = None)(implicit web3:Web3jTrace):Try[String] = {
    val tx = Transaction.createEthCallTransaction(from, contractAddress, inputData)

    for {
      r <- Try(web3.ethCall(tx,web3Block(block)).send())
      
      result <- {
        if(r.hasError()) {          
          Failure(new Exception(s"RPC error: [${block}]: ${r.getError().getCode()}: ${r.getError().getMessage()}"))
        } 
        else
        if(r.isReverted()) {          
          Failure(new Exception(s"RPC reverted: [${block}]: ${r.getRevertReason()}"))
        }
        else {
          val result = r.getValue()

          if(result == null) {
            //log.error(s"Tx[${to},${valueWei},${gasPriceWei}/${gasTipWei}]: ${r.getError().getMessage()}")
            // throw new Exception(s"${contractAddress}: data=${inputData}: result=${result}")
            Failure(new Exception(s"${contractAddress}: data=${inputData}: result=${result}"))
          } else {
          
            log.info(s"call: ${block}: ${from} -> ${contractAddress}: data=${inputData}: result=${Util.trunc(result,256)} (outputType=${outputType})")
            
            if(outputType.isDefined && ! outputType.get.isEmpty()) {
              SolidityTuple.decodeResult(result,outputType.get)
            } else {
              Success(result)
            }
          }
        }
      }      
    } yield result
  }

  def callAsync(from:String,contractAddress:String,inputData:String,outputType:Option[String] = None, block:Option[Long] = None)(implicit web3:Web3jTrace,ec:ExecutionContext):Future[String] = {
    val tx = Transaction.createEthCallTransaction(from, contractAddress, inputData)

    for {
      r <- web3.ethCall(tx,web3Block(block)).sendAsync().asScala
      
      result <- {
        if(r.hasError()) {
          //throw new Exception(r.getError().getMessage())
          Future.failed(new Exception(s"RPC error: [${block}]: ${r.getError().getCode()}: ${r.getError().getMessage()}"))
        }
        else
        if(r.isReverted()) {
          //throw new Exception(s"reverted: ${r.getRevertReason()}")
          Future.failed(new Exception(s"RPC reverted: [${block}]: ${r.getRevertReason()}"))
        }
        else {
          val result = r.getValue()

          if(result == null) {
            //log.error(s"Tx[${to},${valueWei},${gasPriceWei}/${gasTipWei}]: ${r.getError().getMessage()}")
            //throw new Exception(s"${contractAddress}: data=${inputData}: result=${result}")
            Future.failed(new Exception(s"${contractAddress}: [${block}]: data=${inputData}: result=${result}"))
          } else {
          
            log.info(s"call-async: ${block}: ${from} -> ${contractAddress}: data=${inputData}: result=${Util.trunc(result,256)} (outputType=${outputType})")
            
            if(outputType.isDefined && ! outputType.get.isEmpty()) {
              Future(
                SolidityTuple.decodeResult(result,outputType.get).get
              )
            } else {
              Future.successful(result)
            }
          }
        }
      }      
    } yield result
  }

  def hexToUtf8String(hex: String): String = {    
    val cleanHex = hex.stripPrefix("0x")
    // no data
    if(cleanHex.isEmpty) return ""

    val bytes = cleanHex.sliding(2, 2).toArray.map(Integer.parseInt(_, 16).toByte)    
    val ref = Seq(new TypeReference[datatypes.Utf8String]() {})
      .toList
      .asInstanceOf[List[TypeReference[datatypes.Type[_]]]]
      .asJava
    
    val decodedList = FunctionReturnDecoder.decode(hex,ref)
    
    // Extract the string value
    decodedList.get(0).getValue.asInstanceOf[String]
  }
    
  def estimate(from:String,contractAddress:String,func:String,params:Seq[String])(implicit web3:Web3jTrace):Try[BigInt] = {
    val (encodedFunction,outputType) = encodeFunction(func,params)
    estimateGas(from,contractAddress,encodedFunction)
  }

  def callFunction(from:String,contractAddress:String,func:String,params:Seq[String],block:Option[Long] = None)(implicit web3:Web3jTrace):Try[String] = {
    val (encodedFunction,outputType) = Solidity.encodeFunctionWithoutOutputType(func,params)

    for {
      //r <- call(from,contractAddress,encodedFunction,outputType = Some(outputType),block)
      rEncoded <- call(from,contractAddress,encodedFunction,outputType = None,block)

      //r <- Solidity.decodeResult(r,outputType)
      rDecoded <- SolidityTuple.decodeResult(rEncoded,outputType)
    } yield rDecoded
  }

  def callFunctionAsync(from:String,contractAddress:String,func:String,params:Seq[String],block:Option[Long] = None)(implicit web3:Web3jTrace,ec:ExecutionContext):Future[String] = {    
    for {
      (encodedFunction,outputType) <- {
        try {
          Future.successful(Solidity.encodeFunctionWithoutOutputType(func,params))
        } catch {
          case e:Exception => Future.failed(e)
        }
      }
      
      rEncoded <- callAsync(from,contractAddress,encodedFunction,outputType = None,block)
      rDecoded <- Future.fromTry(SolidityTuple.decodeResult(rEncoded,outputType))
    } yield rDecoded
  }

  def callFunctionWithParams(from:String,contractAddress:String,func:String,params:String)(implicit web3:Web3jTrace):Try[String] = {
    callFunction(from,contractAddress,func,if(params.isEmpty) Seq.empty else params.split("\\s+").toSeq)
  }
    
  def encodeFunction(func:String,params:Seq[String]):(String,String) = {
    val (encodedFunction,outputType) = Solidity.encodeFunctionWithOutputType(func,params)    
    (encodedFunction,outputType)
  }

  def encodeFunctionWithParams(func:String,params:String):(String,String) = {
    encodeFunction(func,if(params.isEmpty) Seq.empty else params.split("\\s+").toSeq)
  }

  def traceCall(from:String,to:String,func:String,params:Seq[String],tracer:String,tracerConfig:Map[String,Any],block:Option[String] = None)(implicit web3:Web3jTrace):Try[String] = {
    for {
      (data,_) <- Try { Eth.encodeFunction(func,params) }
      
      r <- Try{ 
          web3.traceCall(from,to,data,tracer,tracerConfig.asJava,block.getOrElse("latest"))
        }
      r <- Try{ r.send() }
      r <- Try{ 
        if(r.hasError())
          throw new Exception(s"RPC error: [${block}]: ${r.getError().getCode()}: ${r.getError().getMessage()}: ${r.getError().getData()}")
        else
          r.getResult() 
      }
    } yield r.toString()
  }

  def traceCallAsync(from:String,to:String,func:String,params:Seq[String],tracer:String,tracerConfig:Map[String,Any],block:Option[String] = None)(implicit web3:Web3jTrace,ec:ExecutionContext):Future[String] = {
    for {
      (data,_) <- Future { Eth.encodeFunction(func,params) }      
      r <-  web3.traceCall(from,to,data,tracer,tracerConfig.asJava,block.getOrElse("latest")).sendAsync().asScala
      r <- {
        if(r.hasError())
          throw new Exception(s"RPC error: [${block}]: ${r.getError().getCode()}: ${r.getError().getMessage()}: ${r.getError().getData()}")
        else
          Future.successful(r.getResult())
      }
    } yield r.toString()
  }

  def traceTx(tx:String,tracer:String = "callTracer",tracerConfig:Map[String,Any] = Map())(implicit web3:Web3jTrace):Try[String] = {
    for {      
      r <- Try{
          log.info(s"traceTx: ${tx}: ${tracer}: ${tracerConfig} -> ${web3}")
          web3.traceTransaction(tx,tracer,tracerConfig.asJava)
        }
      r <- Try{ r.send() }
      r <- Try{ 
        if(r.hasError()) {
          log.warn(s"${tx}: ${r.getError().getCode()}: ${r.getError().getMessage()}: ${r.getError().getData()}")
          throw new Exception(s"RPC error: [${tx}]: ${r.getError().getCode()}: ${r.getError().getMessage()}: ${r.getError().getData()}")
        }else
          r.getResult() 
      }
    } yield r.toString()
  }

  def traceTxAsync(tx:String,tracer:String = "callTracer",tracerConfig:Map[String,Any] = Map())(implicit web3:Web3jTrace,ec:ExecutionContext):Future[String] = {
    for {      
      r <- web3.traceTransaction(tx,tracer,tracerConfig.asJava).sendAsync().asScala
      r <- { 
        if(r.hasError())
          throw new Exception(s"RPC error: [${tx}]: ${r.getError().getCode()}: ${r.getError().getMessage()}: ${r.getError().getData()}")
        else
          Future.successful(r.getResult())
      }
    } yield r.toString()
  }

  def getBalanceToken(addr:String,tokens:Seq[String],block:Option[Long] = None)(implicit web3:Web3jTrace):Seq[Try[BigInt]] = {
    val balances = tokens.map(token => {
      try {
        val r = callFunction(addr,token,"balanceOf(address)(uint256)",Seq(addr),block=block)
        r.map(b => {
          // empty string is balance not found
          if(b.isEmpty) BigInt(0) else BigInt(b)
        })        
      } catch {
        case e:Exception =>           
          Failure(e)
      }
    })
    balances
  }

  def getBlock(block:Option[Long] = None,tx:Boolean = false)(implicit web3:Web3jTrace):Try[Block] = {
    val r = web3.ethGetBlockByNumber(web3Block(block),tx).send()
    
    if(! r.hasError()) {
      Success(r.getBlock())
      
    } else {
      Failure(new Exception(r.getError().getMessage()))
    }    
  }

  def getBlockAsync(block:Option[Long] = None,tx:Boolean = false)(implicit web3:Web3jTrace,ec:ExecutionContext):Future[Block] = {
    web3.ethGetBlockByNumber(web3Block(block),tx)
      .sendAsync()
      .asScala
      .map(r => {
        if(! r.hasError()) {
          r.getBlock()
        } else {
          throw new Exception(r.getError().getMessage())
        }
      })
  }

  def getBalanceTokenAsync(addr:String,tokens:Seq[String],block:Option[Long] = None,delay:Long = 0L)(implicit web3:Web3jTrace,ec:ExecutionContext):Future[Seq[Try[BigInt]]] = {
    if(delay == 0L) {
      val ff = tokens.map(token => {
        callFunctionAsync(addr,token,"balanceOf(address)(uint256)",Seq(addr),block=block)
        .map(b => Try(BigInt(b)))
      })
      val fd = Future.sequence(ff)
      fd
    } else {
      val fd = Future {
        tokens.map(token => {
          val b = callFunction(addr,token,"balanceOf(address)(uint256)",Seq(addr),block=block)
          .map(b => BigInt(b))
          Thread.sleep(delay)
          b
        })
      }
      fd
    }
  }

  def signEIP712(message: String, sk: String): String = {
    log.debug(s"message: '${message}'")
    val encoder = new crypto.StructuredDataEncoder(message)
    val hash = encoder.hashStructuredData()
    val keyPair = ECKeyPair.create(Numeric.hexStringToByteArray(sk))
    val signatureData = Sign.signMessage(hash, keyPair, false)
    Numeric.toHexString(signatureData.getR ++ signatureData.getS ++ signatureData.getV)
  }

  def toEIP712Message(
    name: String,
    version: String,
    chainId: Long,
    verifyingContract: String,    
    salt: Option[String] = None,
    types: Map[String, List[Map[String, String]]],
    values: Map[String, Any],
    primaryType: String
  ): String = {
    
    val domain = Map(
      "name" -> name,
      "version" -> version,
      "chainId" -> chainId,
      "verifyingContract" -> verifyingContract,
      "salt" -> salt
    )

    Util.toJsonString(Map(
      "types" -> {
        Map (
          "EIP712Domain" -> List(
            Map("name" -> "name", "type" -> "string"),
            Map("name" -> "version", "type" -> "string"),
            Map("name" -> "chainId", "type" -> "uint256"),
            Map("name" -> "verifyingContract", "type" -> "address")
          )
        ) ++ types},
      "primaryType" -> primaryType,
      "domain" -> domain,
      "message" -> values
    ),compact = true )
    
  }

  def signEIP712(
    name: String,
    version: String,
    chainId: Long,
    verifyingContract: String,    
    salt: Option[String] = None,

    types: Map[String, List[Map[String, String]]],
    values: Map[String, Any],
    primaryType: String,
    sk: String
  ): String = {
    
    // Create the structured data JSON
    val json = toEIP712Message(name,version,chainId,verifyingContract,salt,types,values,primaryType)    
    log.debug(s"message: '${json}'")
        
    val encoder = new crypto.StructuredDataEncoder(json)
    val hash = encoder.hashStructuredData()

    val keyPair = ECKeyPair.create(Numeric.hexStringToByteArray(sk))
    val signatureData = Sign.signMessage(hash, keyPair, false)

    Numeric.toHexString(signatureData.getR ++ signatureData.getS ++ signatureData.getV)
  }

  // Ethereum: 0x093b60563c805dbceb0ca7b06165a6975434bfe4cd33ac940c9255da83436549
  // "output": "0x08c379a0000000000000000000000000000000000000000000000000000000000000002000000000000000000000000000000000000000000000000000000000000000164d696e2072657475726e206e6f74207265616368656400000000000000000000",                                          
  // "error": "execution reverted",                                                                                                 
  // "revertReason": "Min return not reached",

  // Sepolia: 0x98b7c63c41a3baef261076b3006690980487a26907ae922313135bb9ecbd8820
  // "error": "execution reverted",
  // "output": "0x1e55042ba9059cbb00000000000000000000000000000000000000000000000000000000000000000000000000000000ee8031f530845d8f72a54d8cc58f56dc86e9a56f",

  /** Traverse call-tracer tree and collect (depth, error, output, revertReason) from each frame. */
  private def collectFrames(obj: ujson.Value, depth: Int): Seq[(Int, Option[String], Option[String], Option[String])] = {
    val error = obj.obj.get("error").map(_.str)
    val output = obj.obj.get("output").map(_.str)
    val revertReason = obj.obj.get("revertReason").map(_.str)
    val self = Seq((depth, error, output, revertReason))
    val calls = obj.obj.get("calls") match {
      case Some(arr: ujson.Arr) => arr.arr.flatMap(c => collectFrames(c, depth + 1))
      case _ => Nil
    }
    self ++ calls
  }

  /** Pick error from the deepest frame that has error or revertReason; else root. */
  private def getDeepestError(frames: Seq[(Int, Option[String], Option[String], Option[String])]): Option[String] = {
    if (frames.isEmpty) return None
    val withError = frames.filter { case (_, e, _, r) => e.isDefined || r.isDefined }
    val chosen = if (withError.nonEmpty) withError.maxBy(_._1) else frames.minBy(_._1)
    chosen._2
  }

  /** Parse callTracer trace JSON. Returns (error, output, revertReason). Error from root; output only from root "output"; revertReason from root, or deepest frame error when root has no revertReason. */
  def parseTxErrorFromTraceJson(traceJson: String): Try[(Option[String], Option[String], Option[String])] = Try {
    val raw = ujson.read(traceJson)
    val root = raw match {
      case arr: ujson.Arr if arr.arr.nonEmpty => arr.arr.head
      case obj => obj
    }
    val rootOutput = root.obj.get("output").map(_.str)
    val rootRevertReason = root.obj.get("revertReason").map(_.str)
    val rootError = root.obj.get("error").map(_.str)
    val frames = collectFrames(root, 0)
    val deepestError = getDeepestError(frames)
    val error = rootError
    val output = rootOutput
    val revertReason = rootRevertReason.orElse(deepestError)
    (error, output, revertReason)
  }

  def getTxError(txHash:String)(web3:Web3jTrace):Try[(Option[String],Option[String],Option[String])] = {
    for {
      r <- Eth.traceTx(txHash,"callTracer",Map.empty)(web3)
      reason <- parseTxErrorFromTraceJson(r)
    } yield reason
  }
}