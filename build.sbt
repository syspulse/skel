javaOptions ++= Seq("-J-Xms2g -J-Xmx2g -J-XX:+UseG1GC")

import scala.sys.process.Process
import Dependencies._
import com.typesafe.sbt.packager.docker.DockerAlias
import com.typesafe.sbt.packager.docker._

Global / semanticdbEnabled := true
Global / onChangedBuildSource := ReloadOnSourceChanges

// Allow unsafe Scala library upgrades to resolve version conflicts
Global / allowUnsafeScalaLibUpgrade := true

// https://www.scala-sbt.org/1.x/docs/Parallel-Execution.html#Built-in+Tags+and+Rules
Test / parallelExecution := true
//test / parallelExecution := false
// I am sorry sbt, this is stupid ->
// Non-concurrent execution is needed for Server with starting / stopping HttpServer
Global / concurrentRestrictions += Tags.limit(Tags.Test, 1)

// Set individual project to use scalapb
// Compile / PB.targets := Seq(
//   scalapb.gen() -> (Compile / sourceManaged).value / "scalapb",
//   scalapb.gen(grpc=false) -> (Compile / sourceManaged).value
// )

licenses := Seq(("ASF2", url("https://www.apache.org/licenses/LICENSE-2.0")))

initialize ~= { _ =>
  System.setProperty("config.file", "conf/application.conf")
  // println(s"envVars >>>>>: ${sys.env.toMap}")
}

//fork := true
test / fork := true
run / fork := true
run / connectInput := true

// inject envs into tests
Test / envVars := sys.env.toMap

enablePlugins(JavaAppPackaging)
enablePlugins(DockerPlugin)
enablePlugins(AshScriptPlugin)
//enablePlugins(JavaAppPackaging, AshScriptPlugin)

// Huge Credits -> https://softwaremill.com/how-to-build-multi-platform-docker-image-with-sbt-and-docker-buildx
// Install emulators:
// docker run -it --rm --privileged tonistiigi/binfmt --install all
//
lazy val ensureDockerBuildx = taskKey[Unit]("Ensure that docker buildx configuration exists")
lazy val dockerBuildWithBuildx = taskKey[Unit]("Build docker images using buildx")
lazy val dockerBuildxSettings = Seq(
  ensureDockerBuildx := {
    if (Process("docker buildx inspect multi-arch-builder").! == 1) {
      Process("docker buildx create --use --name multi-arch-builder", baseDirectory.value).!
    }
  },
  dockerBuildWithBuildx := {
    streams.value.log("Building and pushing image with Buildx")
    dockerAliases.value.foreach(
      alias => Process("docker buildx build --platform=linux/arm64,linux/amd64 --push -t " +
        alias + " .", baseDirectory.value / "target" / "docker"/ "stage").!
    )
  },
  Docker / publish := Def.sequential(
    Docker / publishLocal,
    ensureDockerBuildx,
    dockerBuildWithBuildx
  ).value
)

val dockerRegistryLocal = Seq(
  dockerRepository := Some("docker.u132.net:5000"),
  dockerUsername := Some("syspulse"),
  // this fixes stupid idea of adding registry in publishLocal 
  dockerAlias := DockerAlias(registryHost=None,username = dockerUsername.value, name = name.value, tag = Some(version.value))
)

val dockerRegistryDockerHub = Seq(
  dockerUsername := Some("syspulse")
)

val sharedConfigDocker = Seq(
  maintainer := "Dev0 <dev0@syspulse.io>",
  // openjdk:8-jre-alpine - NOT WORKING ON RP4+ (arm64). Crashes JVM in kubernetes
  // dockerBaseImage := "openjdk:8u212-jre-alpine3.9", //"openjdk:8-jre-alpine",

  // dockerBaseImage := "openjdk:8-jre-alpine",
  // dockerBaseImage := "openjdk:18-slim",
  // dockerBaseImage := "openjdk-s3fs:11-slim",  // WARNING: this image is needed for JavaScript Nashorn !
  // dockerBaseImage := "openjdk:21-slim",
  dockerBaseImage := "openjdk-s3fs:21-slim",
  
  // Add S3 mount options
  // Requires running docker: 
  // --privileged -e AWS_ACCESS_KEY_ID=$AWS_ACCESS_KEY_ID -e AWS_SECRET_ACCESS_KEY=$AWS_SECRET_ACCESS_KEY -e S3_BUCKET=haas-data-dev
  bashScriptExtraDefines += """/mount-s3.sh""",
  // bashScriptExtraDefines += """ls -l /mnt/s3/""",
  
  dockerUpdateLatest := true,
  dockerUsername := Some("syspulse"),
  dockerExposedVolumes := Seq(s"${appDockerRoot}/logs",s"${appDockerRoot}/conf",s"${appDockerRoot}/data","/data"),
  //dockerRepository := "docker.io",
  dockerExposedPorts := Seq(8080),

  Docker / defaultLinuxInstallLocation := appDockerRoot,

  // Docker / daemonUserUid := None,
  // Docker / daemonUser := "daemon",

  // Experiments with S3 mount compatibility
  Docker / daemonUserUid := Some("1000"),  
  // Docker / daemonUser := "ubuntu",
  // Docker / daemonGroupGid := Some("1000"),
  // Docker / daemonGroup := "ubuntu",
  
) ++ dockerRegistryLocal

// Spark is not working with openjdk:18-slim (cannot access class sun.nio.ch.DirectBuffer)
// openjdk:8-jre
// Also, Spark has problems with /tmp (java.io.IOException: Failed to create a temp directory (under /tmp) after 10 attempts!)
val sharedConfigDockerSpark = sharedConfigDocker ++ Seq(
  //dockerBaseImage := "openjdk:8-jre-alpine",
  dockerBaseImage := "openjdk:11-jre-slim",
  Docker / daemonUser := "root"
)

