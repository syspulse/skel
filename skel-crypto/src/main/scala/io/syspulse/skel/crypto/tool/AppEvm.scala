package io.syspulse.skel.crypto.tool

import scala.util.{Try,Success,Failure}
import com.typesafe.scalalogging.Logger
import scala.jdk.CollectionConverters._

import io.syspulse.skel.util.Util
import io.syspulse.skel.config._

import io.syspulse.skel.crypto.Eth
import org.web3j.protocol.Web3j
import org.web3j.protocol.http.HttpService
import org.web3j.abi.datatypes.generated.Uint256
import java.util.Arrays
import org.web3j.abi.TypeReference
import io.syspulse.skel.crypto.eth.Solidity
import io.syspulse.skel.crypto.eth.SolidityTuple
import scala.concurrent.Future
import scala.concurrent.duration.Duration
import scala.concurrent.Await
import io.syspulse.skel.crypto.eth.Web3jTrace
import io.syspulse.skel.crypto.eth.{SolidityEvent,SolidityError,SolidityFunc,SolidityParser}
import io.syspulse.skel.crypto.eth.TokenUtil
import org.web3j.crypto.Credentials

object AppEvm extends {
  implicit val ec: scala.concurrent.ExecutionContext = scala.concurrent.ExecutionContext.global
  import io.syspulse.skel.FutureUtil._
  val log = Logger(this.getClass)

  case class Config(
    ethRpcUrl:String="http://localhost:8545",
    from:String = "0x0000000000000000000000000000000000000000",
    block:Option[Long] = None,
    
    tracer:String = "callTracer",
    tracerConfig:Map[String,String] = Map(),

    delay:Long = 0L,

    format:String = "unrwap",

    errors:Seq[String] = Seq(),
    events:Seq[String] = Seq(),
    abis:Seq[String] = Seq(),

    gasLimit:Long = 21000,
    gasFee:String = "1 gwei",
    gasTip:String = "0.5 gwei",

    chain:String = "sepolia://",

    cmd:String = "call",
    params:Seq[String] = Seq()
  )
  
