import sbt._

object Dependencies {

    // lazy val scala = "2.13.13"
    // lazy val scala = "2.13.15"
    lazy val scala = "2.13.16"
    //lazy val scala = "2.13.18"

    // Versions
    lazy val versionScalaLogging = "3.9.2"
    lazy val akkaVersion    = "2.6.20"
    lazy val alpakkaVersion = "3.0.4"  
    lazy val akkaHttpVersion = "10.2.9" //"10.2.4"
    lazy val akkaKafkaVersion = "2.0.3"
    lazy val kafkaAvroSerVersion = "5.4.11"
    
    // 3.12.0 - Postgres JAsync does not support Postgres 14 
    lazy val quillVersion = "3.19.0" //"4.8.0" //"3.12.0" //"3.5.2" //"3.6.0"

    lazy val redisVersion = "2.4.3"

    lazy val influxDBVersion = "3.2.0"
    lazy val slickVersion = "3.3.3"
    
    lazy val sparkVersion = "3.2.2" //"3.2.0"
    lazy val hadoopAWSVersion = "3.2.2"
    lazy val hadoopVersion = "3.2.2"
    lazy val parq4sVersion = "2.10.0"

    lazy val janinoVersion = "3.0.16" //"3.1.6" //"3.0.16"
    lazy val elastic4sVersion = "7.17.3"

    lazy val web3jVersion = "4.9.2"
    //lazy val web3jVersion = "4.13.0" // requires JDK 17 !
    
    lazy val nashornVersion = "15.6"
    // GraalJS for JavaScript execution (replaces Nashorn)
    //lazy val graalJsVersion = "23.0.0" // (for non-polyglot)
    lazy val graalJsVersion = "24.1.0" // (for non-polyglot)
    lazy val graalPolyglotVersion = "24.1.0"

    lazy val temporalVersion = "1.32.1"
    lazy val grpcVersion = "1.58.1"  // Must match Temporal SDK version

    lazy val appNameHttp = "skel-http"
    lazy val appBootClassHttp = "io.syspulse.skel.service.App"
    
    lazy val appNameOtp = "skel-otp"
    lazy val appBootClassOtp = "io.syspulse.skel.otp.App"

    lazy val appNameAuth = "skel-auth"
    lazy val appBootClassAuth = "io.syspulse.skel.auth.App"
    lazy val appNameUser = "skel-user"
    lazy val appBootClassUser = "io.syspulse.skel.user.App"
    lazy val appNameKafka = "skel-kafka"
    lazy val appBootClassKafka = "io.syspulse.skel.kafka.App"

    lazy val appNameIngest = "skel-ingest"
    // lazy val appBootClassTelemetry = "io.syspulse.ekm.App"

    lazy val appNameScrap = "skel-scrap"
    lazy val appBootClassScrap = "io.syspulse.skel.scrap.demo.App"

    lazy val appNameCron = "skel-cron"
    lazy val appBootClassCron = "io.syspulse.skel.cron.App"
    
    lazy val appNameDynamo = "skel-dynamo"
    lazy val appBootClassDynamo = "io.syspulse.skel.ingest.dynamo.App"

    lazy val appNameElastic = "skel-elastic"
    lazy val appBootClassElastic = "io.syspulse.skel.ingest.elastic.App"

    lazy val skelVersion = "0.20.0"
    // same version inside skel (used for its own Apps)
    lazy val appVersion = skelVersion
    
    lazy val jarPrefix = "server-"
    
    lazy val appDockerRoot = "/app"

    // Akka Libraries
    val libAkkaActor =      "com.typesafe.akka"           %% "akka-actor"           % akkaVersion
    val libAkkaActorTyped = "com.typesafe.akka"           %% "akka-actor-typed"     % akkaVersion
    val libAkkaCluster =    "com.typesafe.akka"           %% "akka-cluster"         % akkaVersion
    val libAkkaHttp =       "com.typesafe.akka"           %% "akka-http"            % akkaHttpVersion
    val libAkkaHttpSpray =  "com.typesafe.akka"           %% "akka-http-spray-json" % akkaHttpVersion
    val libAkkaStream =     "com.typesafe.akka"           %% "akka-stream"          % akkaVersion
    val libAkkaRemote =     "com.typesafe.akka"           %% "akka-remote"          % akkaVersion

