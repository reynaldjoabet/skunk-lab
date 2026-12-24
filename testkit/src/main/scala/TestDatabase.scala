package testkit

import java.nio.file.{Files, Path}
import java.util.concurrent.atomic.AtomicInteger
import java.util.UUID

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

import cats.effect.{IO, Resource}

import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.{DockerImageName, MountableFile}
import org.typelevel.otel4s.metrics.MeterProvider
import org.typelevel.otel4s.trace.TracerProvider
import skunk.{SSL, Session, TypingStrategy}

/**
  * A database of its own for one test, with the service's migrations already applied.
  */
final class TestDatabase(name: String, typing: TypingStrategy) {

  private given TracerProvider[IO] = TracerProvider.noop
  private given MeterProvider[IO]  = MeterProvider.noop

  /**
    * One connection. Open several to test requests that compete with each other.
    */
  def session: Resource[IO, Session[IO]] =
    Session
      .Builder[IO]
      .withHost(TestDatabase.container.getHost)
      .withPort(TestDatabase.container.getMappedPort(5432))
      .withUserAndPassword(TestDatabase.container.getUsername, TestDatabase.container.getPassword)
      .withDatabase(name)
      .withSSL(SSL.None)
      .withTypingStrategy(typing)
      .withReadTimeout(60.seconds)
      .single

}

object TestDatabase {

  // The version production runs (deploy/hetzner.sh), pinned by digest. Update both together.
  private val Image =
    "postgres:19-alpine@sha256:6b82e2d3451fb17269ec8993e3aaad8e02f8d729c8c207a0a3cb83a3e938b6b8"

  private val Template = "migrated"

  private val copies = AtomicInteger(0)

  // Random password: Docker opens the port to the local network.
  private lazy val container: PostgreSQLContainer = {
    val started =
      PostgreSQLContainer(DockerImageName.parse(Image).asCompatibleSubstituteFor("postgres"))
        .withPassword(UUID.randomUUID().toString)
        .withCommand("postgres", "-c", "max_connections=300", "-c", "fsync=off")
    started.start()
    started
  }

  /**
    * Runs the service's own migration files with psql, as production does: some of them create
    * indexes CONCURRENTLY, which can't run in a transaction. Forbidding connections afterwards lets
    * the database be copied.
    */
  private lazy val template: String = {
    // sbt starts the test JVM in the service's own folder.
    val directory = Path.of("src/main/resources/migrations").toAbsolutePath
    val files     = Files
      .list(directory)
      .iterator
      .asScala
      .map(_.getFileName.toString)
      .filter(_.endsWith(".sql"))
      .toList
      .sorted
    require(files.nonEmpty, s"no migrations in $directory")

    psql("postgres", "-c", s"CREATE DATABASE $Template")
    files.foreach { file =>
      container.copyFileToContainer(
        MountableFile.forHostPath(directory.resolve(file)),
        s"/migrations/$file"
      )
      psql(Template, "-f", s"/migrations/$file")
    }
    psql("postgres", "-c", s"ALTER DATABASE $Template WITH ALLOW_CONNECTIONS false")
    Template
  }

  private def psql(database: String, arguments: String*): Unit = {
    val command =
      List("psql", "-qX", "-v", "ON_ERROR_STOP=1", "-U", container.getUsername, "-d", database)
    val result = container.execInContainer((command ++ arguments)*)
    if (result.getExitCode != 0)
      throw IllegalStateException(s"psql ${arguments.mkString(" ")}: ${result.getStderr}")
  }

  /**
    * Starts the container and runs the migrations, so that this doesn't count towards a test's
    * timeout.
    */
  val start: IO[Unit] = IO.blocking(template).void

  def fresh(typing: TypingStrategy): Resource[IO, TestDatabase] =
    Resource
      .make(IO.blocking {
        val name = s"test_${copies.incrementAndGet()}"
        psql("postgres", "-c", s"CREATE DATABASE $name TEMPLATE $template")
        name
      })(name => IO.blocking(psql("postgres", "-c", s"DROP DATABASE $name WITH (FORCE)")))
      .map(TestDatabase(_, typing))

}
