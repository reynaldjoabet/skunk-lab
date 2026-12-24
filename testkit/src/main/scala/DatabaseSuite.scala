package testkit

import scala.concurrent.duration.*

import cats.effect.IO

import munit.CatsEffectSuite
import org.typelevel.otel4s.metrics.{Meter, MeterProvider}
import org.typelevel.otel4s.trace.{Tracer, TracerProvider}
import skunk.TypingStrategy

/**
  * Base class for tests against PostgreSQL. Each test gets its own database through `database`.
  */
abstract class DatabaseSuite(typing: TypingStrategy) extends CatsEffectSuite {

  given Tracer[IO]         = Tracer.noop
  given TracerProvider[IO] = TracerProvider.noop
  given Meter[IO]          = Meter.noop
  given MeterProvider[IO]  = MeterProvider.noop

  override def munitIOTimeout: Duration = 2.minutes

  override def beforeAll(): Unit = TestDatabase.start.unsafeRunSync()

  val database = ResourceFunFixture(TestDatabase.fresh(typing))

}