    val libAkkaPersistence ="com.typesafe.akka"           %% "akka-persistence-typed"         % akkaVersion
    val libAkkaPersistenceTest ="com.typesafe.akka"       %% "akka-persistence-testkit"       % akkaVersion % Test

    val libAkkaSerJackon =  "com.typesafe.akka"           %% "akka-serialization-jackson"     % akkaVersion
    //val libAkkaSerProtobuf ="com.typesafe.akka"           %% "akka-serialization-protobuf"    % akkaVersion

    val libAlpakkaInfluxDB ="com.lightbend.akka"          %% "akka-stream-alpakka-influxdb"       % alpakkaVersion
    val libAlpakkaCassandra="com.lightbend.akka"          %% "akka-stream-alpakka-cassandra"      % alpakkaVersion //"2.0.2"
    val libAlpakkaDynamo=   "com.lightbend.akka"          %% "akka-stream-alpakka-dynamodb"       % alpakkaVersion
    val libAlpakkaElastic=  "com.lightbend.akka"          %% "akka-stream-alpakka-elasticsearch"  % alpakkaVersion
    val libAlpakkaMQTT=     "com.lightbend.akka"          %% "akka-stream-alpakka-mqtt-streaming" % alpakkaVersion
    val libAlpakkaFile=     "com.lightbend.akka"          %% "akka-stream-alpakka-file"           % alpakkaVersion
    val libAlpakkaSlick=    "com.lightbend.akka"          %% "akka-stream-alpakka-slick"          % alpakkaVersion

    val libAkkaProtobuf =   "com.typesafe.akka"               %% "akka-protobuf"        % akkaVersion
    val libAkkaKafka=       "com.typesafe.akka"               %% "akka-stream-kafka"    % akkaKafkaVersion

    val libAkkaHttpCors =   "ch.megard"                       %% "akka-http-cors"       % "1.1.3"

    // Nashorn Legacy Support
    val libNashorn =        "org.openjdk.nashorn"             % "nashorn-core"          % nashornVersion

    // GraalJS libraries
    // val libGraalJS =         "org.graalvm.js"                 % "js"                   % graalJsVersion
    val libGraalJSScriptEngine = "org.graalvm.js"             % "js-scriptengine"          % graalJsVersion
    val libGraalPolyglot =      "org.graalvm.polyglot"       % "polyglot"                 % graalPolyglotVersion
    val libGraalPolyglotJS =   "org.graalvm.polyglot"       % "js"                       % graalPolyglotVersion

    val libScalaLogging =   "com.typesafe.scala-logging"      %% "scala-logging"        % "3.9.2"
    val libLogback =        "ch.qos.logback"                  % "logback-classic"      % "1.3.5" //"1.2.8"
    val libJanino =         "org.codehaus.janino"             % "janino"               % janinoVersion    

    // I need this rubbish slf4j to deal with old jboss dependecny which generates exception in loading logback.xml
    //val libSlf4jApi =       "org.slf4j"                   %  "slf4j-api"            % "1.8.0-beta4"
    // Supports only old XML Config file format
    // val libSlf4jApi =       "org.slf4j"                       % "slf4j-api"            % "1.7.26"
    val libSlf4jApi =       "org.slf4j"                       % "slf4j-api"            % "2.0.5"
    // Needed for teku
    val libLog4j2Api =      "org.apache.logging.log4j"        % "log4j-api" % "2.17.2"
    val libLog4j2Core =     "org.apache.logging.log4j"        % "log4j-core" % "2.17.2"

    val libQuill =          "io.getquill"                     %% "quill-jdbc"             % quillVersion
    // val libQuillAsyncPostgres =  "io.getquill"                %% "quill-async-postgres"   % quillVersion
    // val libQuillAsyncMySQL =     "io.getquill"                %% "quill-async-mysql"      % quillVersion
    val libQuillAsyncPostgres =  "io.getquill"                %% "quill-jasync-postgres"   % quillVersion
    val libQuillAsyncMySQL =     "io.getquill"                %% "quill-jasync-mysql"      % quillVersion
    
