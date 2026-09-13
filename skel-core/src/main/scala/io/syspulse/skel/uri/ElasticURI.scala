package io.syspulse.skel.uri

import java.net.URLDecoder
import scala.util.Try

import io.syspulse.skel.util.Util

/* 
es://user:pass@host:port/index?key=value&key2=value2
es://localhost:9200/index
ess://localhost:9300
http://user:pass@host:port/index?key=value&key2=value2
https://user:pass@host:port/index?key=value&key2=value2
http://localhost:9200/index
https://host/index
https://host/index?tls=ignore

Default env: ELASTIC_USER, ELASTIC_PASS
*/

case class ElasticURI(uri:String) {
  val PREFIX = Seq("es://","ess://","http://","https://","elastic://")
  
  private val (_user:Option[String],_pass:Option[String],_url:String,_index:String,_ops:Map[String,String]) = parse(uri)

  def url:String = _url
  def user:Option[String] = _user
  def pass:Option[String] = _pass
  def index:String = _index
  def ops:Map[String,String] = _ops

  /** `tls=ignore` / `insecure=true` — skip certificate validation (local self-signed OpenSearch). */
  def tlsInsecure: Boolean =
    ops.get("tls").exists(v => v.equalsIgnoreCase("ignore") || v.equalsIgnoreCase("false")) ||
    ops.get("insecure").exists(v => v.equalsIgnoreCase("true") || v == "1")
  
  def parse(uri:String):(Option[String],Option[String],String,String,Map[String,String]) = {
    // Query string starts at the first `?`; `&` only splits params (not userinfo).
    val (url0:String,ops:Map[String,String]) = {
      val q = uri.indexOf('?')
      if (q < 0) (uri, Map.empty[String,String])
      else {
        val vars = uri.substring(q + 1).split("&").toList.flatMap { kv =>
          kv.split("=", 2).toList match {
            case k :: v :: Nil if k.nonEmpty => Some(k -> v)
            case k :: Nil if k.nonEmpty      => Some(k -> "")
            case _                           => None
          }
        }.toMap
        (uri.substring(0, q), vars)
      }
    }

    val (urlPrefix,url1) = url0.split("://").toList match {
      case "ess" :: url :: Nil => ("https://",url)
      case "https" :: url :: Nil => ("https://",url)
      case "es" :: url :: Nil => ("http://",url)
      case "http" :: url :: Nil => ("http://",url)
      case "elastic" :: url :: Nil => ("http://",url)
      case "ess" :: Nil => ("https://","localhost:9300")
      case "https" :: Nil => ("https://","localhost:9200")
      case "es" :: Nil => ("http://","localhost:9200")
      case "http" :: Nil => ("http://","localhost:9200")
      case "elastic" :: Nil => ("http://","localhost:9200")
      case _ => ("http://",url0)
    }

    // Last `@` separates userinfo from host (password may contain `@` if encoded, or extra `@`s).
    val at = url1.lastIndexOf('@')
    val (user,pass,url2) =
      if (at >= 0) {
        val userPass = url1.substring(0, at)
        val hostPath = url1.substring(at + 1)
        val (u, p) = userPass.split(":", 2).toList match {
          case u :: p :: Nil => (decodeCred(Util.resolveEnvVar(u)), decodeCred(Util.resolveEnvVar(p)))
          case _             => (None, None)
        }
        (u, p, Util.replaceEnvVar(hostPath))
      } else {
        (Util.resolveEnvVar("{ELASTIC_USER}"), Util.resolveEnvVar("{ELASTIC_PASS}"), Util.replaceEnvVar(url1))
      }
    
    url2.split("/").toList match {
      case url :: index :: Nil => 
        ( 
          user,
          pass,
          urlPrefix + url,
          index,
          ops
        )
      

      case _ => 
        ( 
          user,
          pass,
          urlPrefix + url2,
          "index",
          ops
        )
    }    
  }

  private def decodeCred(v: Option[String]): Option[String] = v.map { s =>
    if (!s.contains("%")) s
    else Try(URLDecoder.decode(s, "UTF-8")).getOrElse(s)
  }
}