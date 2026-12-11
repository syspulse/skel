package io.syspulse.skel.wf.ext

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers
import org.scalatest.BeforeAndAfterAll

import scala.concurrent.{Await, Promise}
import scala.concurrent.duration._

import akka.actor.typed.ActorSystem
import akka.actor.typed.scaladsl.Behaviors
import akka.http.scaladsl.model.StatusCodes
import akka.http.scaladsl.model.headers.{Authorization, OAuth2BearerToken}
import akka.http.scaladsl.server.Directives._
import akka.http.scaladsl.testkit.ScalatestRouteTest

import spray.json._
import pdi.jwt.{Jwt, JwtAlgorithm, JwtClaim}

import io.syspulse.skel.auth.jwt.AuthJwt
import io.syspulse.skel.wf.ext.store.{WorkflowStoreMem, WorkflowRegistry}
import io.syspulse.skel.wf.ext.server._
import io.syspulse.skel.wf.ext.event._
import io.hacken.ext.wf.{WorkflowConfig, WorkflowGraf}

class EventRoutesSpec extends AnyWordSpec with Matchers with ScalatestRouteTest with BeforeAndAfterAll with WfRouteTest {

  import akka.http.scaladsl.marshallers.sprayjson.SprayJsonSupport._
  import EventJson._

  val store = new WorkflowStoreMem()
  val engine = new StubEngine
  val events = new EventStoreMem
  val typedSystem = ActorSystem(Behaviors.empty, "EventRouteSystem")
  val registry = typedSystem.systemActorOf(WorkflowRegistry(store, engine, events), "WorkflowRegistry")

  val routesPromise = Promise[WorkflowRoutes]()
  typedSystem.systemActorOf(Behaviors.setup[Any] { context =>
    routesPromise.success(new WorkflowRoutes(registry, engine)(context, config))
    Behaviors.empty
  }, "test-actor")
  val routes = Await.result(routesPromise.future, 5.seconds)

  private val (rejectionHandler, exceptionHandler) = (new io.syspulse.skel.Server {}).getHandlers()
  val apiRoutes = handleRejections(rejectionHandler) {
    handleExceptions(exceptionHandler) { routes.routes }
  }

  override def afterAll(): Unit = {
    typedSystem.terminate()
    Await.result(typedSystem.whenTerminated, 10.seconds)
    super.afterAll()
  }

  val jwtSecret = "secret1"
  val jwtAlgo = JwtAlgorithm.HS256
  AuthJwt(s"${jwtAlgo}://${jwtSecret}")

  def createJwt(oid: String, roles: Seq[String]): String = {
    val claims = JwtClaim(
      issuer = Some("test"),
      subject = Some("u"),
      issuedAt = Some(System.currentTimeMillis() / 1000),
      expiration = Some((System.currentTimeMillis() / 1000) + 3600),
      content = s"""{"oid":"$oid","groups":["${roles.mkString("\",\"")}"],"tenantId":"$oid"}"""
    )
    Jwt.encode(claims, jwtSecret, jwtAlgo)
  }

  def withAuth(jwt: String)(req: akka.http.scaladsl.model.HttpRequest) =
    req ~> addHeader(Authorization(OAuth2BearerToken(jwt)))

  val adminJwtTok = createJwt("", Seq(config.adminRole))
  val serviceJwtTok = createJwt("", Seq(config.serviceRole))
  val userJwt490 = createJwt("490", Seq("extractor-user"))

  def ev(
    eid: String,
    oid: Long = 490L,
    pid: Long = 2141L,
    cid: Long = 5818L,
    did: Long = 22587L,
    ts: Long = 1606311430006L,
    sev: Double = 0.25,
    sid: String = "WORKFLOW",
    desc: String = "hello",
    nid: String = "SafeMultisigMonitor",
    name: String = "Safe Multisig Monitor",
    rid: String = "safe:0xabc",
    wid: Long = 1L,
    wna: Option[String] = None,
    wti: Option[String] = None,
    tags: Option[Seq[String]] = None,
  ): EventCreateReq = EventCreateReq(
    ts = ts, eid = eid, rid = Some(rid), oid = oid, pid = pid, cid = cid, did = did,
    nid = nid, name = Some(name), wid = wid, wna = wna, wti = wti, sid = Some(sid), sev = sev, desc = Some(desc),
    meta = Some(JsObject("method" -> JsString("withdraw"))),
    tags = tags,
  )

