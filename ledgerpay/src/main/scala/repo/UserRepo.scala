package ledgerpay.repo

import java.util.UUID

import cats.effect.*
import cats.syntax.all.*

import ledgerpay.db.Codecs.*
import ledgerpay.domain.*
import skunk.*
import skunk.codec.all.*
import skunk.implicits.*

trait UserRepo[F[_]] {

  def create(cmd: CreateUser): F[User]
  def findById(id: UUID): F[Option[User]]
  def findByEmail(email: String): F[Option[User]]

  /**
    * False if there is no such user.
    */
  def updateKycLevel(id: UUID, level: KycLevel): F[Boolean]

}

object UserRepo {

  private object SQL {

    val insert: Query[String *: String *: EmptyTuple, User] =
      sql"""
        INSERT INTO users (email, full_name)
        VALUES ($varchar, $varchar)
        RETURNING id, email, full_name, kyc_level, created_at, updated_at
      """.query(user)

    val findById: Query[UUID, User] =
      sql"SELECT id, email, full_name, kyc_level, created_at, updated_at FROM users WHERE id = $uuid"
        .query(user)

    val findByEmail: Query[String, User] =
      sql"SELECT id, email, full_name, kyc_level, created_at, updated_at FROM users WHERE email = $varchar"
        .query(user)

    val updateKyc: Command[KycLevel *: UUID *: EmptyTuple] =
      sql"UPDATE users SET kyc_level = $kycLevel, updated_at = now() WHERE id = $uuid".command

  }

  def fromSession[F[_]: MonadCancelThrow](s: Session[F]): F[UserRepo[F]] =
    (
      s.prepare(SQL.insert),
      s.prepare(SQL.findById),
      s.prepare(SQL.findByEmail),
      s.prepare(SQL.updateKyc)
    ).mapN { (pInsert, pFindById, pFindByEmail, pUpdateKyc) =>
      new UserRepo[F] {

        def create(cmd: CreateUser): F[User] =
          pInsert.unique((cmd.email, cmd.fullName))

        def findById(id: UUID): F[Option[User]] =
          pFindById.option(id)

        def findByEmail(email: String): F[Option[User]] =
          pFindByEmail.option(email)

        def updateKycLevel(id: UUID, level: KycLevel): F[Boolean] =
          Rows.changedOne("UserRepo.updateKycLevel")(pUpdateKyc.execute((level, id)))

      }
    }

}
