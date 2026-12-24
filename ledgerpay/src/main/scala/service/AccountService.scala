package ledgerpay.service

import java.util.UUID

import cats.effect.*
import cats.syntax.all.*
import fs2.Stream

import ledgerpay.domain.*
import ledgerpay.repo.*
import skunk.Session

trait AccountService[F[_]] {

  def open(userId: UUID, currency: CurrencyCode): F[Account]
  def getAccount(id: UUID): F[Option[Account]]
  def getUserAccounts(userId: UUID): F[List[Account]]
  def getHistory(accountId: UUID): Stream[F, Transaction]

  /**
    * False if there is no such account, or it is closed.
    */
  def freezeAccount(id: UUID): F[Boolean]

}

object AccountService {

  def fromSession[F[_]: Concurrent](s: Session[F]): F[AccountService[F]] =
    (AccountRepo.fromSession(s), TransactionRepo.fromSession(s)).mapN { (accounts, txns) =>
      new AccountService[F] {

        def open(userId: UUID, currency: CurrencyCode): F[Account] =
          accounts.create(CreateAccount(userId, currency))

        def getAccount(id: UUID): F[Option[Account]] =
          accounts.findById(id)

        def getUserAccounts(userId: UUID): F[List[Account]] =
          accounts.findByUser(userId)

        def getHistory(accountId: UUID): Stream[F, Transaction] =
          txns.findByAccount(accountId)

        def freezeAccount(id: UUID): F[Boolean] =
          accounts.freeze(id)

      }
    }

}