val sharedConfig = Seq(
    //retrieveManaged := true,  
    organization    := "io.syspulse",
    scalaVersion    := Dependencies.scala,
    name            := "skel",
    version         := skelVersion,

    scalacOptions ++= Seq("-unchecked", "-deprecation", "-feature", "-language:existentials", "-language:implicitConversions", "-language:higherKinds", "-language:reflectiveCalls", "-language:postfixOps"),
    // javacOptions ++= Seq("-target", "1.8", "-source", "1.8"),
    javacOptions ++= Seq("-target", "11", "-source", "11"),
    scalacOptions += "-release:11",
    
    crossVersion := CrossVersion.binary,
    resolvers ++= Seq(
      Resolver.mavenLocal,
      Opts.resolver.sonatypeSnapshots,
      Opts.resolver.sonatypeReleases,
      //"spray repo"         at "https://repo.spray.io/",
      "sonatype releases"  at "https://oss.sonatype.org/content/repositories/releases/",
      "sonatype snapshots" at "https://oss.sonatype.org/content/repositories/snapshots/",
      "typesafe repo"      at "https://repo.typesafe.com/typesafe/releases/",
      "confluent repo"     at "https://packages.confluent.io/maven/",
      "consensys repo"     at "https://artifacts.consensys.net/public/maven/maven/",
      "consensys teku"     at "https://artifacts.consensys.net/public/teku/maven/",
      "mchv"               at "https://mvn.mchv.eu/repository/mchv/"
    ),

    // needed to fix error with quill-jasync
    // org.scala-lang.modules:scala-java8-compat_2.13:1.0.2 (early-semver) is selected over {1.0.0, 0.9.1}
    libraryDependencySchemes += "org.scala-lang.modules" %% "scala-java8-compat" % VersionScheme.Always,

    // ----------------------- Bloop specific settings -------------------------------------------
    // Add conf/ directory to classpath for running (NOT packaged in JAR)
    Compile / unmanagedClasspath += Attributed.blank(baseDirectory.value / "conf"),
    Runtime / unmanagedClasspath += Attributed.blank(baseDirectory.value / "conf"),

    // Set working directory to project directory (not workspace root) for Bloop
    run / javaOptions := {
      val base = baseDirectory.value
      Seq(s"-Duser.dir=$base")
    },
    Compile / javaOptions := {
      val base = baseDirectory.value
      Seq(s"-Duser.dir=$base")
    }, 
  )

// assemblyMergeStrategy in assembly := {
  // case "application.conf" => MergeStrategy.concat
  // case "reference.conf" => MergeStrategy.concat
  // case PathList("META-INF", xs @ _*) => MergeStrategy.discard
  // case PathList("META-INF/MANIFEST.MF", xs @ _*) => MergeStrategy.discard
  // case PathList("snakeyaml-1.27-android.jar", xs @ _*) => MergeStrategy.discard
  // case PathList("commons-logging-1.2.jar", xs @ _*) => MergeStrategy.discard
  // case x => MergeStrategy.first
// }


val sharedConfigPlugin = Seq(
  assembly / assemblyMergeStrategy := {
      case PathList("META-INF/MANIFEST.MF", xs @ _*) => MergeStrategy.concat
      case x => {
        val oldStrategy = (assembly / assemblyMergeStrategy).value
        oldStrategy(x)
      }
  }
)

val sharedConfigAssemblyTeku = Seq(
  assembly / assemblyMergeStrategy := {
      case x if x.contains("module-info.class") => MergeStrategy.concat
      case x if x.contains("io.netty.versions.properties") => MergeStrategy.first
      case x if x.contains("slf4j/impl/StaticMarkerBinder.class") => MergeStrategy.first
      case x if x.contains("slf4j/impl/StaticMDCBinder.class") => MergeStrategy.first
      case x if x.contains("slf4j/impl/StaticLoggerBinder.class") => MergeStrategy.first
      case x if x.contains("google/protobuf") => MergeStrategy.first
      case x => {
        val oldStrategy = (assembly / assemblyMergeStrategy).value
        oldStrategy(x)
      }
  },
  assembly / assemblyExcludedJars := {
    val cp = (assembly / fullClasspath).value
    cp filter { f => {
        f.data.getName.contains("bcprov-") || 
        f.data.getName.contains("snakeyaml-1.27-android.jar") || 
        f.data.getName.contains("jakarta.activation-api-1.2.1")
      }
    }
  },
  
  assembly / test := {}  
)

val sharedConfigAssembly = Seq(
  assembly / assemblyMergeStrategy := {
      case x if x.contains("module-info.class") => MergeStrategy.discard
      case x if x.contains("io.netty.versions.properties") => MergeStrategy.first
      case x if x.contains("slf4j/impl/StaticMarkerBinder.class") => MergeStrategy.first
      case x if x.contains("slf4j/impl/StaticMDCBinder.class") => MergeStrategy.first
      case x if x.contains("slf4j/impl/StaticLoggerBinder.class") => MergeStrategy.first
      case x if x.contains("google/protobuf") => MergeStrategy.first
      case x => {
        val oldStrategy = (assembly / assemblyMergeStrategy).value
        oldStrategy(x)
      }
  },
  assembly / assemblyExcludedJars := {
    val cp = (assembly / fullClasspath).value
    cp filter { f =>
      f.data.getName.contains("snakeyaml-1.27-android.jar") || 
      f.data.getName.contains("jakarta.activation-api-1.2.1") ||
      f.data.getName.contains("jakarta.activation-2.0.1") 
      //|| f.data.getName.contains("activation-1.1.1.jar") 
      //|| f.data.getName == "spark-core_2.11-2.0.1.jar"
    }
  },
  
  assembly / test := {}
)

val sharedConfigAssemblySparkAWS = Seq(
  assembly / assemblyMergeStrategy := {
      case x if x.contains("module-info.class") => MergeStrategy.discard
      case x if x.contains("io.netty.versions.properties") => MergeStrategy.first
      case x if x.contains("slf4j/impl/StaticMarkerBinder.class") => MergeStrategy.first
      case x if x.contains("slf4j/impl/StaticMDCBinder.class") => MergeStrategy.first
      case x if x.contains("slf4j/impl/StaticLoggerBinder.class") => MergeStrategy.first
      case x if x.contains("google/protobuf") => MergeStrategy.first
      case x if x.contains("org/apache/spark/unused/UnusedStubClass.class") => MergeStrategy.first
      case x if x.contains("git.properties") => MergeStrategy.discard
      case x if x.contains("mozilla/public-suffix-list.txt") => MergeStrategy.first
      case x => {
        val oldStrategy = (assembly / assemblyMergeStrategy).value
        oldStrategy(x)
      }
  },
  assembly / assemblyExcludedJars := {
    val cp = (assembly / fullClasspath).value
    cp filter { f =>
      f.data.getName.contains("snakeyaml-1.27-android.jar") || 
      f.data.getName.contains("jakarta.activation-api-1.2.1") ||
      f.data.getName.contains("jakarta.activation-api-1.1.1") ||
      f.data.getName.contains("jakarta.activation-2.0.1.jar") ||
      f.data.getName.contains("jakarta.annotation-api-1.3.5.jar") ||
      f.data.getName.contains("jakarta.ws.rs-api-2.1.6.jar") ||
      f.data.getName.contains("commons-logging-1.1.3.jar") ||
      f.data.getName.contains("aws-java-sdk-bundle-1.11.563.jar") ||
      f.data.getName.contains("jcl-over-slf4j-1.7.30.jar") ||
      (f.data.getName.contains("netty") && (f.data.getName.contains("4.1.50.Final.jar") || (f.data.getName.contains("netty-all-4.1.68.Final.jar"))))

      //|| f.data.getName == "spark-core_2.11-2.0.1.jar"
    }
  },
  
  assembly / test := {}
)

