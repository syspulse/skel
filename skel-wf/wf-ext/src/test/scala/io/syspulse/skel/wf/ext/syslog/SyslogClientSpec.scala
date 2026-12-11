package io.syspulse.skel.wf.ext.syslog

import java.io.{ByteArrayOutputStream, PrintStream}
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference

import scala.concurrent.duration._
import scala.concurrent.{Await, ExecutionContext}

import com.sun.net.httpserver.{HttpExchange, HttpHandler, HttpServer}

import org.scalatest.BeforeAndAfterAll
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import spray.json._

import io.hacken.ext.wf.WorkflowConfig
import io.syspulse.skel.wf.ext.App
import io.syspulse.skel.wf.ext.syslog.SyslogRecordJson._

class SyslogClientSpec extends AnyWordSpec with Matchers with BeforeAndAfterAll {

  implicit val ec: ExecutionContext = ExecutionContext.global
  val timeout = 5.seconds

  def rec(op: String = SyslogOp.CREATE, schema: String = "PoR-Flow", extra: Map[String, Any] = Map.empty): SyslogRecord = {
    val now = 1L
    val wconf = WorkflowConfig(
      id = 7, sid = 3, createdAt = now, updatedAt = now, status = "RUNNING",
      name = "cfg-7", version = "1.0.0", title = "Title 7", description = "", author = "",
      icon = None, tags = Seq(), config = None,
      graph = io.hacken.ext.wf.WorkflowGraf(id = 0),
      xid = Some("run-xyz"),
    )
    SyslogRecord.of(wconf, op, schema, extra)
  }

  "SyslogRecord JSON" should {
    "serialize eid/type/op and obj.name/title/xid/type" in {
      val js = rec(extra = Map("k" -> "v")).toJson.asJsObject
      js.fields("eid") shouldBe JsNumber(7)
      js.fields("type") shouldBe JsString("Workflow")
      js.fields("op") shouldBe JsString("CREATE")
      val obj = js.fields("obj").asJsObject.fields
      obj("name") shouldBe JsString("cfg-7")
      obj("title") shouldBe JsString("Title 7")
      obj("xid") shouldBe JsString("run-xyz")
      obj("type") shouldBe JsString("PoR-Flow")
      obj("k") shouldBe JsString("v")
      js.fields("tid") shouldBe JsNumber(0)
      js.fields("pid") shouldBe JsNumber(0)
    }
    "take tid/pid from WorkflowConfig.oid/pid and allow overrides" in {
      val now = 1L
      val wconf = WorkflowConfig(
        id = 7, sid = 3, createdAt = now, updatedAt = now, status = "RUNNING",
        name = "cfg-7", version = "1.0.0", title = "Title 7", description = "", author = "",
        icon = None, tags = Seq(), config = None,
        graph = io.hacken.ext.wf.WorkflowGraf(id = 0),
        oid = Some("10"), pid = Some("20"),
      )
      val fromConf = SyslogRecord.of(wconf, SyslogOp.CREATE, "PoR-Flow")
      fromConf.tid shouldBe 10L
      fromConf.pid shouldBe 20L
      val over = SyslogRecord.of(wconf, SyslogOp.CREATE, "PoR-Flow", tid = Some(1L), pid = Some(2L))
      over.tid shouldBe 1L
      over.pid shouldBe 2L
    }
  }

  "SyslogClient.apply" should {
    "build none:// as a nop" in {
      val c = SyslogClient("none://")
      c shouldBe SyslogNone
      Await.result(c.send(rec()), timeout)
    }
    "build stderr://" in {
      SyslogClient("stderr://") shouldBe SyslogStderr
    }
    "fall back to none on unknown scheme" in {
      SyslogClient("kafka://x") shouldBe SyslogNone
    }
    "build http(s):// as SyslogHttp" in {
      SyslogClient("https://event-extractor.hacken.dev/api/v1/syslog", "tok") shouldBe a [SyslogHttp]
    }
  }