    val libMySQL =          "mysql"                           % "mysql-connector-java"    % "8.0.22"
    val libPostgres =       "org.postgresql"                  % "postgresql"              % "42.3.5"
    val libInfluxDB =       "com.influxdb"                    %% "influxdb-client-scala"  % influxDBVersion
    val libRedis =          "com.github.scredis"              %% "scredis"                % redisVersion

    val libTypesafeConfig = "com.typesafe"                    % "config"                  % "1.4.1"
      
    //val libWsRs =           "javax.ws.rs"                     % "javax.ws.rs-api"       % "2.1.1"
    val libWsRsJakarta =    "jakarta.ws.rs"                   % "jakarta.ws.rs-api"     % "3.1.0" //"3.0.0"
    val libSwaggerAkkaHttp ="com.github.swagger-akka-http"    %% "swagger-akka-http"    % "2.7.0" //"2.10.0"
    //val libSwaggerAkkaHttpUi ="com.github.swagger-akka-http"    %% "swagger-akka-http-with-ui" % "2.6.0"
    //val libSwaggerAnn =     "io.swagger.core.v3"              % "swagger-annotations"   % "2.2.0"
    //val libSwaggerAnnJakarta = "io.swagger.core.v3"              % "swagger-annotations-jakarta"   % "2.2.0"
    
    val libMetrics =        "nl.grons"                        %% "metrics4-scala"       % "4.1.14"
    //val libAkkaHttpMetrics ="fr.davit"                      %% "akka-http-metrics-dropwizard" % "1.6.0"
    val libAkkaHttpMetrics ="fr.davit"                        %% "akka-http-metrics-prometheus" % "1.6.0"

      // "org.backuity.clist" %% "clist-core"               % "3.5.1",
      // "org.backuity.clist" %% "clist-macros"             % "3.5.1" % "provided",
    val libScopt =          "com.github.scopt"                %% "scopt"                % "4.0.0"

    val libUUID =           "io.jvm.uuid"                     %% "scala-uuid"           % "0.3.1"

    val libKafkaAvroSer =   "io.confluent"                    % "kafka-avro-serializer" % kafkaAvroSerVersion

    val libEmbeddedPostgres = "io.zonky.test" % "embedded-postgres" % "2.0.7" % Test

    val libScalaTest =      "org.scalatest"                   %% "scalatest"            % "3.2.17" //"3.1.2"// % Test
    //val libSpecs2core =     "org.specs2"                    %% "specs2-core"          % "2.4.17"
    val libAkkaTestkit =    "com.typesafe.akka"               %% "akka-http-testkit"        % akkaHttpVersion// % Test
    val libAkkaTestkitType ="com.typesafe.akka"               %% "akka-actor-testkit-typed" % akkaVersion// % Test
    
    val libJline =          "org.jline"                       % "jline"                 % "3.14.1"
    //val libJson4s =         "org.json4s"                    %%  "json4s-native"        % "3.6.7"
    val libOsLib =          "com.lihaoyi"                     %% "os-lib"               % "0.8.0" //"0.7.7"
    val libUpickleLib =     "com.lihaoyi"                     %% "upickle"              % "1.4.1"
    //val libUjsonLib =       "com.lihaoyi"                   %% "ujson"                % "1.4.1"
    val libScalaTags =      "com.lihaoyi"                     %% "scalatags"            % "0.9.4"
    val libCask =           "com.lihaoyi"                     %% "cask"                 % "0.7.11" // "0.7.8"
    val libRequests =       "com.lihaoyi"                     %% "requests"             % "0.6.9"
    val libFastParse =      "com.lihaoyi"                     %% "fastparse"            % "2.3.9"

    // lightweight, no deps
    val libCsv =              "com.github.tototoshi"            %% "scala-csv"            % "1.3.7"
    // seems to be only 1 dependency. Can generate CSV from Case classes ?. Only 2.12
    //val libCsvProductCollections =     "com.github.marklister"           %% "product-collections"  % "1.4.5" 
    val libFaker =            "com.github.javafaker"            % "javafaker"             % "1.0.2"

