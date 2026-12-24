package idmgmt.service

import cats.effect.*
import cats.syntax.all.*

import idmgmt.domain.*
import idmgmt.repo.*
import idmgmt.Instrumented
import org.typelevel.otel4s.metrics.Meter
import org.typelevel.otel4s.trace.Tracer
import skunk.Session

trait GrantService[F[_]] {

  def findGrant(key: String): F[Option[PersistedGrant]]
  def storeGrant(cmd: CreatePersistedGrant): F[PersistedGrant]

  /**
    * Uses up a one-time grant. None if it was used before, has expired or doesn't exist.
    */
  def consumeGrant(key: String): F[Option[PersistedGrant]]
  def revokeGrant(key: String): F[Unit]
  def cleanupExpiredGrants: F[Long]
  def storeDeviceCode(cmd: CreateDeviceCode): F[DeviceCode]
  def lookupDeviceCode(deviceCode: String): F[Option[DeviceCode]]
  def cleanupExpiredDeviceCodes: F[Long]

}

object GrantService {

  def fromSession[F[_]: Temporal: Tracer](s: Session[F])(using
      Meter[F]
  ): F[GrantService[F]] =
    for {
      met    <- Instrumented.makeMetrics[F]("service.grant")
      grants <- PersistedGrantRepo.fromSession(s)
      codes  <- DeviceCodeRepo.fromSession(s)
    } yield new GrantService[F] {

      def findGrant(key: String): F[Option[PersistedGrant]] =
        Instrumented.trace("GrantService.findGrant", met)(
          grants.findByKey(key)
        )

      def storeGrant(cmd: CreatePersistedGrant): F[PersistedGrant] =
        Instrumented.trace("GrantService.storeGrant", met)(
          grants.create(cmd)
        )

      def consumeGrant(key: String): F[Option[PersistedGrant]] =
        Instrumented.trace("GrantService.consumeGrant", met)(
          grants.consume(key)
        )

      def revokeGrant(key: String): F[Unit] =
        Instrumented.trace("GrantService.revokeGrant", met)(
          grants.deleteByKey(key)
        )

      def cleanupExpiredGrants: F[Long] =
        Instrumented.trace("GrantService.cleanupExpiredGrants", met)(
          grants.deleteExpired
        )

      def storeDeviceCode(cmd: CreateDeviceCode): F[DeviceCode] =
        Instrumented.trace("GrantService.storeDeviceCode", met)(
          codes.create(cmd)
        )

      def lookupDeviceCode(deviceCode: String): F[Option[DeviceCode]] =
        Instrumented.trace("GrantService.lookupDeviceCode", met)(
          codes.findByDeviceCode(deviceCode)
        )

      def cleanupExpiredDeviceCodes: F[Long] =
        Instrumented.trace("GrantService.cleanupExpiredDeviceCodes", met)(
          codes.deleteExpired
        )

    }

}