  "SyslogStderr" should {
    "dump compact JSON to stderr" in {
      val buf = new ByteArrayOutputStream()
      Console.withErr(new PrintStream(buf, true, StandardCharsets.UTF_8)) {
        Await.result(SyslogStderr.send(rec(SyslogOp.DELETE)), timeout)
      }
      val out = buf.toString(StandardCharsets.UTF_8)
      out should include (""""op":"DELETE"""")
      out should include (""""eid":7""")
      out should include (""""type":"Workflow"""")
    }
  }

  "App.syslogAuth" should {
    "read a file:// token" in {
      val f = Files.createTempFile("syslog-auth-", ".tok")
      Files.write(f, "secret-token\n".getBytes(StandardCharsets.UTF_8))
      try {
        App.syslogAuth(s"file://${f.toAbsolutePath}") shouldBe "secret-token"
      } finally Files.deleteIfExists(f)
    }
    "use a bare value as the token" in {
      App.syslogAuth("plain-token-value") shouldBe "plain-token-value"
    }
    "treat empty / blank as unspecified" in {
      App.syslogAuth("") shouldBe ""
      App.syslogAuth("   ") shouldBe ""
    }
  }

  "SyslogClient.resolveAuth" should {
    "prefer configured syslog.auth over the request JWT" in {
      SyslogClient.resolveAuth("cfg-tok", Some("req-jwt")) shouldBe "cfg-tok"
    }
    "use the request JWT when syslog.auth is empty" in {
      SyslogClient.resolveAuth("", Some("req-jwt")) shouldBe "req-jwt"
      SyslogClient.resolveAuth("  ", Some("req-jwt")) shouldBe "req-jwt"
    }
    "be empty when neither is set" in {
      SyslogClient.resolveAuth("", None) shouldBe ""
    }
  }

  "SyslogClient.parseObj" should {
    "parse key=value and key:value" in {
      SyslogClient.parseObj(Seq("a=1", "b:two", "skip")) shouldBe Map("a" -> "1", "b" -> "two")
    }
    "lift tid=/pid= out of extras after configId" in {
      val (kv, tid, pid) = SyslogClient.parseArgs(Seq("tid=11", "pid=22", "k=v"))
      kv shouldBe Map("k" -> "v")
      tid shouldBe Some(11L)
      pid shouldBe Some(22L)
    }
  }

  "SyslogHttp" should {
    "POST JSON with Bearer auth and succeed on 200" in {
      val body = new AtomicReference[String]("")
      val auth = new AtomicReference[String]("")
      val server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
      server.createContext("/api/v1/syslog", new HttpHandler {
        def handle(ex: HttpExchange): Unit = {
          body.set(new String(ex.getRequestBody.readAllBytes(), StandardCharsets.UTF_8))
          auth.set(Option(ex.getRequestHeaders.getFirst("Authorization")).getOrElse(""))
          val rsp = "{}".getBytes(StandardCharsets.UTF_8)
          ex.sendResponseHeaders(200, rsp.length)
          ex.getResponseBody.write(rsp)
          ex.close()
        }
      })
      server.start()
      try {
        val port = server.getAddress.getPort
        val http = new SyslogHttp(s"http://127.0.0.1:${port}/api/v1/syslog", "adm-tok", 3000L)
        Await.result(http.send(rec(), Some("req-jwt")), timeout)
        auth.get shouldBe "Bearer adm-tok"
        val js = body.get.parseJson.asJsObject
        js.fields("op") shouldBe JsString("CREATE")
        js.fields("eid") shouldBe JsNumber(7)

        Await.result(new SyslogHttp(s"http://127.0.0.1:${port}/api/v1/syslog", "", 3000L).send(rec(), Some("req-jwt")), timeout)
        auth.get shouldBe "Bearer req-jwt"
      } finally server.stop(0)
    }

    "fail the send Future on HTTP 500" in {
      val server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
      server.createContext("/", new HttpHandler {
        def handle(ex: HttpExchange): Unit = {
          ex.sendResponseHeaders(500, -1)
          ex.close()
        }
      })
      server.start()
      try {
        val port = server.getAddress.getPort
        val http = new SyslogHttp(s"http://127.0.0.1:${port}/", "t", 3000L)
        intercept[Exception] {
          Await.result(http.send(rec()), timeout)
        }.getMessage should include ("500")
      } finally server.stop(0)
    }
  }
}