    val libPrometheusClient =   "io.prometheus"               % "simpleclient"              % "0.10.0"
    val libPrometheusHttp =     "io.prometheus"               % "simpleclient_httpserver"   % "0.10.0"
    val libPrometheusHotspot =  "io.prometheus"               % "simpleclient_hotspot"   % "0.10.0"
    //val libPrometheusPushGw = "io.prometheus"               % "simpleclient_pushgateway"   % "0.10.0"
    
    // This is modified version for Scala2.13 (https://github.com/syspulse/kuro-otp)
    val libKuroOtp =          "com.ejisan"                      %% "kuro-otp"           % "0.0.4-SNAPSHOT"
    val libQR =               "net.glxn"                        % "qrgen"               % "1.4"

    // val libWeb3jCrypto =    "org.web3j"                     % "crypto"              % "4.8.7" exclude("org.bouncycastle", "bcprov-jdk15on")
    // val libWeb3jCore =      "org.web3j"                     % "core"                % "4.8.7" exclude("org.bouncycastle", "bcprov-jdk15on")
    val libWeb3jCrypto =      "org.web3j"                       % "crypto"              % web3jVersion excludeAll(
      ExclusionRule("org.bouncycastle", "bcprov-jdk15on")      
    )
    val libWeb3jCore =        "org.web3j"                       % "core"                % web3jVersion excludeAll(
      ExclusionRule("org.bouncycastle", "bcprov-jdk15on")      
    )
    // Refactored: https://github.com/syspulse/eth-abi
    val libEthAbi =           "com.github.lbqds"                %% "ethabi"             % "0.5.1" 
    
    //val libOssLabzEvmAbi =    "net.osslabz"                     % "evm-abi-decoder"     % "0.1.0" exclude("org.bouncycastle", "bcprov-jdk15on")
    val libOssLabzEvmAbi =    "net.osslabz"                     % "evm-abi-decoder"     % "0.1.2.13" excludeAll(
      ExclusionRule("org.bouncycastle", "bcprov-jdk15on"),
      ExclusionRule("com.fasterxml.jackson.core"),
    )
    
    //web3j depends on "1.65"
    val libBouncyCastle =     "org.bouncycastle"                % "bcprov-jdk15on"      % "1.70" //"1.69" 
    
    val libScodecBits =       "org.scodec"                      %% "scodec-bits"        % "1.1.30" //"1.1.12" 
    val libHKDF =             "at.favre.lib"                    % "hkdf"                % "1.1.0"
    val libBLS =              "tech.pegasys.teku.internal"      % "bls"                 % "23.3.1" //"21.9.2"
    val libBLSKeystore =      "tech.pegasys.signers.internal"   % "bls-keystore"        % "2.2.1"  //"1.0.21"

    val libScalaScraper =     "net.ruippeixotog"                %% "scala-scraper"      % "2.2.1"

    val libQuartz =           "org.quartz-scheduler"            % "quartz"              % "2.3.2" exclude("com.zaxxer", "HikariCP-java7")

    val libTwitter4s =        "com.danielasfregola"             %% "twitter4s"          % "8.0" // deprecated !
    
    val libSeleniumJava =     "org.seleniumhq.selenium"         % "selenium-java"             % "4.0.0-rc-3"
    val libSeleniumFirefox =  "org.seleniumhq.selenium"         % "selenium-firefox-driver"   % "4.0.0-rc-3"

    val libJwtCore =          "com.pauldijou"                   %% "jwt-core"           % "4.2.0"
    val libJoseJwt =          "com.nimbusds"                    % "nimbus-jose-jwt"     % "4.21"

    val libAvro4s =           "com.sksamuel.avro4s"             %% "avro4s-core"        % "4.0.12"

    val libSSSS =             "com.gladow"                      %% "scalassss"          % "0.2.0-SNAPSHOT"

