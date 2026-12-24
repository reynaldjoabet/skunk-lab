package idmgmt.repo

import cats.effect.*
import cats.syntax.all.*

import idmgmt.db.Codecs.*
import idmgmt.domain.*
import idmgmt.Instrumented
import org.typelevel.otel4s.metrics.Meter
import org.typelevel.otel4s.trace.Tracer
import org.typelevel.otel4s.Attribute
import skunk.*
import skunk.codec.all.*
import skunk.implicits.*

trait PersistedGrantRepo[F[_]] {

  def findByKey(key: String): F[Option[PersistedGrant]]
  def findBySubjectAndClient(subjectId: String, clientId: String): F[List[PersistedGrant]]
  def create(cmd: CreatePersistedGrant): F[PersistedGrant]

  /**
    * Uses up a one-time grant (an authorization code, a refresh token). Of several requests with
    * the same key only one gets the grant; the others get None, as for an expired or unknown key.
    */
  def consume(key: String): F[Option[PersistedGrant]]
  def deleteByKey(key: String): F[Unit]

  /**
    * Deletes every expired row and returns how many there were.
    */
  def deleteExpired: F[Long]

}

object PersistedGrantRepo {

  private val cols =
    "id, key, type, subject_id, session_id, client_id, description, creation_time, expiration, consumed_time, data"

  private object SQL {

    val findByKey: Query[String, PersistedGrant] =
      sql"SELECT #$cols FROM idmgmt.persisted_grants WHERE key = $text".query(persistedGrant)

    val findBySubjectAndClient: Query[String *: String *: EmptyTuple, PersistedGrant] =
      sql"SELECT #$cols FROM idmgmt.persisted_grants WHERE subject_id = $text AND client_id = $text ORDER BY id"
        .query(persistedGrant)

    val insert: Query[
      Option[String] *: String *: Option[String] *: Option[String] *: String *:
        Option[
          String
        ] *: java.time.OffsetDateTime *: Option[java.time.OffsetDateTime] *: String *: EmptyTuple,
      PersistedGrant
    ] =
      sql"""
        INSERT INTO idmgmt.persisted_grants (key, type, subject_id, session_id, client_id, description, creation_time, expiration, data)
        VALUES (${text.opt}, $text, ${text.opt}, ${text.opt}, $text, ${text.opt}, $timestamptz, ${timestamptz.opt}, $text)
        RETURNING #$cols
      """.query(persistedGrant)

    // Check and change in one statement: a read followed by a write would let two requests through.
    val consume: Query[String, PersistedGrant] =
      sql"""
        UPDATE idmgmt.persisted_grants SET consumed_time = now()
        WHERE key = $text AND consumed_time IS NULL AND (expiration IS NULL OR expiration > now())
        RETURNING #$cols
      """.query(persistedGrant)

    val deleteByKey: Command[String] =
      sql"DELETE FROM idmgmt.persisted_grants WHERE key = $text".command

    // At most one batch, so that a large backlog doesn't hold its locks for long. SKIP LOCKED lets
    // several servers clean up at the same time.
    val deleteExpired: Command[Void] =
      sql"""
        DELETE FROM idmgmt.persisted_grants WHERE id IN (
          SELECT id FROM idmgmt.persisted_grants
          WHERE expiration < now()
          ORDER BY expiration
          LIMIT #${ExpiredRows.BatchSize.toString}
          FOR UPDATE SKIP LOCKED
        )
      """.command

  }

  def fromSession[F[_]: Temporal: Tracer](s: Session[F])(using
      Meter[F]
  ): F[PersistedGrantRepo[F]] =
    for {
      m              <- Instrumented.makeMetrics[F]("repo.persisted_grant")
      pFindByKey     <- s.prepare(SQL.findByKey)
      pFindBySC      <- s.prepare(SQL.findBySubjectAndClient)
      pInsert        <- s.prepare(SQL.insert)
      pConsume       <- s.prepare(SQL.consume)
      pDeleteByKey   <- s.prepare(SQL.deleteByKey)
      pDeleteExpired <- s.prepare(SQL.deleteExpired)
    } yield new PersistedGrantRepo[F] {

      def findByKey(key: String): F[Option[PersistedGrant]] =
        Instrumented.trace("PersistedGrantRepo.findByKey", m)(
          pFindByKey.option(key)
        )

      def findBySubjectAndClient(subjectId: String, clientId: String): F[List[PersistedGrant]] =
        Instrumented.trace("PersistedGrantRepo.findBySubjectAndClient", m)(
          pFindBySC.stream((subjectId, clientId), 64).compile.toList
        )

      def create(cmd: CreatePersistedGrant): F[PersistedGrant] =
        Instrumented.trace("PersistedGrantRepo.create", m)(
          pInsert.unique(
            (
              cmd.key,
              cmd.grantType,
              cmd.subjectId,
              cmd.sessionId,
              cmd.clientId,
              cmd.description,
              cmd.creationTime,
              cmd.expiration,
              cmd.data
            )
          )
        )

      def consume(key: String): F[Option[PersistedGrant]] =
        Instrumented.trace("PersistedGrantRepo.consume", m)(
          pConsume.option(key)
        )

      def deleteByKey(key: String): F[Unit] =
        Instrumented.trace("PersistedGrantRepo.deleteByKey", m)(
          pDeleteByKey.execute(key).void
        )

      def deleteExpired: F[Long] =
        Instrumented.trace("PersistedGrantRepo.deleteExpired", m)(
          ExpiredRows.deleteAll(pDeleteExpired.execute(Void))
        )

    }

}
