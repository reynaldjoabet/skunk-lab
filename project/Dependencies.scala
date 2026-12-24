import sbt.*

object Dependencies {

  private object Version {

    val http4s     = "0.23.39"
    val circe      = "0.14.17"
    val skunk      = "2.0.0-RC3"
    val otel4s     = "1.3.0"
    val otelJava   = "1.69.1" // OpenTelemetry Java SDK runtime exporters
    val tapir      = "1.14.5"
    val iron       = "3.4.1"
    val pureconfig = "0.17.12"
    val jsoniter   = "2.45.0"
    val logback    = "1.6.10"
    val munit      = "1.3.7"

    val munitCatsEffect = "2.2.1"
    val testcontainers  = "2.0.5"

  }

  // ─── Helpers ─────────────────────────────────────────────────────────
  private def http4s(a: String) =
    "org.http4s" %% s"http4s-$a" % Version.http4s

  private def circe(a: String) =
    "io.circe" %% s"circe-$a" % Version.circe

  private def tapir(a: String) =
    "com.softwaremill.sttp.tapir" %% s"tapir-$a" % Version.tapir

  // ─── DB ──────────────────────────────────────────────────────────────
  lazy val skunkCore  = "org.tpolecat" %% "skunk-core"  % Version.skunk
  lazy val skunkCirce = "org.tpolecat" %% "skunk-circe" % Version.skunk

  // ─── HTTP ────────────────────────────────────────────────────────────
  lazy val http4sEmberServer = http4s("ember-server")
  lazy val http4sDsl         = http4s("dsl")
  lazy val http4sCirce       = http4s("circe")

  // ─── JSON ────────────────────────────────────────────────────────────
  lazy val circeGeneric = circe("generic")
  lazy val circeParser  = circe("parser")

  // ─── Observability ───────────────────────────────────────────────────
  lazy val otelJava = "org.typelevel" %% "otel4s-oteljava" % Version.otel4s

  lazy val otelExporterOtlp =
    "io.opentelemetry" % "opentelemetry-exporter-otlp" % Version.otelJava % Runtime

  // ─── Tapir ───────────────────────────────────────────────────────────
  lazy val tapirCore   = tapir("core")
  lazy val tapirServer = tapir("server")

  // ─── Refined types ───────────────────────────────────────────────────
  private def iron(a: String) =
    "io.github.iltotore" %% s"iron-$a" % Version.iron

  lazy val iron           = "io.github.iltotore" %% "iron" % Version.iron
  lazy val ironSkunk      = iron("skunk")
  lazy val ironPureconfig = iron("pureconfig")
  lazy val ironJsoniter   = iron("jsoniter")
  lazy val ironScalacheck = iron("scalacheck")

  // ─── Config ──────────────────────────────────────────────────────────
  lazy val pureconfig =
    "com.github.pureconfig" %% "pureconfig-core" % Version.pureconfig

  lazy val pureconfigGeneric =
    "com.github.pureconfig" %% "pureconfig-generic-scala3" % Version.pureconfig

  // ─── Logging ────────────────────────────────────────────────────────
  // SLF4J backend: without it, slf4j-api falls back to a no-op logger and
  // every log line (ours, http4s, skunk) is silently dropped.
  lazy val logback = "ch.qos.logback" % "logback-classic" % Version.logback % Runtime

  // ─── Testing ────────────────────────────────────────────────────────
  lazy val munit = "org.scalameta" %% "munit" % Version.munit % Test

  // Used by the testkit module in its main scope; the services see it only in Test.
  lazy val munitCatsEffect = "org.typelevel" %% "munit-cats-effect" % Version.munitCatsEffect

  lazy val testcontainersPostgres =
    "org.testcontainers" % "testcontainers-postgresql" % Version.testcontainers

  // ─── JSON (jsoniter-scala) ───────────────────────────────────────────
  lazy val jsoniterCore =
    "com.github.plokhotnyuk.jsoniter-scala" %% "jsoniter-scala-core" % Version.jsoniter

  lazy val jsoniterMacros =
    "com.github.plokhotnyuk.jsoniter-scala" %% "jsoniter-scala-macros" % Version.jsoniter % Provided

}