  def addWConf(id: Int, name: String, title: String): WorkflowConfig = {
    Await.result(store.addWConf(WorkflowConfig(
      id = id, sid = 0, createdAt = 1L, updatedAt = 1L, status = "UNKNOWN",
      name = name, version = "1", title = title, description = "",
      author = "", icon = None, tags = Seq.empty, config = None,
      graph = WorkflowGraf(id = 0),
    )), 5.seconds)
  }

  "POST /event" should {
    "create a single Event stored as Alert fields and GET by Elastic key and eid" in {
      withAuth(adminJwtTok)(Post("/event", ev("e-one", tags = Some(Seq("COMPLIANCE"))))) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
        val r = responseAs[Alerts]
        r.total shouldBe 1L
        val a = r.events.head
        a.id shouldBe "22587:e-one"
        a.eid shouldBe "e-one"
        a.tx shouldBe Some("safe:0xabc")
        a.teid shouldBe 490L
        a.prid shouldBe 2141L
        a.coid shouldBe 5818L
        a.deid shouldBe 22587L
        a.sna shouldBe "SafeMultisigMonitor"
        a.ana shouldBe "Safe Multisig Monitor"
        a.sid shouldBe "WORKFLOW"
        a.nse shouldBe 0.25
        a.se shouldBe "MEDIUM"
        a.dt shouldBe Seq("COMPLIANCE")
        a.ame shouldBe "hello"
        a.wid shouldBe 1L
        a.wna shouldBe None
        a.wti shouldBe None
        a.meta.get.fields("method") shouldBe JsString("withdraw")
        a.meta.get.fields("wid") shouldBe JsNumber(1)
        a.meta.get.fields.get("wna") shouldBe None
        a.meta.get.fields.get("wti") shouldBe None
      }

      withAuth(adminJwtTok)(Get("/event/22587:e-one")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[Alert].eid shouldBe "e-one"
      }

      withAuth(adminJwtTok)(Get("/event/eid/e-one")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[Alerts].events.head.id shouldBe "22587:e-one"
      }
    }

    "derive se from sev (inclusive thresholds); NONE is empty" in {
      def seOf(sev: Double): String = Alert.fromCreate(ev("e-se", sev = sev)).se
      seOf(0.75) shouldBe "CRITICAL"
      seOf(1.0) shouldBe "CRITICAL"
      seOf(0.5) shouldBe "HIGH"
      seOf(0.25) shouldBe "MEDIUM"
      seOf(0.15) shouldBe "LOW"
      seOf(0.1) shouldBe "INFO"
      seOf(0.0) shouldBe ""
      seOf(0.09) shouldBe ""
    }

    "store optional tags as Alert dt" in {
      withAuth(adminJwtTok)(Post("/event", ev("e-tags", tags = Some(Seq(" COMPLIANCE ", "AUDIT"))))) ~> apiRoutes ~> check {
        responseAs[Alerts].events.head.dt shouldBe Seq("COMPLIANCE", "AUDIT")
      }
    }

