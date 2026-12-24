package ledgerpay.repo

import java.util.UUID

import cats.effect.*
import cats.syntax.all.*

import ledgerpay.db.Codecs.*
import ledgerpay.domain.*
import skunk.{Transaction as _, *}
import skunk.codec.all.*
import skunk.implicits.*

trait AccountRepo[F[_]] {

  def create(cmd: CreateAccount): F[Account]
  def findById(id: UUID): F[Option[Account]]
  def findByUser(userId: UUID): F[List[Account]]

  /**
    * Locks both accounts until the transaction ends, always in the same order, so that two opposite
    * transfers can't deadlock. Returns the ones that exist.
    */
  def lockPair(a: UUID, b: UUID): F[List[Account]]

  /**
    * Takes the amount out if the account is active and holds enough. False if it doesn't.
    */
  def debit(id: UUID, amount: Amount): F[Boolean]

  /**
    * Adds the amount if the account is active. False if it isn't.
    */
  def credit(id: UUID, amount: Amount): F[Boolean]

  /**
    * False if there is no such account, or it is closed.
    */
  def freeze(id: UUID): F[Boolean]

}

object AccountRepo {

  private object SQL {

    val insert: Query[UUID *: CurrencyCode *: EmptyTuple, Account] =
      sql"""
        INSERT INTO accounts (user_id, currency)
        VALUES ($uuid, $currencyCode)
        RETURNING id, user_id, currency, balance, status, created_at, updated_at
      """.query(account)

    val findById: Query[UUID, Account] =
      sql"""
        SELECT id, user_id, currency, balance, status, created_at, updated_at
        FROM accounts WHERE id = $uuid
      """.query(account)

    val findByUser: Query[UUID, Account] =
      sql"""
        SELECT id, user_id, currency, balance, status, created_at, updated_at
        FROM accounts WHERE user_id = $uuid ORDER BY currency
      """.query(account)

    // NO KEY: a plain FOR UPDATE would also block inserting transactions that refer to the account.
    val lockPair: Query[UUID *: UUID *: EmptyTuple, Account] =
      sql"""
        SELECT id, user_id, currency, balance, status, created_at, updated_at
        FROM accounts WHERE id IN ($uuid, $uuid)
        ORDER BY id
        FOR NO KEY UPDATE
      """.query(account)

    // The condition is in the update itself, so no change can come between check and write.
    val debit: Command[Amount *: UUID *: Amount *: EmptyTuple] =
      sql"""
        UPDATE accounts SET balance = balance - $amount, updated_at = now()
        WHERE id = $uuid AND status = 'active' AND balance >= $amount
      """.command

    val credit: Command[Amount *: UUID *: EmptyTuple] =
      sql"""
        UPDATE accounts SET balance = balance + $amount, updated_at = now()
        WHERE id = $uuid AND status = 'active'
      """.command

    val freeze: Command[UUID] =
      sql"""
        UPDATE accounts SET status = 'frozen', updated_at = now()
        WHERE id = $uuid AND status <> 'closed'
      """.command

  }

  def fromSession[F[_]: Concurrent](s: Session[F]): F[AccountRepo[F]] =
    (
      s.prepare(SQL.insert),
      s.prepare(SQL.findById),
      s.prepare(SQL.findByUser),
      s.prepare(SQL.lockPair),
      s.prepare(SQL.debit),
      s.prepare(SQL.credit),
      s.prepare(SQL.freeze)
    ).mapN { (pInsert, pFind, pFindByUser, pLock, pDebit, pCredit, pFreeze) =>
      new AccountRepo[F] {

        def create(cmd: CreateAccount): F[Account] =
          pInsert.unique((cmd.userId, cmd.currency))

        def findById(id: UUID): F[Option[Account]] =
          pFind.option(id)

        def findByUser(userId: UUID): F[List[Account]] =
          pFindByUser.stream(userId, 64).compile.toList

        def lockPair(a: UUID, b: UUID): F[List[Account]] =
          pLock.stream((a, b), 2).compile.toList

        def debit(id: UUID, amount: Amount): F[Boolean] =
          Rows.changedOne("AccountRepo.debit")(pDebit.execute((amount, id, amount)))

        def credit(id: UUID, amount: Amount): F[Boolean] =
          Rows.changedOne("AccountRepo.credit")(pCredit.execute((amount, id)))

        def freeze(id: UUID): F[Boolean] =
          Rows.changedOne("AccountRepo.freeze")(pFreeze.execute(id))

      }
    }

}
