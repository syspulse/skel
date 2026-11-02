package io.syspulse.skel.pay.x402

import scala.util.{Try,Success,Failure}

import io.syspulse.skel.blockchain.Blockchain

/**
 * x402 `exact` scheme: USDC contract for each supported EVM chain.
 * 
 * Chain identity, names and parsing come from [[Blockchain]] ("base_sepolia", "base", "eip155:84532", "84532").
 * 
 * x402 v1 identifies network by name: "base-sepolia", "base"
 * x402 v2 identifies network by CAIP-2: "eip155:84532", "eip155:8453"
 */
object Networks {
  case class Net(chain:Blockchain, usdc:String, usdcName:String, usdcVersion:String = "2") {
    def chainId:Long = chain.asLong
    def caip2:String = s"eip155:${chainId}"
    // x402 v1 wire name: Blockchain name with '-' ("base_sepolia" -> "base-sepolia")
    def name:String = chain.name.replace('_','-')
  }

  val BASE_SEPOLIA = Net(Blockchain.BASE_SEPOLIA, "0x036CbD53842c5426634e7929541eC2318f3dCF7e", "USDC")
  val BASE = Net(Blockchain.BASE_MAINNET, "0x833589fCD6eDb6E08f4c7C32D4f71b54bdA02913", "USD Coin")

  val ALL:Seq[Net] = Seq(
    BASE_SEPOLIA,
    BASE,
    Net(Blockchain.ETHEREUM, "0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48", "USD Coin"),
    Net(Blockchain.ETHEREUM_SEPOLIA, "0x1c7D4B196Cb0C7B01d743Fbc6116a902379C7238", "USDC"),
    Net(Blockchain.POLYGON_MAINNET, "0x3c499c542cEF5E3811e1192ce70d8cC03d5c3359", "USD Coin"),
    Net(Blockchain.ARBITRUM_MAINNET, "0xaf88d065e77c8cC2239327C5EDb3A432268e5831", "USD Coin"),
    Net(Blockchain.OPTIMISM_MAINNET, "0x0b2C639c533813f4Aa9D7837CAf62653d097Ff85", "USD Coin"),
    Net(Blockchain.AVALANCHE_MAINNET, "0xB97EF9ef8734C71904D8002F8b6Bc66Dd9c48a6E", "USD Coin"),
    Net(Blockchain.AVALANCHE_FUJU, "0x5425890298aed601595a70AB815c96711a31Bc65", "USDC"),
  )

  /** 
   * Resolves network to Blockchain: "base_sepolia", "base-sepolia", "base-sepolia://", "eip155:84532", "84532".
   * Only EVM chains with numeric chain id are returned
   */
  def resolve(network:String):Option[Blockchain] = 
    parse(network).filter(evmChainId(_).isDefined)

  /** 
   * Resolves into chainId (see resolve)
   */
  def chainId(network:String):Option[Long] = 
    parse(network).flatMap(evmChainId(_))

  private def parse(network:String):Option[Blockchain] = 
    Blockchain.resolve(network.trim.stripSuffix("://").replace('-','_'))

  // non-numeric ids (bitcoin, solana) and the default "evm" (0) are not payable networks
  private def evmChainId(chain:Blockchain):Option[Long] = 
    Try(Blockchain.resolveChainId(chain)).toOption.flatten.filter(_ > 0L)

  def byChainId(chainId:Long):Option[Net] = ALL.find(_.chainId == chainId)

  def byName(network:String):Option[Net] = chainId(network).flatMap(byChainId(_))

  /** 
   * Network identifier for protocol version 
   */
  def networkId(chainId:Long,version:Int):String = 
    if(version >= 2) s"eip155:${chainId}"
    else byChainId(chainId).map(_.name).getOrElse(s"eip155:${chainId}")

  /** 
   * Parses chain filter: "any" or "*" or "" -> None (no filter), 
   * "base_sepolia,base" -> Some(Set(84532,8453)) 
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