val sharedConfigAssemblySpark = Seq(
  assembly / assemblyMergeStrategy := {
      case x if x.contains("module-info.class") => MergeStrategy.discard
      case x if x.contains("io.netty.versions.properties") => MergeStrategy.first
      case x if x.contains("slf4j/impl/StaticMarkerBinder.class") => MergeStrategy.first
      case x if x.contains("slf4j/impl/StaticMDCBinder.class") => MergeStrategy.first
      case x if x.contains("slf4j/impl/StaticLoggerBinder.class") => MergeStrategy.first
      case x if x.contains("google/protobuf") => MergeStrategy.first
      case x if x.contains("org/apache/spark/unused/UnusedStubClass.class") => MergeStrategy.first
      case x if x.contains("git.properties") => MergeStrategy.discard
      case x if x.contains("mozilla/public-suffix-list.txt") => MergeStrategy.first
      case x => {
        val oldStrategy = (assembly / assemblyMergeStrategy).value
        oldStrategy(x)
      }
  },
  assembly / assemblyExcludedJars := {
    val cp = (assembly / fullClasspath).value
    cp filter { f =>
      f.data.getName.contains("snakeyaml-1.27-android.jar") || 
      f.data.getName.contains("jakarta.activation-api-1.2.1") ||
      f.data.getName.contains("jakarta.activation-api-1.1.1") ||
      f.data.getName.contains("jakarta.activation-2.0.1.jar") ||
      f.data.getName.contains("jakarta.annotation-api-1.3.5.jar") ||
      f.data.getName.contains("jakarta.ws.rs-api-2.1.6.jar") ||
      // f.data.getName.contains("commons-logging-1.1.3.jar") ||
      f.data.getName.contains("aws-java-sdk-bundle-1.11.563.jar") ||
      f.data.getName.contains("jcl-over-slf4j-1.7.30.jar") ||
      //(f.data.getName.contains("netty") && (f.data.getName.contains("4.1.50.Final.jar") || (f.data.getName.contains("netty-all-4.1.68.Final.jar"))))
      f.data.getName.contains("netty") && f.data.getName.contains("4.1.50.Final.jar")

      //|| f.data.getName == "spark-core_2.11-2.0.1.jar"
    }
  },
  
  assembly / test := {}
)


def appDockerConfig(appName:String,appMainClass:String,appConfigs:Seq[String]=Seq.empty) = {  
  Seq(
    name := appName,

    run / mainClass := Some(appMainClass),
    assembly / mainClass := Some(appMainClass),
    Compile / mainClass := Some(appMainClass), // <-- This is very important for DockerPlugin generated stage1 script!
    assembly / assemblyJarName := jarPrefix + appName + "-" + "assembly" + "-"+  skelVersion + ".jar",

    Universal / mappings ++= {
      appConfigs.map(c => (file(baseDirectory.value.getAbsolutePath+"/conf/"+c), "conf/"+c))
    },
    Universal / mappings += file(baseDirectory.value.getAbsolutePath+"/conf/application.conf") -> "conf/application.conf",
    Universal / mappings += file(baseDirectory.value.getAbsolutePath+"/conf/logback.xml") -> "conf/logback.xml",
    bashScriptExtraDefines += s"""addJava "-Dconfig.file=${appDockerRoot}/conf/application.conf"""",
    bashScriptExtraDefines += s"""addJava "-Dlogback.configurationFile=${appDockerRoot}/conf/logback.xml"""",           
  ) 
}

def appAssemblyConfig(appName:String,appMainClass:String) = 
  Seq(
    name := appName,
    run / mainClass := Some(appMainClass),
    assembly / mainClass := Some(appMainClass),
    Compile / mainClass := Some(appMainClass),
    assembly / assemblyJarName := jarPrefix + appName + "-" + "assembly" + "-"+  skelVersion + ".jar",
  )

def appVersionConfig(ver: Option[String] = None) = Seq(
  // Classpath root `version.properties` for [[io.syspulse.skel.config.ConfigurationArgs]] (same as adding under src/main/resources)
  Compile / resourceGenerators += Def.task {
    val out = (Compile / resourceManaged).value / "version.properties"
    IO.write(out, s"version=${ver.getOrElse(version.value)}\n")
    Seq(out)
  }.taskValue
)

// ======================================================================================================================
lazy val root = (project in file("."))
  .aggregate(skel_core, 
            skel_serde, 
            skel_cron, 
            skel_video, 
            skel_test, 
            skel_http, 
            auth_core,
            auth_ext, 
            skel_auth, 
            skel_user, 
            skel_kafka, 
            skel_otp, 
            skel_crypto, 
            skel_dsl, 
            skel_scrap, 
            skel_cli, 
            db_cli,
            db_guard,
            skel_plugin,
            ingest_core, 
            ingest_flow,
            ingest_elastic,
            ingest_dynamo,
            ingest_twitter,
            ingest_coingecko,
            ingest_telegram,
            skel_ingest,
            skel_enroll,
            skel_syslog,
            syslog_core,
            skel_notify,
            notify_core,
            skel_tag,            
            skel_job,
            job_core,            
            crypto_kms,
            blockchain_core,
            blockchain_rpc,
            blockchain_evm,
            blockchain_tron,
            blockchain_solana,
            blockchain_label,
            eth_core,
            eth_protocols,
            eth_x402,
            skel_dns,
            ai_core,
            ai_agent,
            skel_ai,
            skel_tls,
            tools,
            skel_test,
            skel_script,
            skel_dash,
            skel_explain,
            skel_odometer,
            ai_mcp,

            telemetry_gen0,
            telemetry_ext,
  )
  .dependsOn(
            skel_core, 
            skel_serde, 
            skel_cron, 
            skel_video, 
            skel_test, 
            skel_http, 
            auth_core, 
            auth_ext, 
            skel_auth, 
            skel_user, 
            skel_kafka, 
            skel_otp, 
            skel_crypto, 
            skel_dsl, 
            skel_scrap, 
            skel_cli, 
            db_cli,
            db_guard,
            skel_plugin,
            ingest_core,
            ingest_flow,
            ingest_elastic,
            ingest_dynamo,
            ingest_twitter,
            ingest_coingecko,
            ingest_telegram,
            skel_ingest,
            skel_enroll,
            skel_syslog,
            syslog_core,
            skel_notify,
            notify_core,
            skel_tag,             
            skel_job,
            job_core,
            blockchain_core,
            blockchain_rpc,
            blockchain_evm,
            blockchain_tron,
            blockchain_solana,
            blockchain_label,
            eth_protocols,
            eth_core,
            skel_dns,
            skel_ai,
            ai_core,
            ai_agent,
            skel_tls,
            skel_test,
            skel_script,
            skel_dash,
            skel_explain,
            skel_odometer,
            ai_mcp,

            telemetry_gen0,
            telemetry_ext,
  )
  .disablePlugins(sbtassembly.AssemblyPlugin) // this is needed to prevent generating useless assembly and merge error
  .settings(
    
    sharedConfig,
    sharedConfigDocker,
    dockerBuildxSettings
  )

