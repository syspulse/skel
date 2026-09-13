package io.syspulse.skel.uri

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers

class ElasticURISpec extends AnyWordSpec with Matchers {
  
  "ElasticURI" should {
    "parse basic URI" in {
      val uri = ElasticURI("es://localhost:9200/index")
      uri.url should === ("http://localhost:9200")
      uri.index should === ("index")
      uri.user should === (None)
      uri.pass should === (None)
      uri.ops should === (Map())
    }

    "parse URI with credentials" in {
      val uri = ElasticURI("es://user:pass@localhost:9200/index")
      uri.url should === ("http://localhost:9200")
      uri.index should === ("index")
      uri.user should === (Some("user"))
      uri.pass should === (Some("pass"))
      uri.ops should === (Map())
    }

    "parse URI with query parameters" in {
      val uri = ElasticURI("es://localhost:9200/index?key1=value1&key2=value2")
      uri.url should === ("http://localhost:9200")
      uri.index should === ("index")
      uri.ops should === (Map("key1" -> "value1", "key2" -> "value2"))
    }

    "parse URI with credentials and query parameters" in {
      val uri = ElasticURI("es://user:pass@localhost:9200/index?key1=value1&key2=value2")
      uri.url should === ("http://localhost:9200")
      uri.index should === ("index")
      uri.user should === (Some("user"))
      uri.pass should === (Some("pass"))
      uri.ops should === (Map("key1" -> "value1", "key2" -> "value2"))
    }

    "use default values when index is missing" in {
      val uri = ElasticURI("es://localhost:9200")
      uri.url should === ("http://localhost:9200")
      uri.index should === ("index")
    }

    
    "handle malformed URIs gracefully" in {
      val uri = ElasticURI("ess://")
      uri.url should === ("https://localhost:9300")
      uri.index should === ("index")
      uri.user should === (None)
      uri.pass should === (None)
    }

    "parse URI with credentials and query parameters TLS" in {
      val uri = ElasticURI("ess://user:pass@host1/")
      uri.url should === ("https://host1/")
      uri.user should === (Some("user"))
      uri.pass should === (Some("pass"))      
    }

    "parse URI with no env missing credentials and query parameters" in {
      val uri = ElasticURI("ess://:@host-2/index?key1=value1&key2=value2")
      uri.url should === ("https://host-2")
      uri.index should === ("index")
      uri.user should === (None)
      uri.pass should === (None)
      uri.ops should === (Map("key1" -> "value1", "key2" -> "value2"))
    }

    "parse http:// URI and keep the index" in {
      val uri = ElasticURI("http://localhost:9200/detector-alert")
      uri.url should === ("http://localhost:9200")
      uri.index should === ("detector-alert")
      uri.user should === (None)
      uri.pass should === (None)
    }

    "parse https:// URI and keep the index" in {
      val uri = ElasticURI("https://vpc-os.example.es.amazonaws.com/detector-alert")
      uri.url should === ("https://vpc-os.example.es.amazonaws.com")
      uri.index should === ("detector-alert")
    }

    "parse https:// URI with credentials and index" in {
      val uri = ElasticURI("https://user:pass@search.example.com:443/detector-alert")
      uri.url should === ("https://search.example.com:443")
      uri.index should === ("detector-alert")
      uri.user should === (Some("user"))
      uri.pass should === (Some("pass"))
    }

    "parse http:// URI with credentials, index and query ops" in {
      val uri = ElasticURI("http://admin:secret@localhost:9200/detector-alert?tls=ignore&key=v")
      uri.url should === ("http://localhost:9200")
      uri.index should === ("detector-alert")
      uri.user should === (Some("admin"))
      uri.pass should === (Some("secret"))
      uri.ops should === (Map("tls" -> "ignore", "key" -> "v"))
      uri.tlsInsecure shouldBe true
    }

    "parse http://user:pass@host:port/index?key=value&key2=value2" in {
      val uri = ElasticURI("http://user:pass@host:port/index?key=value&key2=value2")
      uri.url should === ("http://host:port")
      uri.index should === ("index")
      uri.user should === (Some("user"))
      uri.pass should === (Some("pass"))
      uri.ops should === (Map("key" -> "value", "key2" -> "value2"))
    }

    "parse https://user:pass@host:port/index?key=value&key2=value2" in {
      val uri = ElasticURI("https://user:pass@host:port/index?key=value&key2=value2")
      uri.url should === ("https://host:port")
      uri.index should === ("index")
      uri.user should === (Some("user"))
      uri.pass should === (Some("pass"))
      uri.ops should === (Map("key" -> "value", "key2" -> "value2"))
    }

    "parse https:// URI with encoded password, port, index and query ops" in {
      val uri = ElasticURI("https://admin:Abcd_1234%23@localhost:9200/detector-alert?tls=ignore&key2=value2")
      uri.url should === ("https://localhost:9200")
      uri.index should === ("detector-alert")
      uri.user should === (Some("admin"))
      uri.pass should === (Some("Abcd_1234#"))
      uri.ops should === (Map("tls" -> "ignore", "key2" -> "value2"))
      uri.tlsInsecure shouldBe true
    }

    "default index when http(s) URI has no path" in {
      ElasticURI("http://localhost:9200").index should === ("index")
      ElasticURI("https://search.example.com").index should === ("index")
    }
  }
} 