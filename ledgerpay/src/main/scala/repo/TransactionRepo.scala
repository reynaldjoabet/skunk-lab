package ledgerpay.repo

import java.util.UUID

import cats.effect.*
import cats.syntax.all.*
import fs2.Stream

import ledgerpay.db.Codecs.*
import ledgerpay.domain.*
import skunk.{Transaction as _, *}
import skunk.codec.all.*
import skunk.implicits.*

trait TransactionRepo[F[_]] {

  /**
    * Stores the request as a pending transaction, or returns the one already stored under its
    * idempotency key. The flag is true if it is new. Waits for a concurrent request with the same
    * key to end.
    */
  def claim(tx: TransferRequest, txType: TxType): F[(Transaction, Boolean)]

  /**
    * None if the transaction isn't pending.
    */
  def complete(id: UUID): F[Option[Transaction]]

  /**
    * None if the transaction isn't pending.
    */
  def fail(id: UUID): F[Option[Transaction]]
  def findById(id: UUID): F[Option[Transaction]]
  def findByAccount(accountId: UUID): Stream[F, Transaction]
  def findByIdempotencyKey(key: String): F[Option[Transaction]]

}

object TransactionRepo {

  private val txCols =
    "id, idempotency_key, tx_type, status, source_acct_id, dest_acct_id, amount, currency, description, created_at, completed_at"

  private object SQL {

    // One statement decides whether the key is new, so two requests can't both think so.
    val claim: Query[
      String *: TxType *: UUID *: UUID *: Amount *: CurrencyCode *: Option[String] *: EmptyTuple,
      (Transaction, Boolean)
    ] =
      sql"""
        INSERT INTO transactions (idempotency_key, tx_type, source_acct_id, dest_acct_id, amount, currency, description)
        VALUES ($varchar, $txType, $uuid, $uuid, $amount, $currencyCode, ${text.opt})
        ON CONFLICT (idempotency_key) DO SELECT
        RETURNING #$txCols, old.id IS NULL
      """.query(transaction *: bool)

    val findById: Query[UUID, Transaction] =
      sql"SELECT #$txCols FROM transactions WHERE id = $uuid".query(transaction)

    val findByIdempotencyKey: Query[String, Transaction] =
      sql"SELECT #$txCols FROM transactions WHERE idempotency_key = $varchar".query(transaction)

    // Two branches rather than OR: each reads its own (account, created_at) index in order, so the
    // newest rows come first without reading and sorting the whole history. The second leaves out
    // rows the first already returned.
    val findByAccount: Query[UUID, Transaction] =
      sql"""
        SELECT #$txCols FROM transactions
        WHERE source_acct_id = $uuid
        UNION ALL
        SELECT #$txCols FROM transactions
        WHERE dest_acct_id = $uuid AND source_acct_id IS DISTINCT FROM $uuid
        ORDER BY created_at DESC
      """.query(transaction).contramap[UUID](id => (id, id, id))

    val complete: Query[UUID, Transaction] =
      sql"""
        UPDATE transactions SET status = 'completed', completed_at = now()
        WHERE id = $uuid AND status = 'pending'
        RETURNING #$txCols
      """.query(transaction)

    val fail: Query[UUID, Transaction] =
      sql"""
        UPDATE transactions SET status = 'failed'
        WHERE id = $uuid AND status = 'pending'
        RETURNING #$txCols
      """.query(transaction)

  }

  def fromSession[F[_]: Concurrent](s: Session[F]): F[TransactionRepo[F]] =
    (
      s.prepare(SQL.claim),
      s.prepare(SQL.findById),
      s.prepare(SQL.findByIdempotencyKey),
      s.prepare(SQL.findByAccount),
      s.prepare(SQL.complete),
      s.prepare(SQL.fail)
    ).mapN { (pClaim, pFind, pFindByKey, pFindByAcct, pComplete, pFail) =>
      new TransactionRepo[F] {

        def claim(req: TransferRequest, txType: TxType): F[(Transaction, Boolean)] =
          pClaim.unique(
            (
              req.idempotencyKey,
              txType,
              req.fromAccountId,
              req.toAccountId,
              req.amount,
              req.currency,
              req.description
            )
          )

        def complete(id: UUID): F[Option[Transaction]] =
          pComplete.option(id)

        def fail(id: UUID): F[Option[Transaction]] =
          pFail.option(id)

        def findById(id: UUID): F[Option[Transaction]] =
          pFind.option(id)

        def findByAccount(accountId: UUID): Stream[F, Transaction] =
          pFindByAcct.stream(accountId, 64)

        def findByIdempotencyKey(key: String): F[Option[Transaction]] =
          pFindByKey.option(key)

      }
    }

}