lazy val skel_core = (project in file("skel-core"))
  .disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      name := "skel-core",
      libraryDependencies ++= 
        libAkka ++ 
        libHttp ++ 
        libCommon ++ 
        libSkel ++ 
        libDB ++ 
        
        libTest ++ 
        Seq(
          libUUID, 
          libScodecBits,
          libUpickleLib,
          libRequests,
          
          libDirWatcher,
          libDirWatcherScala,
        ),
    )

// ATTENTION:
// serde currently injects log4j-1.7.2 due to old Hadoop dependency !
// it breaks logging with log4j2 !
// FIXME !
lazy val skel_serde = (project in file("skel-serde"))
  .dependsOn(skel_core) // needed only for App application
  // .disablePlugins(sbtassembly.AssemblyPlugin)
  .enablePlugins(JavaAppPackaging)
  .settings (
      sharedConfig,
      sharedConfigAssembly,
      
      appAssemblyConfig("skel-serde","io.syspulse.skel.serde.App"),
      //name := "skel-serde",

      libraryDependencies ++= libCommon ++
        libTest ++ 
        Seq(
          libUUID, 
          libAvro4s,
          libUpickleLib,
          libScodecBits,

          libParq,
          libHadoop,          
        ),
    )

// =============================================================================
// Disabled because of Bloop errors
// =============================================================================    
// lazy val skel_protobuf = (project in file("skel-protobuf"))
//   .dependsOn(skel_core)
//   .enablePlugins(JavaAppPackaging)
//   .settings (
//       sharedConfig,
//       sharedConfigAssembly,
      
//       appAssemblyConfig("skel-protobuf","io.syspulse.skel.protobuf.App"),
//       // name := "skel-serde",

//       Compile / PB.protoSources := Seq(sourceDirectory.value / "main" / "proto"),
//       Compile / PB.targets := Seq(
//         scalapb.gen() -> (Compile / sourceManaged).value / "scalapb"
//       ),
//       Compile / PB.protocOptions += "-I/usr/include",
//       Compile / unmanagedSourceDirectories += baseDirectory.value / "target" / "scala-2.13" / "src_managed",
      

//       libraryDependencies ++= libCommon ++
//         libTest ++ 
//         Seq(
//           libUUID, 
          
//           // libProtobufProtoc,
//           // libProtobufJava,          
//           "com.google.api.grpc" % "proto-google-common-protos" % "2.43.0",

//           "io.grpc" % "grpc-protobuf" % scalapb.compiler.Version.grpcJavaVersion,//"1.66.0",
//           "io.grpc" % "grpc-netty" % scalapb.compiler.Version.grpcJavaVersion,
//           "com.thesamet.scalapb" %% "scalapb-runtime-grpc" % scalapb.compiler.Version.scalapbVersion,

//           libScalapbRuntime 
//         ),
//     )

lazy val skel_test = (project in file("skel-test"))
  .disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      name := "skel-test",
      libraryDependencies ++= 
        libAkka ++ 
        libHttp ++ 
        libCommon ++ 
        libSkel ++ 
        libDB ++ 
        libTestLib ++
        Seq(),
    )

lazy val skel_cron = (project in file("skel-cron"))
  .dependsOn(skel_core)
  .enablePlugins(JavaAppPackaging)
  // .disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      sharedConfigAssembly,
      
      appAssemblyConfig("skel-cron",appBootClassCron),
      
      libraryDependencies ++= libCommon ++ libTest ++ 
        Seq(
          libQuartz
        ),
    )


lazy val skel_http = (project in file("skel-http"))
  .dependsOn(skel_core)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig(appNameHttp,appBootClassHttp),

    libraryDependencies ++= libSkel ++ libHttp ++ libDB ++ libTest ++ Seq(
    ),
  )

lazy val auth_core = (project in file("skel-auth/auth-core"))
  .dependsOn(skel_core, skel_test % Test)
  .settings (
    sharedConfig,
    name := "skel-auth-core",
    
    libraryDependencies ++= libJwt ++ Seq(
      libRequests,  // for JWKS http request
      libUpickleLib,
      libCasbin
    ),    
  )

lazy val auth_ext = (project in file("skel-auth/auth-ext"))
  .dependsOn(skel_core, auth_core, skel_test % Test)
  .settings (
    sharedConfig,
    name := "skel-auth-ext",
    
    libraryDependencies ++= libJwt ++ Seq(
      libUpickleLib      
    ),    
  )

lazy val skel_auth = (project in file("skel-auth"))
  .dependsOn(skel_core,skel_crypto,auth_core,skel_user)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    Universal / mappings += file(baseDirectory.value.getAbsolutePath+"/conf/permissions-model-rbac.conf") -> "conf/permissions-model-rbac.conf",
    Universal / mappings += file(baseDirectory.value.getAbsolutePath+"/conf/permissions-policy-rbac.csv") -> "conf/permissions-policy-rbac.csv",
    
    appDockerConfig(appNameAuth,appBootClassAuth),
    //appAssemblyConfig(appNameAuth,appBootClassAuth),

    libraryDependencies ++= libSkel ++ libHttp ++ libDB ++ libTest ++ libJwt ++ Seq(
      libUpickleLib,
      libRequests,
      libScalaTags,
      libCask,
      libCasbin
    ),    
  )

lazy val skel_otp = (project in file("skel-otp"))
  .dependsOn(skel_core, auth_core, skel_test % Test)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (

    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig(appNameOtp,appBootClassOtp),

    libraryDependencies ++= libSkel ++ libHttp ++ libDB ++ libTest ++ Seq(      
        libKuroOtp,
        libQR
    ),
  )


lazy val skel_user = (project in file("skel-user"))
  .dependsOn(skel_core,auth_core)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (

    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig(appNameUser,appBootClassUser,Seq("application-dev.conf","application-user.conf")),

    libraryDependencies ++= libSkel ++ libHttp ++ libDB ++ libTest ++ Seq(  
    ),    
  )

lazy val skel_kafka= (project in file("skel-kafka"))
  .dependsOn(skel_core)
  .settings (
    sharedConfig,
    sharedConfigAssembly,

    appAssemblyConfig(appNameKafka,appBootClassKafka),

    libraryDependencies ++= Seq(
      libAkkaKafka,
      libKafkaAvroSer
    ),
  )  
