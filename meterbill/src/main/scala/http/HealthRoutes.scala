package meterbill.http

import scala.concurrent.duration.*

import cats.effect.*
import cats.effect.syntax.all.*
import cats.syntax.all.*

import io.circe.generic.auto.*
import org.http4s.*
import org.http4s.circe.CirceEntityEncoder.*
import org.http4s.dsl.Http4sDsl
import skunk.*
import skunk.codec.all.*
import skunk.implicits.*

object HealthRoutes {

  private given CanEqual[Method, Method]     = CanEqual.derived
  private given CanEqual[Uri.Path, Uri.Path] = CanEqual.derived

  case class HealthResp(status: String, db: String)

  private val ProbeTimeout = 3.seconds

  def routes[F[_]: Temporal](pool: Resource[F, Session[F]]): HttpRoutes[F] = {
    val dsl = new Http4sDsl[F] {}; import dsl.*
    HttpRoutes.of[F] { case GET -> Root / "health" =>
      pool
        .use(_.unique(sql"SELECT 1".query(int4)))
        // A probe must answer quickly even when the pool is exhausted or the
        // database hangs; report degraded instead of waiting it out.
        .timeout(ProbeTimeout)
        .attempt
        .flatMap {
          case Right(_) => Ok(HealthResp("ok", "connected"))
          case Left(_)  => ServiceUnavailable(HealthResp("degraded", "disconnected"))
        }
    }
  }

}
