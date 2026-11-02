package io.syspulse.skel.pay.x402

import scala.util.{Try,Success,Failure}

/**
 * Known EVM networks (and their USDC) for x402 `exact` scheme.
 * 
 * x402 v1 identifies network by name: "base-sepolia", "base"
 * x402 v2 identifies network by CAIP-2: "eip155:84532", "eip155:8453"
 */
object Networks {
  case class Net(name:String, chainId:Long, usdc:String, usdcName:String, usdcVersion:String = "2") {
    def caip2:String = s"eip155:${chainId}"
  }

  val BASE_SEPOLIA = Net("base-sepolia", 84532L, "0x036CbD53842c5426634e7929541eC2318f3dCF7e", "USDC")
  val BASE = Net("base", 8453L, "0x833589fCD6eDb6E08f4c7C32D4f71b54bdA02913", "USD Coin")

  val ALL:Seq[Net] = Seq(
    BASE_SEPOLIA,
    BASE,
    Net("ethereum", 1L, "0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48", "USD Coin"),
    Net("sepolia", 11155111L, "0x1c7D4B196Cb0C7B01d743Fbc6116a902379C7238", "USDC"),
    Net("polygon", 137L, "0x3c499c542cEF5E3811e1192ce70d8cC03d5c3359", "USD Coin"),
    Net("arbitrum", 42161L, "0xaf88d065e77c8cC2239327C5EDb3A432268e5831", "USD Coin"),
    Net("optimism", 10L, "0x0b2C639c533813f4Aa9D7837CAf62653d097Ff85", "USD Coin"),
    Net("avalanche", 43114L, "0xB97EF9ef8734C71904D8002F8b6Bc66Dd9c48a6E", "USD Coin"),
    Net("avalanche-fuji", 43113L, "0x5425890298aed601595a70AB815c96711a31Bc65", "USDC"),
  )

  private val ALIASES = Map(
    "mainnet" -> "ethereum",
    "eth" -> "ethereum",
    "basesepolia" -> "base-sepolia",
    "base_sepolia" -> "base-sepolia",
  )

  def byName(name:String):Option[Net] = {
    val n = name.trim.toLowerCase.stripSuffix("://")
    val n1 = ALIASES.getOrElse(n,n)
    ALL.find(_.name == n1)
  }

  def byChainId(chainId:Long):Option[Net] = ALL.find(_.chainId == chainId)

  /** 
   * Resolves: "eip155:84532", "base-sepolia", "base-sepolia://", "84532" into chainId 
   */
  def chainId(network:String):Option[Long] = {
    val n = network.trim
    n.split(":").toList match {
      case "eip155" :: id :: Nil => Try(id.toLong).toOption
      case _ => 
        byName(n).map(_.chainId).orElse(Try(n.stripSuffix("://").toLong).toOption)
    }
  }

  /** 
   * Network identifier for protocol version 
   */
  def networkId(chainId:Long,version:Int):String = 
    if(version >= 2) s"eip155:${chainId}"
    else byChainId(chainId).map(_.name).getOrElse(s"eip155:${chainId}")

  /** 
   * Parses chain filter: "any" or "*" or "" -> None (no filter), 
   * "base-sepolia,base" -> Some(Set(84532,8453)) 
   */
  def parseFilter(filter:String):Try[Option[Set[Long]]] = {
    val f = filter.trim
    if(f.isEmpty || f == "any" || f == "*") 
      Success(None)
    else {
      val ids = f.split(",").map(_.trim).filter(!_.isEmpty).toSeq.map(s => (s,chainId(s)))
      ids.find(_._2.isEmpty) match {
        case Some((s,_)) => Failure(new IllegalArgumentException(s"Unknown chain: '${s}'"))
        case None => Success(Some(ids.flatMap(_._2).toSet))
      }
    }
  }
}