lazy val crypto_core = (project in file("skel-crypto/crypto-core"))
  .dependsOn(skel_core)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      sharedConfigAssembly,      
      name := "crypto-core",
      
      libraryDependencies ++= libTest ++ Seq(        
        libBouncyCastle,
      )
    )

lazy val eth_core = (project in file("skel-crypto/eth-core"))
  .dependsOn(skel_core,blockchain_core)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      sharedConfigAssembly,      
      name := "eth-core",
      
      libraryDependencies ++= libTest ++ libWeb3j ++ Seq(
        libBLS,
        libBLSKeystore,
        libHKDF,

        libEthAbi,
        libOssLabzEvmAbi,
      )
    )

lazy val skel_crypto = (project in file("skel-crypto"))
  .dependsOn(skel_core,eth_core,blockchain_core)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
    sharedConfig,
    sharedConfigAssemblyTeku,
    //sharedConfigAssembly,
    name := "skel-crypto",

      libraryDependencies ++= Seq() ++ //Seq(libLog4j2Api, libLog4j2Core) ++ 
        libTest ++ libWeb3j ++ Seq(
          libOsLib,
          libUpickleLib,
          libScodecBits,
          // libHKDF,
          // libBLS,
          // libBLSKeystore,
          libSSSS,

          // libEthAbi,
          // libOssLabzEvmAbi,

          libDirWatcher,
          libDirWatcherScala,
        ),
      // this is important option to support latest log4j2 
      assembly / packageOptions += sbt.Package.ManifestAttributes("Multi-Release" -> "true")
    )

lazy val crypto_kms = (project in file("skel-crypto/crypto-kms"))
  .dependsOn(skel_core,skel_crypto)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      sharedConfigAssemblyTeku,
      //sharedConfigAssembly,
      name := "crypto-kms",
      libraryDependencies ++= Seq() ++ //Seq(libLog4j2Api, libLog4j2Core) ++ 
        libTest ++ libWeb3j ++ Seq(
          libOsLib,
          libUpickleLib,

          libAWSJavaKMS
        ),
      // this is important option to support latest log4j2 
      assembly / packageOptions += sbt.Package.ManifestAttributes("Multi-Release" -> "true")
    )

lazy val eth_protocols = (project in file("skel-crypto/eth-protocols"))
  .dependsOn(skel_core,skel_crypto,blockchain_core,blockchain_rpc)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      sharedConfigAssemblyTeku,
      //sharedConfigAssembly,
      name := "eth-protocols",
      libraryDependencies ++= Seq() ++ //Seq(libLog4j2Api, libLog4j2Core) ++ 
        libTest ++ libWeb3j ++ Seq(
          libOsLib,
          libUpickleLib,
        ),      
    )

lazy val eth_x402 = (project in file("skel-crypto/eth-x402"))
  .dependsOn(skel_core,skel_crypto,eth_core)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      sharedConfigAssemblyTeku,
      name := "eth-x402",
      libraryDependencies ++= Seq() ++
        libTest ++ libWeb3j ++ Seq(
          libOsLib,
          libUpickleLib,
        ),
      // this is important option to support latest log4j2 
      assembly / packageOptions += sbt.Package.ManifestAttributes("Multi-Release" -> "true")
    )

lazy val skel_flow = (project in file("skel-flow"))
  .dependsOn(skel_core)
  .disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      name := "skel-flow",
      libraryDependencies ++= libTest ++ Seq(
        libOsLib,
        libUpickleLib,
      )
    )

lazy val skel_scrap = (project in file("skel-scrap"))
  .dependsOn(skel_core,skel_cron,skel_flow)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  // .enablePlugins(AshScriptPlugin)
  .settings (
    
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig(appNameScrap,appBootClassScrap),

    libraryDependencies ++= libHttp ++ libDB ++ libTest ++ Seq(
      libCask,
      libOsLib,
      libUpickleLib,
      libScalaScraper,
      libInfluxDB
    ),
     
  )

lazy val ingest_core = (project in file("skel-ingest/ingest-core"))
  .dependsOn(skel_core, skel_serde)
  //.enablePlugins(JavaAppPackaging)
  .disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
    sharedConfig,
    //sharedConfigAssembly,
    //appAssemblyConfig("skel-ingest",""),
    name := "ingest-core",

    libraryDependencies ++= libAkka ++ Seq(
      
      libUpickleLib,
      libScalaTest % Test,
    ),        
  )

lazy val ingest_dynamo = (project in file("skel-ingest/ingest-dynamo"))
  .dependsOn(skel_core,skel_video,ingest_core)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  // .enablePlugins(AshScriptPlugin)
  .settings (
    
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig("ingest-dynamo",appBootClassDynamo),

    libraryDependencies ++= libHttp ++ Seq(
      libAlpakkaDynamo
    ),  
  )
 
lazy val ingest_elastic = (project in file("skel-ingest/ingest-elastic"))
  .dependsOn(skel_core, ingest_core)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  // .enablePlugins(AshScriptPlugin)
  .settings (
    
    sharedConfig,
    sharedConfigAssembly,
    
    appDockerConfig("ingest-elastic",appBootClassElastic),

    libraryDependencies ++= Seq(
      libAlpakkaElastic
    ),  
  )

lazy val ingest_twitter = (project in file("skel-ingest/ingest-twitter"))
  .dependsOn(skel_core, ingest_core)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  // .enablePlugins(AshScriptPlugin)
  .settings (

    sharedConfig,
    sharedConfigAssembly,

    appDockerConfig("ingest-twitter","io.syspulse.skel.ingest.twitter.App"),

    libraryDependencies ++= Seq(
      //libTwitter4s, // deprecated, not supported any longer

      libRequests
    ),
  )

lazy val ingest_telegram = (project in file("skel-ingest/ingest-telegram"))
  .dependsOn(skel_core, ingest_core)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .settings (

    sharedConfig,
    sharedConfigAssembly,

    appDockerConfig("ingest-telegram","io.syspulse.skel.telegram.App"),

    libraryDependencies ++= libTelegram ++ Seq(
      
    ),
  )

lazy val skel_ingest = (project in file("skel-ingest"))
  .dependsOn(skel_core, skel_serde, ingest_core, ingest_elastic, skel_kafka, ingest_twitter, ingest_telegram)
  //.enablePlugins(JavaAppPackaging)
  .disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
    sharedConfig,
    //sharedConfigAssembly,
    //appAssemblyConfig("skel-ingest",""),
    name := "skel-ingest",

    libraryDependencies ++= libHttp ++ libAkka ++ libAlpakka ++ libPrometheus ++ libDB ++ Seq(
      libAkkaRemote,
      
      libAlpakkaFile,
      //libAlpakkaSlick,      
      
      libAkkaQuartz,      
      libUpickleLib,

      libParq,
      libParqAkka,
      libHadoop,

      libRedis,

      libUpickleLib,

      libScalaTest % Test,
    ),        
  )