    "create multiple Events per request" in {
      val body = Seq(ev("e-m1", did = 1), ev("e-m2", did = 2)).toJson
      withAuth(adminJwtTok)(Post("/event").withEntity(akka.http.scaladsl.model.HttpEntity(akka.http.scaladsl.model.ContentTypes.`application/json`, body.compactPrint))) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[Alerts].total shouldBe 2L
      }
    }

    "overwrite the previous object when the same eid (and did) is posted" in {
      withAuth(adminJwtTok)(Post("/event", ev("e-ow", ts = 1000L, desc = "v1"))) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
      }
      withAuth(adminJwtTok)(Post("/event", ev("e-ow", ts = 2000L, desc = "v2"))) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
        val a = responseAs[Alerts].events.head
        a.ts shouldBe 2000L
        a.ame shouldBe "v2"
        a.id shouldBe "22587:e-ow"
      }
      withAuth(adminJwtTok)(Get("/event/22587:e-ow")) ~> apiRoutes ~> check {
        responseAs[Alert].ame shouldBe "v2"
        responseAs[Alert].ts shouldBe 2000L
      }
    }

    "default sid to Alert.DEF_SID when omitted" in {
      val req = ev("e-sid").copy(sid = None)
      withAuth(adminJwtTok)(Post("/event", req)) ~> apiRoutes ~> check {
        responseAs[Alerts].events.head.sid shouldBe Alert.DEF_SID
      }
    }

    "write wid into meta when request meta is omitted" in {
      val req = ev("e-meta").copy(meta = None)
      withAuth(adminJwtTok)(Post("/event", req)) ~> apiRoutes ~> check {
        val meta = responseAs[Alerts].events.head.meta.get
        meta.fields("wid") shouldBe JsNumber(1)
        meta.fields.get("wna") shouldBe None
        meta.fields.get("wti") shouldBe None
      }
    }

    "resolve wna and wti from WorkflowConfig when omitted" in {
      val wc = addWConf(7, "cfg-name", "cfg-title")
      withAuth(adminJwtTok)(Post("/event", ev("e-wconf", wid = wc.id.toLong))) ~> apiRoutes ~> check {
        val a = responseAs[Alerts].events.head
        a.wid shouldBe 7L
        a.wna shouldBe Some("cfg-name")
        a.wti shouldBe Some("cfg-title")
        a.meta.get.fields("wid") shouldBe JsNumber(7)
        a.meta.get.fields("wna") shouldBe JsString("cfg-name")
        a.meta.get.fields("wti") shouldBe JsString("cfg-title")
      }
    }

    "override WorkflowConfig.name with request wna and still resolve wti" in {
      addWConf(8, "cfg-name", "cfg-title")
      withAuth(adminJwtTok)(Post("/event", ev("e-wna", wid = 8L, wna = Some("req-name")))) ~> apiRoutes ~> check {
        val a = responseAs[Alerts].events.head
        a.wid shouldBe 8L
        a.wna shouldBe Some("req-name")
        a.wti shouldBe Some("cfg-title")
        a.meta.get.fields("wid") shouldBe JsNumber(8)
        a.meta.get.fields("wna") shouldBe JsString("req-name")
        a.meta.get.fields("wti") shouldBe JsString("cfg-title")
      }
    }

    "override WorkflowConfig.title with request wti and still resolve wna" in {
      addWConf(9, "cfg-name", "cfg-title")
      withAuth(adminJwtTok)(Post("/event", ev("e-wti", wid = 9L, wti = Some("req-title")))) ~> apiRoutes ~> check {
        val a = responseAs[Alerts].events.head
        a.wid shouldBe 9L
        a.wna shouldBe Some("cfg-name")
        a.wti shouldBe Some("req-title")
        a.meta.get.fields("wid") shouldBe JsNumber(9)
        a.meta.get.fields("wna") shouldBe JsString("cfg-name")
        a.meta.get.fields("wti") shouldBe JsString("req-title")
      }
    }

    "use request wna and wti without resolving when both are present and still store wid" in {
      withAuth(adminJwtTok)(Post("/event", ev("e-both", wid = 99999L, wna = Some("req-name"), wti = Some("req-title")))) ~> apiRoutes ~> check {
        val a = responseAs[Alerts].events.head
        a.wid shouldBe 99999L
        a.wna shouldBe Some("req-name")
        a.wti shouldBe Some("req-title")
        a.meta.get.fields("wid") shouldBe JsNumber(99999)
        a.meta.get.fields("wna") shouldBe JsString("req-name")
        a.meta.get.fields("wti") shouldBe JsString("req-title")
      }
    }

    "still create Event when WorkflowConfig lookup by wid fails" in {
      withAuth(adminJwtTok)(Post("/event", ev("e-miss", wid = 424242L))) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
        val a = responseAs[Alerts].events.head
        a.eid shouldBe "e-miss"
        a.wid shouldBe 424242L
        a.wna shouldBe None
        a.wti shouldBe None
        a.meta.get.fields("wid") shouldBe JsNumber(424242)
        a.meta.get.fields.get("wna") shouldBe None
        a.meta.get.fields.get("wti") shouldBe None
      }
    }

    "reject non-numeric oid in JSON body" in {
      val bad = """{"ts":1,"eid":"e-bad","oid":"abc","pid":1,"cid":1,"did":1,"nid":"N","wid":1,"sev":0.1}"""
      withAuth(adminJwtTok)(Post("/event").withEntity(akka.http.scaladsl.model.HttpEntity(akka.http.scaladsl.model.ContentTypes.`application/json`, bad))) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.BadRequest
      }
    }

    "keep two Alerts when the same eid is posted with different did" in {
      withAuth(adminJwtTok)(Post("/event", Seq(ev("e-dup", did = 10L), ev("e-dup", did = 11L)).toJson)) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[Alerts].total shouldBe 2L
      }
      withAuth(adminJwtTok)(Get("/event/eid/e-dup")) ~> apiRoutes ~> check {
        responseAs[Alerts].events.map(_.id).toSet shouldBe Set("10:e-dup", "11:e-dup")
      }
    }
  }

  "GET /event query" should {
    "filter by ts range, oid, pid, did, sid and page" in {
      withAuth(adminJwtTok)(Post("/event", Seq(
        ev("q1", oid = 10, pid = 1, did = 100, ts = 1000, sid = "WORKFLOW"),
        ev("q2", oid = 10, pid = 1, did = 100, ts = 2000, sid = "WORKFLOW"),
        ev("q3", oid = 10, pid = 2, did = 100, ts = 3000, sid = "OTHER"),
        ev("q4", oid = 11, pid = 1, did = 100, ts = 4000, sid = "WORKFLOW"),
      ).toJson)) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
      }

      withAuth(adminJwtTok)(Get("/event?oid=10&ts0=1000&ts1=2500")) ~> apiRoutes ~> check {
        val r = responseAs[Alerts]
        r.events.map(_.eid).toSet shouldBe Set("q1", "q2")
      }

      withAuth(adminJwtTok)(Get("/event?oid=10&pid=2")) ~> apiRoutes ~> check {
        responseAs[Alerts].events.map(_.eid) shouldBe Seq("q3")
      }

      withAuth(adminJwtTok)(Get("/event?oid=10&did=100&sid=WORKFLOW")) ~> apiRoutes ~> check {
        responseAs[Alerts].events.map(_.eid).toSet shouldBe Set("q1", "q2")
      }

      withAuth(adminJwtTok)(Get("/event?oid=10&from=0&size=1")) ~> apiRoutes ~> check {
        val r = responseAs[Alerts]
        r.total shouldBe 3L // q1,q2,q3
        r.events should have size 1
      }
    }

    "create with cid stored as coid and filter by cid" in {
      withAuth(adminJwtTok)(Post("/event", Seq(
        ev("c1", oid = 20, cid = 5818L),
        ev("c2", oid = 20, cid = 5818L),
        ev("c3", oid = 20, cid = 99L),
      ).toJson)) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
        val r = responseAs[Alerts]
        r.total shouldBe 3L
        r.events.find(_.eid == "c1").get.coid shouldBe 5818L
        r.events.find(_.eid == "c3").get.coid shouldBe 99L
      }

      withAuth(adminJwtTok)(Get("/event?oid=20&cid=5818")) ~> apiRoutes ~> check {
        val r = responseAs[Alerts]
        r.events.map(_.eid).toSet shouldBe Set("c1", "c2")
        all(r.events.map(_.coid)) shouldBe 5818L
      }

      withAuth(adminJwtTok)(Get("/event?oid=20&cid=99")) ~> apiRoutes ~> check {
        val r = responseAs[Alerts]
        r.events.map(_.eid) shouldBe Seq("c3")
        r.events.head.coid shouldBe 99L
      }
    }

    "filter by wid" in {
      withAuth(adminJwtTok)(Post("/event", Seq(
        ev("w1", oid = 21, wid = 7L),
        ev("w2", oid = 21, wid = 7L),
        ev("w3", oid = 21, wid = 99L),
      ).toJson)) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
        val r = responseAs[Alerts]
        r.total shouldBe 3L
        r.events.find(_.eid == "w1").get.wid shouldBe 7L
        r.events.find(_.eid == "w3").get.wid shouldBe 99L
      }

      withAuth(adminJwtTok)(Get("/event?oid=21&wid=7")) ~> apiRoutes ~> check {
        val r = responseAs[Alerts]
        r.events.map(_.eid).toSet shouldBe Set("w1", "w2")
        all(r.events.map(_.wid)) shouldBe 7L
      }

      withAuth(adminJwtTok)(Get("/event?oid=21&wid=99")) ~> apiRoutes ~> check {
        val r = responseAs[Alerts]
        r.events.map(_.eid) shouldBe Seq("w3")
        r.events.head.wid shouldBe 99L
      }
    }
  }

  "DELETE /event" should {
    "delete by Elastic key and by eid" in {
      withAuth(adminJwtTok)(Post("/event", Seq(ev("d-key"), ev("d-eid")).toJson)) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
      }

      withAuth(adminJwtTok)(Delete("/event/22587:d-key")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[EventActionRes].status shouldBe EventActionRes.OK
      }
      withAuth(adminJwtTok)(Get("/event/22587:d-key")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.NotFound
      }

      withAuth(adminJwtTok)(Delete("/event/eid/d-eid")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
      }
      withAuth(adminJwtTok)(Get("/event/eid/d-eid")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.NotFound
      }
    }

    "delete by eid query parameter" in {
      withAuth(adminJwtTok)(Post("/event", ev("d-q"))) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
      }
      withAuth(adminJwtTok)(Delete("/event?eid=d-q")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[EventActionRes].status shouldBe EventActionRes.OK
      }
      withAuth(adminJwtTok)(Get("/event/eid/d-q")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.NotFound
      }
    }
  }

  "Event oid auth" should {
    "let a user query only their oid and hide others" in {
      withAuth(adminJwtTok)(Post("/event", Seq(
        ev("auth-other", oid = 999L),
        ev("auth-mine", oid = 490L),
      ).toJson)) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
      }
      withAuth(userJwt490)(Get("/event?oid=490&size=100")) ~> apiRoutes ~> check {
        val eids = responseAs[Alerts].events.map(_.eid)
        eids should contain("auth-mine")
        eids should not contain "auth-other"
      }
      withAuth(userJwt490)(Get("/event/22587:auth-other?oid=490")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.NotFound
      }
    }

    "reject user create and delete (admin|service only)" in {
      withAuth(userJwt490)(Post("/event?oid=490", ev("auth-user-create", oid = 490L))) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.Forbidden
      }
      withAuth(adminJwtTok)(Post("/event", ev("auth-del", oid = 490L))) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
      }
      withAuth(userJwt490)(Delete("/event/22587:auth-del?oid=490")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.Forbidden
      }
      withAuth(userJwt490)(Delete("/event/eid/auth-del?oid=490")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.Forbidden
      }
      withAuth(userJwt490)(Delete("/event?eid=auth-del&oid=490")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.Forbidden
      }
    }

    "let a service role create Events" in {
      withAuth(serviceJwtTok)(Post("/event", ev("auth-svc", oid = 490L))) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[Alerts].events.head.teid shouldBe 490L
      }
    }

    "reject unauthenticated query/get" in {
      Get("/event?oid=490") ~> apiRoutes ~> check {
        status shouldBe StatusCodes.Unauthorized
      }
      Get("/event/22587:auth-mine") ~> apiRoutes ~> check {
        status shouldBe StatusCodes.Unauthorized
      }
      Get("/event/eid/auth-mine") ~> apiRoutes ~> check {
        status shouldBe StatusCodes.Unauthorized
      }
    }

    "reject user oid mismatch on query/get (canAccessOid)" in {
      withAuth(userJwt490)(Get("/event?oid=999")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.Forbidden
      }
      withAuth(userJwt490)(Get("/event/22587:auth-mine?oid=999")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.Forbidden
      }
      withAuth(userJwt490)(Get("/event/eid/auth-mine?oid=999")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.Forbidden
      }
    }

    "let a user get own Event by Elastic key and eid" in {
      withAuth(adminJwtTok)(Post("/event", ev("auth-get", oid = 490L))) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
      }
      withAuth(userJwt490)(Get("/event/22587:auth-get?oid=490")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[Alert].eid shouldBe "auth-get"
      }
      withAuth(userJwt490)(Get("/event/eid/auth-get?oid=490")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[Alerts].events.head.eid shouldBe "auth-get"
      }
    }

    "reject user without oid" in {
      withAuth(userJwt490)(Get("/event")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.Forbidden
      }
      withAuth(userJwt490)(Get("/event/22587:auth-mine")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.Forbidden
      }
      withAuth(userJwt490)(Get("/event/eid/auth-mine")) ~> apiRoutes ~> check {
        status shouldBe StatusCodes.Forbidden
      }
    }
  }
}
