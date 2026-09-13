package io.syspulse.skel.wf.ext

import scala.concurrent.{Await, Future, Promise}
import scala.concurrent.duration._
import scala.jdk.CollectionConverters._

import org.scalatest.BeforeAndAfterAll
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import akka.actor.typed.ActorSystem
import akka.actor.typed.scaladsl.Behaviors
import akka.http.scaladsl.model.StatusCodes
import akka.http.scaladsl.testkit.ScalatestRouteTest

import io.hacken.ext.wf._
import io.syspulse.skel.wf.ext.server._
import io.syspulse.skel.wf.ext.store.{WorkflowRegistry, WorkflowStoreMem}
import io.syspulse.skel.wf.ext.syslog.{SyslogClient, SyslogOp, SyslogRecord}

class SyslogMem extends SyslogClient {
  private val buf = new java.util.concurrent.ConcurrentLinkedQueue[SyslogRecord]()
  private val toks = new java.util.concurrent.ConcurrentLinkedQueue[Option[String]]()
  def send(rec: SyslogRecord, jwt: Option[String] = None): Future[Unit] = {
    buf.add(rec)
    toks.add(jwt)
    Future.successful(())
  }
  def records: Seq[SyslogRecord] = buf.asScala.toSeq
  def jwts: Seq[Option[String]] = toks.asScala.toSeq
  def clear(): Unit = { buf.clear(); toks.clear() }
}

class SyslogBoom extends SyslogClient {
  def send(rec: SyslogRecord, jwt: Option[String] = None): Future[Unit] = Future.failed(new RuntimeException("syslog boom"))
}

class WorkflowSyslogSpec extends AnyWordSpec with Matchers with ScalatestRouteTest with BeforeAndAfterAll with WfRouteTest {

  import akka.http.scaladsl.marshallers.sprayjson.SprayJsonSupport._
  import WorkflowJson._
  import io.hacken.ext.wf.WorkflowConfigJson._
  import io.hacken.ext.wf.WorkflowSchemaJson._

  val store = new WorkflowStoreMem()
  val stubEngine = new StubEngine
  val syslog = new SyslogMem
  val typedSystem = ActorSystem(Behaviors.empty, "SyslogTestSystem")
  val registry = typedSystem.systemActorOf(WorkflowRegistry(store, stubEngine, syslog), "WorkflowRegistry")

  val routesPromise = Promise[WorkflowRoutes]()
  typedSystem.systemActorOf(Behaviors.setup[Any] { context =>
    routesPromise.success(new WorkflowRoutes(registry, stubEngine)(context, config))
    Behaviors.empty
  }, "test-actor")
  val routes = Await.result(routesPromise.future, 5.seconds)

  override def afterAll(): Unit = {
    typedSystem.terminate()
    Await.result(typedSystem.whenTerminated, 10.seconds)
    super.afterAll()
  }

  def schemaNamed(name: String): WorkflowSchema =
    Post("/schema/dsl", WorkflowSchemaDslReq("Detector.A -> Detector.B", name = Some(name))) ~~> routes.routes ~> check {
      status shouldBe StatusCodes.OK; responseAs[WorkflowSchema]
    }

  "Workflow syslog (successful Engine start/cancel/terminate)" should {

    "emit CREATE with obj.type = WorkflowSchema.name on POST /schema/{id}/start" in {
      syslog.clear()
      val sc = schemaNamed("SyslogStartFlow")
      val started = Post(s"/schema/${sc.id}/start") ~~> routes.routes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[WorkflowConfigs].configs.head
      }
      started.xid shouldBe Some(stubEngine.lastRunId)
      val recs = syslog.records
      recs.map(_.op) shouldBe Seq(SyslogOp.CREATE)
      recs.head.eid shouldBe started.id
      recs.head.`type` shouldBe "Workflow"
      recs.head.obj("name") shouldBe started.name
      recs.head.obj("title") shouldBe started.title
      recs.head.obj("xid") shouldBe started.xid.get
      recs.head.obj("type") shouldBe sc.name
      syslog.jwts shouldBe Seq(Some(adminJwt))
    }