lazy val ingest_flow = (project in file("skel-ingest/ingest-flow"))
  .dependsOn(skel_core, skel_ingest, ingest_twitter, ingest_coingecko, skel_ai, skel_script)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .settings (
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    // appAssemblyConfig("ingest-flow","io.syspulse.skel.ingest.flow.App"),    
    appDockerConfig("ingest-flow","io.syspulse.skel.ingest.flow.App"),    

    libraryDependencies ++= Seq(
      libScalaTest % Test,      
    ),        
  )

lazy val ingest_proxy = (project in file("skel-ingest/ingest-proxy"))
  .dependsOn(skel_core, skel_ingest)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .settings (
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig("ingest-proxy","io.syspulse.skel.ingest.proxy.App"),    

    libraryDependencies ++= Seq(
      libCsv,
      libScalaTest % Test,      
    ),        
  )


lazy val stream_std = (project in file("skel-stream/stream-std"))
  .dependsOn(skel_core,skel_dsl)
  .enablePlugins(JavaAppPackaging)
  //.enablePlugins(DockerPlugin)
  //.enablePlugins(AshScriptPlugin)
  .settings (

    sharedConfig,
    sharedConfigAssembly,
    //sharedConfigDocker,
    //dockerBuildxSettings,

    appDockerConfig("stream-std","io.syspulse.skel.stream.AppStream"),

    libraryDependencies ++= libHttp ++ libAkka ++ libAlpakka ++ libPrometheus ++ Seq(      
      libUpickleLib
    ),

  )

lazy val skel_cli = (project in file("skel-cli"))
  .dependsOn(skel_core,skel_crypto)
  .settings (
    sharedConfig,
    sharedConfigAssembly,
    
    appAssemblyConfig("skel-cli","io.syspulse.skel.cli.App"),
    
    libraryDependencies ++= libCommon ++ libHttp ++ libTest ++ 
      Seq(        
        libOsLib,
        libUpickleLib,
        libJline
      ),
  )

lazy val skel_db = (project in file("skel-db"))
  .disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
    sharedConfig,
    name := "skel-db",
    
    libraryDependencies ++= libDB ++
      Seq(

      ),
  )

lazy val db_guard = (project in file("skel-db/db-guard"))
  .disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      name := "db-guard",
      libraryDependencies ++= libCommon ++  libTest ++ Seq(
        libUUID
      )
    )

  
lazy val db_cli = (project in file("skel-db/db-cli"))
  .dependsOn(skel_core,skel_cli)
  .settings (
      sharedConfig,
      sharedConfigAssembly,      
      appAssemblyConfig("db-cli","io.syspulse.skel.db.AppCliDB"),
      
      libraryDependencies ++= libCommon ++ libHttp ++ libTest ++ 
        Seq(
          
        ),
    )

lazy val skel_dsl = (project in file("skel-dsl"))
  .dependsOn(skel_core)
  .enablePlugins(JavaAppPackaging) // for experiments
  .settings (
      sharedConfig,
      
      // Only for experiments
      sharedConfigAssembly,      
      appAssemblyConfig("skel-dsl","io.syspulse.skel.dsl.App"),
      //name := "skel-dsl",

      libraryDependencies ++= libCommon ++ libTest ++
        Seq(
          "org.scala-lang" % "scala-compiler" % scalaVersion.value,

          libUpickleLib,

          libNashorn,
          libGraalPolyglot,
          libGraalPolyglotJS,
          libGraalJSScriptEngine,
        ),
    )


lazy val spark_convert = (project in file("skel-spark/spark-convert"))
  .dependsOn(skel_core)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (

    sharedConfig,
    sharedConfigAssemblySparkAWS,
    sharedConfigDockerSpark,
    dockerBuildxSettings,

    appDockerConfig("spark-convert","io.syspulse.skel.spark.CsvConvert"),

    version := "0.0.7",

    libraryDependencies ++= libSparkAWS ++ Seq(
      
    ),
  )

lazy val spark_read = (project in file("skel-spark/spark-read"))
  .dependsOn(skel_core)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (

    sharedConfig,
    sharedConfigAssemblySpark,
    sharedConfigDockerSpark,
    dockerBuildxSettings,

    appDockerConfig("spark-read","io.syspulse.skel.spark.AppSparkRead"),
    
    libraryDependencies ++= libSpark ++ Seq(
      
    ),
  )

lazy val skel_enroll = (project in file("skel-enroll"))
  .dependsOn(skel_core,auth_core,skel_crypto,skel_user,skel_notify,skel_test % Test)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (

    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    //name := "skel-enroll",
    appDockerConfig("skel-enroll","io.syspulse.skel.enroll.App"),

    libraryDependencies ++= libSkel ++ libHttp ++ libDB ++ libTest ++ Seq(
      libAkkaPersistence,
      libAkkaPersistenceTest,
      libAkkaSerJackon,
      libAkkaPersistJDBC,
      libSlick,
      libSlickHikari,
      libH2,
      libLevelDB
      //libAkkaSerJackon
    ),
  )

lazy val pdf = (project in file("skel-pdf"))
  .dependsOn(skel_core)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (

    sharedConfig,
    sharedConfigAssembly,
    
    
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    //name := "skel-pdf",
    appDockerConfig("skel-pdf","io.syspulse.skel.pdf.App"),

    libraryDependencies ++= libHttp ++ libPdfGen ++ Seq(
      libScalaTest,
      libLaikaCore,
      libLaikaIo      
    ),
  )

lazy val syslog_core = (project in file("skel-syslog/syslog-core"))
  .dependsOn(skel_core,auth_core,skel_kafka)
  .disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
    sharedConfig,
  
    name := "syslog-core",

    libraryDependencies ++= libSkel ++ libTest ++ Seq(

    ),    
  )


lazy val skel_syslog = (project in file("skel-syslog"))
  .dependsOn(skel_core,syslog_core,auth_core,skel_ingest)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  // .enablePlugins(AshScriptPlugin)
  .settings (
    
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig("skel-syslog","io.syspulse.skel.syslog.App"),

    libraryDependencies ++= libSkel ++ libHttp ++ libTest ++ Seq(
      libAlpakkaElastic,
      libElastic4s
    ),  
  )

lazy val skel_video = (project in file("skel-video"))
  .dependsOn(skel_core,auth_core,skel_ingest,ingest_elastic)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .settings (
    
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig("skel-video","io.syspulse.skel.video.App"),

    libraryDependencies ++= libCommon ++ 
      Seq(
        libElastic4s,
        libAkkaHttpSpray,
        libUUID,
      ),
  )

lazy val notify_core = (project in file("skel-notify/notify-core"))
  .dependsOn(skel_core,auth_core,skel_kafka)
  .disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
    sharedConfig,
  
    name := "notify-core",

    libraryDependencies ++= libSkel ++ libTest ++ Seq(

    ),    
  )