  def main(args:Array[String]):Unit = {
    Console.err.println(s"args: ${args.size}: ${args.toSeq}")
    
    val d = Config()
    val c = Configuration.withPriority(Seq(
      new ConfigurationAkka,
      new ConfigurationProp,
      new ConfigurationEnv, 
      new ConfigurationArgs(args,"eth-evm","",
        
        ArgString('r', "eth.rpc.url",s"RPC uri (def: ${d.ethRpcUrl})"),
        ArgString('f', "from",s"From address (def: ${d.from})"),
        ArgString('b', "block",s"Block number (def: ${d.block})"),
        
        ArgString('_', "tracer",s"Tracer ([callTracer,prestateTracer] def: ${d.tracer})"),
        ArgString('_', "tracerConfig",s"Tracer config callTracer: [onlyTopCall=true, withLog=false], prestateTracer: [diffMode=true,disableStorage=true,disableCode=true,enableCode=false] (def: ${d.tracerConfig})"),

        ArgLong('_', "delay",s"Delay in ms (def: ${d.delay})"),
        ArgString('_', "format",s"Format result (def: ${d.format})"),

        ArgString('_', "errors",s"Errors (def: ${d.errors})"),
        ArgString('_', "events",s"Events (def: ${d.events})"),
        ArgString('_', "abis",s"ABIs (def: ${d.abis})"),

        ArgLong('_', "gas.limit",s"Gas limit (def: ${d.gasLimit})"),
        ArgString('_', "gas.fee",s"Gas fee price (def: ${d.gasFee})"),
        ArgString('_', "gas.tip",s"Gas tip (def: ${d.gasTip})"),

        ArgString('_', "chain",s"Chain ([sepolia://,base://] def: ${d.chain})"),

        ArgCmd("call","eth_call: [address] function(params,...)(return)"),
        ArgCmd("call-async","eth_call: [address] function(params,...)(return)"),
        ArgCmd("encode","function(params,...)(return)"),
        ArgCmd("estimate","eth_estimageGas"),
        ArgCmd("balance","eth_getBalance"),
        
        ArgCmd("token-balance","Token balanceOf()"),
        ArgCmd("erc20-balance","ERC20 balanceOf()"),
        
        ArgCmd("abi-encode","inputType params..."),
        ArgCmd("abi-decode","inputType params..."),
        ArgCmd("block","Get block"),

        ArgCmd("trace-call","debug_traceCall"),
        ArgCmd("trace-call-async","debug_traceCall"),

        ArgCmd("trace-tx","debug_traceTransaction"),
        ArgCmd("trace-tx-async","debug_traceTransaction"),

        ArgCmd("error","Decode Transactionerror"),
        
        ArgCmd("transaction","Send transaction"),
        ArgCmd("receipt","Get transaction receipt"),

        ArgParam("<params>","..."),

        ArgLogging(),
        ArgConfig(),
      ).withExit(1)
    )).withLogging()
    
    val config = Config(
      ethRpcUrl = c.getString("eth.rpc.url").getOrElse(d.ethRpcUrl),
      from = c.getString("from").getOrElse(d.from),
      block = c.getString("block").map(b => b.toLong),

      errors = c.getListString("errors",d.errors,expand=false),
      events = c.getListString("events",d.events,expand=false),
      abis = c.getListString("abis",d.abis,expand=false),

      tracer = c.getString("tracer").getOrElse(d.tracer),
      tracerConfig = c.getMap("tracerConfig",d.tracerConfig),

      delay = c.getLong("delay").getOrElse(d.delay),
      format = c.getString("format").getOrElse(d.format),

      gasLimit = c.getLong("gas.limit").getOrElse(d.gasLimit),
      gasFee = c.getString("gas.fee").getOrElse(d.gasFee),
      gasTip = c.getString("gas.tip").getOrElse(d.gasTip),

      chain = c.getString("chain").getOrElse(d.chain),

      cmd = c.getCmd().getOrElse(d.cmd),
      params = c.getParams()
    )

    Console.err.println(s"Config: ${config}")
    
    // implicit val web3:Web3j = Web3j.build(new HttpService(config.ethRpcUrl))
    implicit val web3:Web3jTrace = Web3jTrace.build(new HttpService(config.ethRpcUrl))

    Console.err.println(s"web3j: ${web3}")

    val EVENTS = config.events.foldLeft(Map.empty[String,SolidityEvent])((acc,e) => acc ++ SolidityParser.parseEvents(e).map(ee => ee.sigHex -> ee))
    val ERRORS = config.errors.foldLeft(Map.empty[String,SolidityError])((acc,e) => acc ++ SolidityParser.parseErrors(e).map(ee => ee.sigHex -> ee))
    val FUNCTIONS = config.abis.foldLeft(Map.empty[String,SolidityFunc])((acc,a) => acc ++ SolidityParser.parseFunctionsFromAbi(a).map(e => e.sigHex -> e))

    Console.err.println(s"EVENTS: ${EVENTS.mkString("\n")}")
    Console.err.println(s"ERRORS: ${ERRORS.mkString("\n")}")
    Console.err.println(s"FUNCTIONS: ${FUNCTIONS.mkString("\n")}")

    val r = config.cmd match {
      case "error" => 
        if(config.params.size < 1) {
          Console.err.println("error: <tx>")
          sys.exit(1)
        }

        val tx = config.params(0)        

        //Eth.getTxError(tx)(web3)
        for {
          r <- Eth.getTxError(tx)(web3)          
          reason <- {
            Console.err.println(s"r=${r}")

            // if(r._3.isDefined)
            //   Success(None)
            // else 
            if(r._2.isDefined) {
              // parse output              
              val reason = SolidityError.decodeErrorData(ERRORS.values.toSeq,r._2.get)
              Success(reason.toOption)
            } else {
              Success(None)
            }
          }
        } yield (r,reason)

      case "trace-tx" => 
        if(config.params.size < 1) {
          Console.err.println("trace-tx: <tx>")
          sys.exit(1)
        }

        val tx = config.params(0)        
        val tracer = config.tracer
        val tracerConfig = config.tracerConfig

        Eth.traceTx(tx,tracer,tracerConfig.map{ case (k,v) => (k,v.toBoolean) })

      case "trace-tx-async" => 
        if(config.params.size < 1) {
          Console.err.println("trace-tx-async: <tx>")
          sys.exit(1)
        }

        val tx = config.params(0)        
        val tracer = config.tracer
        val tracerConfig = config.tracerConfig

        Eth.traceTxAsync(tx,tracer,tracerConfig.map{ case (k,v) => (k,v.toBoolean) })

      case "trace-call" => 
        if(config.params.size < 3) {
          Console.err.println("trace-call: <from> <to> function(params,...)(return) [params...]")
          sys.exit(1)
        }

        val to = config.params(0)
        val funcName = config.params(1)
        val params = config.params.drop(2)        

        val tracer = config.tracer
        val tracerConfig = config.tracerConfig

        Eth.traceCall(config.from,to,funcName,params,tracer,tracerConfig.map{ case (k,v) => (k,v.toBoolean) })

      case "trace-call-async" => 
        if(config.params.size < 3) {
          Console.err.println("trace-call-async: <from> <to> function(params,...)(return) [params...]")
          sys.exit(1)
        }

        val to = config.params(0)
        val funcName = config.params(1)
        val params = config.params.drop(2)        

        val tracer = config.tracer
        val tracerConfig = config.tracerConfig
        
        Eth.traceCallAsync(config.from,to,funcName,params,tracer,tracerConfig.map{ case (k,v) => (k,v.toBoolean) })

      case "call" |  "call-async" => 
        if(config.params.size < 2) {
          Console.err.println("call: <contract> <function> [params..]")
          sys.exit(1)
        }

        val contractAddress = config.params(0)
        val funcName = config.params(1)
        val params = config.params.drop(2)
        val paramsStr = params.mkString(" ")
          
        //Eth.callFunctionWithParams(config.from,contractAddress,funcName,paramsStr)
        if(config.cmd == "call-async") {
          Eth.callFunctionAsync(config.from,contractAddress,funcName,params,block=config.block)
        } else {
          Eth.callFunction(config.from,contractAddress,funcName,params,block=config.block)
        }
              
      case "encode" => 
        if(config.params.size < 1) {
          Console.err.println("encode: <function> [params..]")
          sys.exit(1)
        }

        val funcName = config.params(0)
        val params = config.params.drop(1)
        
        Eth.encodeFunction(funcName,params)

      case "estimate" => 
        if(config.params.size < 2) {
          Console.err.println("estimate: <contract> <function> [params..]")
          sys.exit(1)
        }

        val contractAddress = config.params(0)
        val funcName = config.params(1)
        val params = config.params.drop(2)
        
        Console.err.println(s"params=${params}")
        
        Eth.estimate(config.from,contractAddress,funcName,params)

      case "balance" => 
        if(config.params.size < 1) {
          Console.err.println("balance: <address>")
          sys.exit(1)
        }
        Eth.getBalance(config.params(0),block=config.block)

      case "token-balance" =>         

        if(config.params.size < 2) {
          Console.err.println("token-balance: <address> <token>...")
          sys.exit(1)
        }
        //Eth.getBalanceToken(config.params(0),config.params.drop(1))
        
        Eth.getBalanceTokenAsync(config.params(0),config.params.drop(1),delay=config.delay,block=config.block)
          .map(r => {
            Console.err.println(s"r=${r}")
            r
          })
          //.await()

      case "erc20-balance" =>

        if(config.params.size < 2) {
          Console.err.println("erc20-balance: <address> <token>...")
          sys.exit(1)
        }        
        
        val userAddr = config.params(0)
        val tokenAddr = config.params(1)
        
        val dec0 = config.params.drop(2).headOption.map(_.toInt)
        val block = config.block

        TokenUtil.askErc20Balance(tokenAddr,userAddr,dec0=dec0,block=block)(web3)

      case "abi-encode" => 
        if(config.params.size < 1) {
          Console.err.println("abi-encode: type [params..]")
          sys.exit(1)
        }

        val typ = config.params(0)
        val params = config.params.drop(1)
        
        Solidity.encodeData(typ,params)

      case "abi-decode" => 
        if(config.params.size < 1) {
          Console.err.println("abi-decode: type [data]")
          sys.exit(1)
        }

        val typ = config.params(0)
        val data = config.params.last
        
        //Solidity.decodeData(typ,data)
        SolidityTuple.decodeData(typ,data)

      case "block" =>         

        val block = config.params.headOption.map(_.toLong)
        val withTx = config.params.lastOption
        
        Eth.getBlock(block,withTx.isDefined)
          .map(b => {
            s"block=${b.getNumber()},timestamp=${b.getTimestamp()},hash=${b.getHash()},tx=${b.getTransactions().size()}"
          })

      case "transaction" => 
        if(config.params.isEmpty) {
          Console.err.println("transaction: [to] <value> [data]")
          sys.exit(1)
        }

        val sk = resolveFrom(config.from).get
        val fromAddr = Credentials.create(sk).getAddress()

        // "0xabc... 2 eth hello" keeps the recipient. "2 eth hello" sends to the signer.
        val (to, value, text) = if(isAddress(config.params.head)) {
          if(config.params.size < 2) {
            Console.err.println("transaction: <to> <value> [data]")
            sys.exit(1)
          }
          (config.params(0), config.params(1), config.params.lift(2))
        } else {
          (fromAddr, config.params(0), config.params.lift(1))
        }

        // calldata as UTF-8 text, hex-encoded so Etherscan can render it as text
        val data = text.map(d => Util.hex(d.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
        val gasLimit = data match {
          case Some(hex) if config.gasLimit <= 21000L =>
            Eth.estimateGas(fromAddr, to, hex).map(_.toLong).getOrElse(intrinsicGas(hex)).max(21000L)
          case _ =>
            config.gasLimit
        }

        Eth.transaction(
          sk = sk,
          to = to,
          value = value,
          gasPrice = config.gasFee,
          gasTip = config.gasTip,
          gasLimit = gasLimit,
          data = data,
          chainId = resolveChain(config.chain).get
        )

      case "receipt" => 
        if(config.params.size < 1) {
          Console.err.println("receipt: <txHash>")
          sys.exit(1)
        }

        val txHash = config.params(0)

        Eth.receipt(txHash)
    }
    
    Console.println(result(r,config.format))

    if(r.isInstanceOf[Future[_]] 
      // && r.asInstanceOf[Future[_]].isSuccess
    ) {
      val rf = r.asInstanceOf[Future[_]].await()
      Console.println(result(r,config.format))
      sys.exit(0)
    }
    
  }

  def isAddress(s:String):Boolean = {
    val a = s.trim
    a.length == 42 && a.startsWith("0x") && a.drop(2).matches("(?i)[0-9a-f]{40}")
  }

  def isRawKey(s:String):Boolean = {
    val sk = s.trim
    ((sk.startsWith("0x") && sk.length == 66) || sk.length == 64) &&
      sk.stripPrefix("0x").matches("(?i)[0-9a-f]{64}")
  }

  def normalizeKey(raw:String):Try[String] = {
    val sk = raw.trim
    val hex = if(sk.startsWith("0x") || sk.startsWith("0X")) sk else "0x" + sk
    if(isRawKey(hex)) Success(hex) else Failure(new IllegalArgumentException(s"Invalid private key"))
  }

  // 21000 plus 4 per zero byte and 16 per non-zero byte.
  def intrinsicGas(dataHex:String):Long = {
    val bytes = dataHex.stripPrefix("0x").grouped(2).map(Integer.parseInt(_, 16)).toSeq
    21000L + bytes.count(_ == 0) * 4 + bytes.count(_ != 0) * 16
  }

  def resolveFrom(from:String):Try[String] = {
    from.split("://", 2).toList match {
       case "sk" :: sk :: Nil if isRawKey(sk) => normalizeKey(sk)
       case "sk" :: name :: Nil =>
         sys.env.get(name).map(_.trim).filter(_.nonEmpty) match {
           case Some(v) => normalizeKey(v).recoverWith { case _ =>
             Failure(new IllegalArgumentException(s"Invalid private key in ${name}"))
           }
           case None =>
             Failure(new IllegalArgumentException(s"Private key env var not set: ${name}"))
         }
       case "addr" :: addr :: Nil if addr.length == 42 => Success(addr)
       case "addr" :: addr :: Nil => Failure(new IllegalArgumentException(s"Invalid address: ${addr}"))
       case a :: Nil if(a.startsWith("0x")) && a.length == 42 => Success(a)
       case a :: Nil if(a.length == 40) => Success("0x"+a)
       case a => Failure(new IllegalArgumentException(s"Invalid address format: ${a}"))
    }      
  }

  def resolveChain(chain:String):Try[Long] = {
    chain.split("://").toList match {
      case "anvil" :: Nil => Success(31337)
      case "sepolia" :: Nil => Success(11155111)
      case "base" :: Nil => Success(8453)
      case id :: Nil => // treat as chain ID
        try {
          Success(id.toLong)
        } catch {
          case e:NumberFormatException => Failure(new IllegalArgumentException(s"Invalid chain ID: ${id}"))
        }
      case a => Failure(new IllegalArgumentException(s"Invalid chain format: '${a}'"))
    }
  }

  def result(r:Any,format:String):String = {
    // println(s">>>>>>>> r: ${r.getClass}")
    
    r match {
      case Success(r) if(format == "unwrap") =>       
        r.toString
      case Success(r) if(format == "json") => 
        val j = ujson.read(r.toString)
        j.render(indent = 2)      
      
      case Failure(e) => 
        log.error(s"r=${r.getClass}: ${e.getMessage()}",e)
        e.getMessage()
      case _ => 
        log.info(s"r=${r.getClass}")
        r.toString()
    }
  }
}