    // val libSparkCore =        "org.apache.spark"               %% "spark-core"         % sparkVersion
    // val libSparkSQL =         "org.apache.spark"               %% "spark-sql"          % sparkVersion
    
    val libHadoopAWS =        "org.apache.hadoop"              % "hadoop-aws"          % hadoopAWSVersion
    val libAWSJavaSDK =       "com.amazonaws"                  % "aws-java-sdk-bundle" % "1.11.874" //"1.12.247"
    val libAWSJavaSNS =       "com.amazonaws"                  % "aws-java-sdk-sns"    % "1.11.879"
    val libAWSJavaKMS =       "com.amazonaws"                  % "aws-java-sdk-kms"    % "1.11.879"

    val libJaninoCompiler =   "org.codehaus.janino"            %  "commons-compiler"   % janinoVersion

    val libFlyingSaucer =     "org.xhtmlrenderer"              %  "flying-saucer-pdf-itext5"   % "9.1.22"
    val libThymeleaf =        "org.thymeleaf"                  % "thymeleaf"                   % "3.0.11.RELEASE"
    val libNekoHtml =         "net.sourceforge.nekohtml"       % "nekohtml"                    % "1.9.21"
    val libJSoup =            "org.jsoup"                      % "jsoup"                       % "1.15.1"
    val libLaikaCore =        "org.planet42"                   %% "laika-core"                 % "0.18.2"
    val libLaikaIo =          "org.planet42"                   %% "laika-io"                   % "0.18.2"
    //val libLaikaPdf =        "org.planet42"                 %% "laika-pdf"                  % "0.18.2"
    
    val libCasbin =           "org.casbin"                     % "jcasbin"                     % "1.7.1"

    val libAkkaPersistJDBC =  "com.lightbend.akka" %% "akka-persistence-jdbc" % "5.0.4"
    //val libAkkaPersistQuery = "com.typesafe.akka" %% "akka-persistence-query" % akkaVersion
    val libSlick =            "com.typesafe.slick" %% "slick" % slickVersion
    val libSlickHikari =      "com.typesafe.slick" %% "slick-hikaricp" % slickVersion
    val libH2 =               "com.h2database" % "h2" % "1.4.200"                     //% Test
    val libLevelDB =          "org.fusesource.leveldbjni" % "leveldbjni-all" % "1.8"  % Test
    
    val libElastic4s =        "com.sksamuel.elastic4s" %% "elastic4s-client-esjava" % elastic4sVersion
    val libElastic4sAkka =    "com.sksamuel.elastic4s" %% "elastic4s-client-akka" % elastic4sVersion
    val libElastic4sTest =    "com.sksamuel.elastic4s" %% "elastic4s-testkit" % elastic4sVersion % "test"

    val libCourier =          "com.github.daddykotex"         %% "courier"                    % "3.2.0"

    val libAkkaQuartz =       "com.enragedginger"             %% "akka-quartz-scheduler"      % "1.9.3-akka-2.6.x"

    val libDirWatcher =       "io.methvin"                    % "directory-watcher"               % "0.18.0"
    val libDirWatcherScala =  "io.methvin"                    %% "directory-watcher-better-files" % "0.18.0"

    val libParq =             "com.github.mjakubowski84"      %% "parquet4s-core"                 % parq4sVersion
    val libParqAkka =         "com.github.mjakubowski84"      %% "parquet4s-akka"                 % parq4sVersion
    val libHadoop =           "org.apache.hadoop"             % "hadoop-client"                   % hadoopVersion
    val libHadoopLZO =        "hadoop-lzo"                    % "hadoop-lzo"                      % "0.4.15"
    val libSparkCore =        "org.apache.spark"              %% "spark-core"                     % sparkVersion
    val libSparkSQL =         "org.apache.spark"              %% "spark-sql"                      % sparkVersion

    val libApacheCommonsNet = "commons-net"                   % "commons-net"                      % "3.11.1"
    val libDnsJava =          "dnsjava"                       % "dnsjava"                         % "3.6.1"