lazy val skel_notify = (project in file("skel-notify"))
  .dependsOn(skel_core,notify_core,auth_core,syslog_core,skel_dsl)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (

    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig("skel-notify","io.syspulse.skel.notify.App"),

    libraryDependencies ++= libSkel ++ libHttp ++ libDB ++ libTest ++ Seq(
      libAWSJavaSNS,
      libCourier
    ),    
  )

lazy val skel_tag = (project in file("skel-tag"))
  .dependsOn(skel_core,auth_core,skel_ingest,skel_cron)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (

    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig("skel-tag","io.syspulse.skel.tag.App"),

    libraryDependencies ++= libSkel ++ libHttp ++ libDB ++ libTest ++ Seq(
      libElastic4s
    ),    
  )

lazy val telemetry_gen0 = (project in file("skel-telemetry/telemetry-gen0"))
  .dependsOn(skel_core,auth_core,auth_ext,skel_ingest,skel_cli,skel_cron)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (

    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig("telemetry-gen0","io.syspulse.skel.telemetry.App"),

    libraryDependencies ++= libSkel ++ libHttp ++ libDB ++ libTest ++ Seq(
      libElastic4s,
      libAlpakkaDynamo
    ),    
  )

lazy val telemetry_ext = (project in file("skel-telemetry/telemetry-ext"))
  .dependsOn(skel_core,auth_core,auth_ext,skel_ingest, blockchain_core)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (

    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig("telemetry-ext","io.syspulse.skel.telemetry.ext.App"),

    libraryDependencies ++= libSkel ++ libHttp ++ libTest ++ Seq(

    ),    
  )

lazy val wf_exec = (project in file("skel-wf/wf-exec"))
  .dependsOn(skel_core,notify_core,skel_dsl)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,
    
    appDockerConfig("wf-exec","io.syspulse.skel.wf.App"),

    libraryDependencies ++= libSkel ++ libHttp ++ libDB ++ libTest ++ Seq(
      libOsLib,
      libUpickleLib,
    )
  )

lazy val wf_temporal = (project in file("skel-wf/wf-temporal"))
  .dependsOn(skel_core)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig("wf-temporal","io.syspulse.skel.wf.temporal.App"),

    libraryDependencies ++= libSkel ++ libHttp ++ libDB ++ libTest ++ libTemporal ++ Seq(
      libOsLib,
      libUpickleLib,
    ),

    // Force gRPC version to match Temporal SDK requirements
    dependencyOverrides ++= Seq(
      "io.grpc" % "grpc-api" % grpcVersion,
      "io.grpc" % "grpc-netty-shaded" % grpcVersion,
      "io.grpc" % "grpc-protobuf" % grpcVersion,
      "io.grpc" % "grpc-stub" % grpcVersion,
      "io.grpc" % "grpc-core" % grpcVersion,
      "io.grpc" % "grpc-context" % grpcVersion
    )
  )

lazy val wf_ext = (project in file("skel-wf/wf-ext"))
  .dependsOn(skel_core,auth_ext)  
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,
    
    //appDockerConfig("wf-ext","io.syspulse.skel.wf.ext.App"),
    appDockerConfig("wf-ext","io.syspulse.skel.wf.ext.App",Seq("application-dev.conf")),

    libraryDependencies ++= libSkel ++ libHttp ++ libDB ++ libTest ++ libTemporal ++ Seq(
      libOsLib,
      libUpickleLib,
      libEmbeddedPostgres,
      libElastic4s,
      libElastic4sAkka,
    ),

    // Force gRPC version to match Temporal SDK requirements (mirrors wf_temporal)
    dependencyOverrides ++= Seq(
      "io.grpc" % "grpc-api" % grpcVersion,
      "io.grpc" % "grpc-netty-shaded" % grpcVersion,
      "io.grpc" % "grpc-protobuf" % grpcVersion,
      "io.grpc" % "grpc-stub" % grpcVersion,
      "io.grpc" % "grpc-core" % grpcVersion,
      "io.grpc" % "grpc-context" % grpcVersion
    )
  )

lazy val job_core = (project in file("skel-job/job-core"))
  .dependsOn(skel_core,auth_core,skel_cron)
  .disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
    sharedConfig,
  
    name := "job-core",

    libraryDependencies ++= libSkel ++ libTest ++ Seq(

    ),    
  )


lazy val skel_job = (project in file("skel-job"))
  .dependsOn(skel_core,job_core,notify_core)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig("skel-job","io.syspulse.skel.job.App"),

    libraryDependencies ++= libTest ++ Seq(
      libOsLib,
      libUpickleLib,
    )
  )

lazy val skel_odometer = (project in file("skel-odometer"))
  .dependsOn(skel_core,auth_core,skel_cron)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (

    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig("skel-odometer","io.syspulse.skel.odometer.App"),

    libraryDependencies ++= libSkel ++ libHttp ++ libDB ++ libTest ++ Seq( 
      libRedis
    ),    
  )

lazy val skel_plugin = (project in file("skel-plugin"))
  .dependsOn(skel_core,skel_dsl)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,
    
    appDockerConfig("skel-plugin","io.syspulse.skel.plugin.App"),

    libraryDependencies ++= libSkel ++ libHttp ++ libDB ++ libTest ++ Seq(
      libOsLib,
      libUpickleLib,
    )
  )

lazy val skel_plugin_1 = (project in file("skel-plugin/plugin-1"))
  .dependsOn(skel_plugin)
  .enablePlugins(JavaAppPackaging)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
    sharedConfig,
    sharedConfigAssembly,
    //sharedConfigPlugin,

    // this is required to inject Plugin Metadata
    // 'assembly' may not work, use 'sbt package'
    packageOptions += Package.ManifestAttributes(
      "Plugin-Title" -> "TestPlugin-1",
      "Plugin-Version" -> "1.0.0",
      "Plugin-Class" -> "io.syspulse.skel.plugin.TestPlugin_1"
    ),
    
    name := "plugin-1",
    version := "1.0.0",

    libraryDependencies ++= Seq(      
    )
  )

lazy val blockchain_core = (project in file("skel-blockchain/blockchain-core"))
  .dependsOn(skel_core)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      sharedConfigAssembly,      
      name := "blockchain-core",
      
      libraryDependencies ++= libTest ++ Seq(
        libRequests
      )
    )

lazy val blockchain_label = (project in file("skel-blockchain/blockchain-label"))
  .dependsOn(skel_core, skel_test % Test)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      sharedConfigAssembly,      
      name := "blockchain-label",
      
      libraryDependencies ++= libTest ++ Seq(
        // libRequests
      )
    )

