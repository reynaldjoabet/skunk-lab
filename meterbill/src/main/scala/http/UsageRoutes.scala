package meterbill.http

import cats.effect.*
import cats.syntax.all.*

import io.circe.generic.auto.*
import meterbill.domain.*
import meterbill.service.MeteringService
import org.http4s.*
import org.http4s.circe.CirceEntityDecoder.*
import org.http4s.circe.CirceEntityEncoder.*
import org.http4s.dsl.Http4sDsl

object UsageRoutes {

  private given CanEqual[Method, Method]     = CanEqual.derived
  private given CanEqual[Uri.Path, Uri.Path] = CanEqual.derived

  def routes[F[_]: Async](pool: Resource[F, skunk.Session[F]]): HttpRoutes[F] = {
    val dsl = new Http4sDsl[F] {}; import dsl.*
    HttpRoutes.of[F] {

      case req @ POST -> Root / "tenants" / UUIDVar(id) / "usage" =>
        ErrorHandler.handle(for {
          body     <- req.as[RecordUsageReq].flatMap(r => Validation.usage(r).liftTo[F])
          recorded <- pool.use(s => MeteringService.make(s).flatMap(_.record(id, body)))
          // 201 for a new event, 200 when a retry returned the stored one.
          resp <- if (recorded.created) Created(recorded.event) else Ok(recorded.event)
        } yield resp)

      case GET -> Root / "tenants" / UUIDVar(id) / "usage" / "summary" =>
        ErrorHandler.handle(
          pool.use(s => MeteringService.make(s).flatMap(_.summary(id))).flatMap(Ok(_))
        )

      case GET -> Root / "tenants" / UUIDVar(id) / "usage" / "recent" =>
        ErrorHandler.handle(
          pool.use(s => MeteringService.make(s).flatMap(_.recent(id, 50))).flatMap(Ok(_))
        )
    }
  }

}