    "emit UPDATE on POST /config/{id}/cancel" in {
      syslog.clear()
      val sc = schemaNamed("SyslogCancelFlow")
      val started = Post(s"/schema/${sc.id}/start") ~~> routes.routes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[WorkflowConfigs].configs.head
      }
      syslog.clear()
      Post(s"/config/${started.id}/cancel") ~~> routes.routes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[WorkflowConfig].status shouldBe WorkflowStatus.CANCELED
      }
      val recs = syslog.records
      recs.map(_.op) shouldBe Seq(SyslogOp.UPDATE)
      recs.head.eid shouldBe started.id
      recs.head.obj("type") shouldBe sc.name
      syslog.jwts shouldBe Seq(Some(adminJwt))
    }

    "emit DELETE on POST /config/{id}/stop" in {
      syslog.clear()
      val sc = schemaNamed("SyslogStopFlow")
      val started = Post(s"/schema/${sc.id}/start") ~~> routes.routes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[WorkflowConfigs].configs.head
      }
      syslog.clear()
      Post(s"/config/${started.id}/stop?reason=done") ~~> routes.routes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[WorkflowConfig].status shouldBe WorkflowStatus.TERMINATED
      }
      val recs = syslog.records
      recs.map(_.op) shouldBe Seq(SyslogOp.DELETE)
      recs.head.eid shouldBe started.id
      recs.head.obj("type") shouldBe sc.name
      syslog.jwts shouldBe Seq(Some(adminJwt))
    }

    "not emit on POST /schema/{id}/spawn" in {
      syslog.clear()
      val sc = schemaNamed("SyslogSpawnFlow")
      Post(s"/schema/${sc.id}/spawn") ~~> routes.routes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[WorkflowConfigs].configs.head.xid shouldBe None
      }
      syslog.records shouldBe empty
    }
  }
}

class WorkflowSyslogFailSpec extends AnyWordSpec with Matchers with ScalatestRouteTest with BeforeAndAfterAll with WfRouteTest {

  import akka.http.scaladsl.marshallers.sprayjson.SprayJsonSupport._
  import WorkflowJson._
  import io.hacken.ext.wf.WorkflowSchemaJson._

  val store = new WorkflowStoreMem()
  val engine = new FailingStartEngine
  val syslog = new SyslogMem
  val typedSystem = ActorSystem(Behaviors.empty, "SyslogFailTestSystem")
  val registry = typedSystem.systemActorOf(WorkflowRegistry(store, engine, syslog), "WorkflowRegistry")

  val routesPromise = Promise[WorkflowRoutes]()
  typedSystem.systemActorOf(Behaviors.setup[Any] { context =>
    routesPromise.success(new WorkflowRoutes(registry, engine)(context, config)); Behaviors.empty
  }, "test-actor")
  val routes = Await.result(routesPromise.future, 5.seconds)

  override def afterAll(): Unit = {
    typedSystem.terminate()
    Await.result(typedSystem.whenTerminated, 10.seconds)
    super.afterAll()
  }

  "Workflow syslog when Engine.start fails" should {
    "not emit and still return FAILED" in {
      val sc = Post("/schema/dsl", WorkflowSchemaDslReq("Detector.A", name = Some("SyslogFailStart"))) ~~> routes.routes ~> check {
        status shouldBe StatusCodes.OK; responseAs[WorkflowSchema]
      }
      Post(s"/schema/${sc.id}/start") ~~> routes.routes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[WorkflowConfigs].configs.head.status shouldBe WorkflowStatus.FAILED
      }
      syslog.records shouldBe empty
    }
  }
}

class WorkflowSyslogHttpFailSpec extends AnyWordSpec with Matchers with ScalatestRouteTest with BeforeAndAfterAll with WfRouteTest {

  import akka.http.scaladsl.marshallers.sprayjson.SprayJsonSupport._
  import WorkflowJson._
  import io.hacken.ext.wf.WorkflowSchemaJson._

  val store = new WorkflowStoreMem()
  val stubEngine = new StubEngine
  val syslog = new SyslogBoom
  val typedSystem = ActorSystem(Behaviors.empty, "SyslogHttpFailTestSystem")
  val registry = typedSystem.systemActorOf(WorkflowRegistry(store, stubEngine, syslog), "WorkflowRegistry")

  val routesPromise = Promise[WorkflowRoutes]()
  typedSystem.systemActorOf(Behaviors.setup[Any] { context =>
    routesPromise.success(new WorkflowRoutes(registry, stubEngine)(context, config)); Behaviors.empty
  }, "test-actor")
  val routes = Await.result(routesPromise.future, 5.seconds)

  override def afterAll(): Unit = {
    typedSystem.terminate()
    Await.result(typedSystem.whenTerminated, 10.seconds)
    super.afterAll()
  }

  "Workflow start when syslog submission fails" should {
    "log.warn and still start the Engine workflow" in {
      val sc = Post("/schema/dsl", WorkflowSchemaDslReq("Detector.A", name = Some("SyslogBoomStart"))) ~~> routes.routes ~> check {
        status shouldBe StatusCodes.OK; responseAs[WorkflowSchema]
      }
      val started = Post(s"/schema/${sc.id}/start") ~~> routes.routes ~> check {
        status shouldBe StatusCodes.OK
        responseAs[WorkflowConfigs].configs.head
      }
      started.xid shouldBe Some(stubEngine.lastRunId)
      started.status should not be WorkflowStatus.FAILED
    }
  }
}