lazy val blockchain_evm = (project in file("skel-blockchain/blockchain-evm"))
  .dependsOn(skel_core)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      sharedConfigAssembly,      
      name := "blockchain-evm",
      
      libraryDependencies ++= libTest
    )


lazy val blockchain_tron = (project in file("skel-blockchain/blockchain-tron"))
  .dependsOn(skel_core)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      sharedConfigAssembly,      
      name := "blockchain-tron",
      
      libraryDependencies ++= libTest
    )

lazy val blockchain_solana = (project in file("skel-blockchain/blockchain-solana"))
  .dependsOn(skel_core,blockchain_core)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      sharedConfigAssembly,      
      name := "blockchain-solana",
      
      libraryDependencies ++= libTest
    )

lazy val blockchain_rpc = (project in file("skel-blockchain/blockchain-rpc"))
  .dependsOn(skel_core,skel_crypto,blockchain_core)
  //.disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      sharedConfigAssemblyTeku,
      //sharedConfigAssembly,
      
      name := "blockchain-rpc",
      
      libraryDependencies ++=  libTest ++ libWeb3j

      // this is important option to support latest log4j2 
      //assembly / packageOptions += sbt.Package.ManifestAttributes("Multi-Release" -> "true")
    )

lazy val ai_core = (project in file("skel-ai/ai-core"))
  .dependsOn(skel_core)
  .disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (    
    sharedConfig,
    
    name := "ai-core",

    libraryDependencies ++= libTest ++ Seq(      
    ), 
  )

lazy val ai_agent = (project in file("skel-ai/ai-agent"))
  .dependsOn(skel_core, ai_core, skel_crypto, blockchain_core)
  .disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      name := "ai-agent",
      
      libraryDependencies ++= libAkka ++
        Seq(          
          libScalaLogging,
          libLogback,          
          libOsLib, 
          libRequests,
          libUpickleLib,
          
          //libCequenceOpenAiClient,
          libCequenceOpenAiStream,          

          libScalaTest % Test,
        ),

      // AI library dependency override (it forces to akka 2.7)
      dependencyOverrides += "com.typesafe.akka" %% "akka-http" % akkaHttpVersion
    )

lazy val skel_ai = (project in file("skel-ai"))
  .dependsOn(skel_core,auth_core,ai_core)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  // .enablePlugins(AshScriptPlugin)
  .settings (
    
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig("skel-ai","io.syspulse.skel.ai.App"),

    libraryDependencies ++= libSkel ++ libHttp ++ libTest ++ Seq(

    ),  
  )

lazy val skel_dns = (project in file("skel-dns"))
  .dependsOn(skel_core)
  .disablePlugins(sbtassembly.AssemblyPlugin)
    .settings (    
    sharedConfig,
    //sharedConfigAssembly,
    
    name := "skel-dns",
    //appDockerConfig("skel-dns","io.syspulse.skel.dns.App"),

    libraryDependencies ++= libSkel ++ libTest ++ Seq(
      libRequests,
      libApacheCommonsNet,
      libDnsJava
    ),  
  )

lazy val skel_tls = (project in file("skel-tls"))
  .dependsOn(skel_core)
  .disablePlugins(sbtassembly.AssemblyPlugin)  
  .settings (
      sharedConfig,
      name := "skel-tls",
      
      libraryDependencies ++= 
        Seq(
          libScalaLogging,
          libLogback,
          libUUID,
          libOsLib,
          libScalaTest % Test
        ),
    )

lazy val tools = (project in file("tools"))
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .settings (
      sharedConfig,
      sharedConfigAssembly,
      sharedConfigDocker,
      dockerBuildxSettings,

      appDockerConfig("skel-tools","io.syspulse.skel.tools.HttpServer"),
      //name := "skel-tools",

      libraryDependencies ++= libAkka ++ libHttp ++ Seq(
          libCask,           
          libOsLib,
          libUpickleLib
        ),
    )

lazy val ingest_coingecko = (project in file("skel-ingest/ingest-coingecko"))
  .dependsOn(skel_core,skel_ingest,blockchain_core)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  // .enablePlugins(AshScriptPlugin)
  .settings (
    
    sharedConfig,
    sharedConfigAssembly,
    
    appDockerConfig("ingest-coingecko","io.syspulse.skel.ingest.coingecko.App"),

    libraryDependencies ++= Seq(      
       libScalaTest % Test
    ),  
  )

lazy val skel_risk = (project in file("skel-risk"))
  .dependsOn(skel_core,blockchain_core)
  .disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (
      sharedConfig,
      name := "skel-risk",
      libraryDependencies ++= 
        
        libTest ++
        Seq(
          libUUID, 
          libUpickleLib,
        ),
    )

lazy val skel_script = (project in file("skel-script"))
  .dependsOn(skel_core,ai_core,skel_ai,eth_core,skel_dsl)
  .disablePlugins(sbtassembly.AssemblyPlugin)
  .settings (    
    sharedConfig,
    
    name := "skel-script",

    libraryDependencies ++= libTest ++ Seq(      
    ), 
  )

lazy val skel_dash = (project in file("skel-dash"))
  .dependsOn(skel_core,auth_ext,ingest_coingecko,db_guard)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig("skel-dash","io.syspulse.skel.dash.App",Seq("application-dev.conf")),

    libraryDependencies ++= Seq(
       libSlickHikari,
       libQuillAsyncPostgres,
       libEmbeddedPostgres,
      //  "com.github.jasync-sql" % "jasync-r2dbc-postgresql" % "2.2.4",
      //  "io.r2dbc" % "r2dbc-spi" % "1.1.0.RELEASE",

       libScalaTest % Test,
       libAkkaTestkit % Test,
       libAkkaTestkitType % Test,
    ),
  )

lazy val skel_explain = (project in file("skel-explain"))
  .dependsOn(skel_core,auth_ext,skel_script,db_guard)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig("skel-explain","io.syspulse.skel.explain.App",Seq("application-dev.conf")),

    libraryDependencies ++= Seq(
       libSlickHikari,
       libQuillAsyncPostgres,
       libEmbeddedPostgres,

       libScalaTest % Test,
       libAkkaTestkit % Test,
       libAkkaTestkitType % Test,
    ),
  )

lazy val ai_mcp = (project in file("skel-ai/ai-mcp"))
  .dependsOn(skel_core,auth_ext)
  .enablePlugins(JavaAppPackaging)
  .enablePlugins(DockerPlugin)
  .enablePlugins(AshScriptPlugin)
  .settings (
    sharedConfig,
    sharedConfigAssembly,
    sharedConfigDocker,
    dockerBuildxSettings,

    appDockerConfig("ai-mcp","io.syspulse.skel.ai.mcp.App",Seq("application-dev.conf")),
    appVersionConfig(),    

    libraryDependencies ++= Seq(
       
    ),
  )