    val libScalapbRuntime =   "com.thesamet.scalapb"          %% "scalapb-runtime"                % "0.11.11"
    val libScalapbJson4s =    "com.thesamet.scalapb"          %% "scalapb-json4s"                 % "0.11.11"
    val libProtobufJava =     "com.google.protobuf"           % "protobuf-java"                   % "3.19.2"
    val libProtobufProtoc =   "com.google.protobuf"           % "protoc"                          % "3.19.2"

    val libCequenceOpenAiClient = "io.cequence"               %% "openai-scala-client"            %  "1.2.0" //"1.1.1"
    val libCequenceOpenAiStream = "io.cequence"               %% "openai-scala-client-stream"     %  "1.2.0" //"1.1.1"

    // TDLight Java - TDLib-based MTProto user API implementation
    val libTdLightJava =     "it.tdlight" % "tdlight-java" % "3.4.4+td.1.8.52"
    // Native libraries for Linux amd64 with OpenSSL 3.x (version managed by tdlight-java POM)
    val libTdLightNatives =  "it.tdlight" % "tdlight-natives" % "4.0.558" classifier "linux_amd64_gnu_ssl3"

    val libTemporalJavaSDK = "io.temporal" % "temporal-sdk" % temporalVersion

    // Jackson dependencies for Temporal (Scala support)
    val libJacksonScala =   "com.fasterxml.jackson.module" %% "jackson-module-scala" % "2.15.4"
    val libJacksonCore =    "com.fasterxml.jackson.core"    % "jackson-databind"     % "2.15.4"

    // gRPC dependencies - must match Temporal SDK requirements
    val libGrpcApi =        "io.grpc" % "grpc-api"           % grpcVersion
    val libGrpcNettyShaded ="io.grpc" % "grpc-netty-shaded"  % grpcVersion
    val libGrpcProtobuf =   "io.grpc" % "grpc-protobuf"      % grpcVersion
    val libGrpcStub =       "io.grpc" % "grpc-stub"          % grpcVersion

    // ---------------------------------------------------------------------------------------------------------------------
    
    // ---------------------------------------------------------------------------------------------------------------------

    // Projects
    val libAkka = Seq(libAkkaActor,libAkkaActorTyped,libAkkaStream)
    val libAlpakka = Seq(libAlpakkaInfluxDB)
    val libPrometheus = Seq(libPrometheusClient,libPrometheusHttp,libPrometheusHotspot)
    val libHttp = Seq(libAkkaHttp,libAkkaHttpSpray,libAkkaHttpMetrics,libAkkaHttpCors,libWsRsJakarta,libSwaggerAkkaHttp) ++ libPrometheus
    val libCommon = Seq(libScalaLogging, libSlf4jApi, libLogback, libJanino, libTypesafeConfig )
    
    val libTest = Seq(libOsLib, libScalaTest % Test,libAkkaTestkit % Test,libAkkaTestkitType % Test)
    val libTestLib = Seq(libScalaTest,libAkkaTestkit,libAkkaTestkitType)

    val libSkel = Seq(libMetrics,libScopt,libUUID)
    //val libSkel = Seq(libWsRs, libWsRsJakarta,libSwaggerAkkaHttp,libMetrics,libScopt,libUUID)

    val libDB = Seq(libQuill,libQuillAsyncPostgres, libQuillAsyncMySQL, libMySQL, libPostgres)

    val libLihaoyi = Seq(libOsLib,libUpickleLib)

    val libWeb3j = Seq(libBouncyCastle,libWeb3jCore,libWeb3jCrypto)

    val libJwt = Seq(libJwtCore,libJoseJwt)

    val libSpark = Seq(libSparkCore,libSparkSQL,libJanino,libJaninoCompiler)
    val libSparkAWS = libSpark ++ Seq(libHadoopAWS,libAWSJavaSDK)

    val libPdfGen = Seq(libFlyingSaucer,libThymeleaf,libNekoHtml,libJSoup)

    val libTelegram = Seq(libTdLightJava,libTdLightNatives)

    val libTemporal = Seq(libTemporalJavaSDK,libJacksonScala,libJacksonCore,libGrpcApi,libGrpcNettyShaded,libGrpcProtobuf,libGrpcStub)
  }
  
