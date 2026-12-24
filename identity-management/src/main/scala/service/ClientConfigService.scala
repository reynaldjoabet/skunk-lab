package idmgmt.service

import cats.effect.*
import cats.syntax.all.*

import idmgmt.domain.*
import idmgmt.repo.*
import idmgmt.Instrumented
import org.typelevel.otel4s.metrics.Meter
import org.typelevel.otel4s.trace.Tracer
import org.typelevel.otel4s.Attribute
import skunk.Session

trait ClientConfigService[F[_]] {

  def getClient(clientId: String): F[Option[Client]]

  def registerClient(
      cmd: CreateClient,
      scopes: List[String],
      grantTypes: List[String],
      redirectUris: List[String]
  ): F[Client]

  def deleteClient(id: Int): F[Unit]
  def setClientEnabled(id: Int, enabled: Boolean): F[Unit]

}

object ClientConfigService {

  def fromSession[F[_]: Temporal: Tracer](s: Session[F])(using
      Meter[F]
  ): F[ClientConfigService[F]] =
    for {
      met     <- Instrumented.makeMetrics[F]("service.client_config")
      clients <- ClientRepo.fromSession(s)
    } yield new ClientConfigService[F] {

      def getClient(clientId: String): F[Option[Client]] =
        Instrumented.trace("ClientConfigService.getClient", met)(
          clients.findByClientId(clientId)
        )

      def registerClient(
          cmd: CreateClient,
          scopes: List[String],
          grantTypes: List[String],
          redirectUris: List[String]
      ): F[Client] =
        Instrumented.trace("ClientConfigService.registerClient", met) {
          // All or nothing: a client without its redirect URIs or grant types must not stay behind.
          s.transaction.surround(
            for {
              c <- clients.create(cmd)
              _ <- clients.addScopes(c.id, scopes)
              _ <- clients.addGrantTypes(c.id, grantTypes)
              _ <- clients.addRedirectUris(c.id, redirectUris)
            } yield c
          )
        }

      def deleteClient(id: Int): F[Unit] =
        Instrumented.trace(
          "ClientConfigService.deleteClient",
          met,
          Attribute("client.db_id", id.toLong)
        )(
          clients.delete(id)
        )

      def setClientEnabled(id: Int, enabled: Boolean): F[Unit] =
        Instrumented.trace(
          "ClientConfigService.setClientEnabled",
          met,
          Attribute("client.db_id", id.toLong)
        )(
          clients.setEnabled(id, enabled)
        )

    }

}
