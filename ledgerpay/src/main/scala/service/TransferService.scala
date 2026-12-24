package ledgerpay.service

import java.util.UUID

import cats.effect.*
import cats.syntax.all.*

import ledgerpay.domain.*
import ledgerpay.repo.*
import skunk.Session

trait TransferService[F[_]] {

  /**
    * Moves the money once per idempotency key. A key that was used before fails with
    * DuplicateTransfer, which holds the original transaction. The amount must be within the limits
    * of the owner's KYC level.
    */
  def transfer(req: TransferRequest): F[Transaction]

}

object TransferService {

  enum TransferError(message: String) extends Exception(message) {

    case InsufficientFunds(accountId: UUID, available: BigDecimal, requested: BigDecimal)
        extends TransferError(s"Insufficient funds: available=$available, requested=$requested")

    case AccountNotFound(id: UUID) extends TransferError(s"Account $id not found")

    case AccountFrozen(id: UUID) extends TransferError(s"Account $id is not active")

    case CurrencyMismatch(expected: CurrencyCode, actual: CurrencyCode)
        extends TransferError(
          s"Currency mismatch: expected=${expected.label}, actual=${actual.label}"
        )

    case SameAccount(id: UUID) extends TransferError(s"Account $id can't transfer to itself")

    case LimitExceeded(reason: String) extends TransferError(reason)

    case DuplicateTransfer(key: String, existingTx: Transaction)
        extends TransferError(s"Duplicate idempotency key: $key")

  }

  export TransferError.*

  def fromSession[F[_]: Concurrent](s: Session[F]): F[TransferService[F]] =
    moneyMovement(s).map(move => req => move(req)(_ => ().pure[F]))

  /**
    * The movement itself, with a step of the caller's own that runs in the same transaction, just
    * before the balances change. An error from that step undoes everything.
    */
  private[service] def moneyMovement[F[_]: Concurrent](
      s: Session[F]
  ): F[TransferRequest => (Transaction => F[Unit]) => F[Transaction]] =
    (
      AccountRepo.fromSession(s),
      TransactionRepo.fromSession(s),
      VelocityService.fromSession(s)
    ).mapN { (accounts, txns, velocity) => req => beforeMove =>
      val run = s.transaction
        .use { _ =>
          for {
            locked <- accounts.lockPair(req.fromAccountId, req.toAccountId)
            src    <- locked
                     .find(_.id.equals(req.fromAccountId))
                     .liftTo[F](AccountNotFound(req.fromAccountId))
            dst <- locked
                     .find(_.id.equals(req.toAccountId))
                     .liftTo[F](AccountNotFound(req.toAccountId))

            // Before the checks: a repeated request is a duplicate, whatever the balance is now.
            claimed      <- txns.claim(req, TxType.Transfer)
            (tx, created) = claimed
            _            <- DuplicateTransfer(req.idempotencyKey, tx).raiseError[F, Unit].unlessA(created)

            _ <- List(src, dst).traverse_(check(req, _))
            // Here, and not in one of the callers, so that no transfer can go around the limits.
            _ <- velocity
                   .checkDailyLimit(src.id, tx.id, req.amount)
                   .flatMap(_.leftMap(LimitExceeded(_)).liftTo[F])
            _ <- beforeMove(tx)

            debited <- accounts.debit(src.id, req.amount)
            _       <- InsufficientFunds(src.id, src.balance, req.amount.value)
                   .raiseError[F, Unit]
                   .unlessA(debited)
            credited  <- accounts.credit(dst.id, req.amount)
            _         <- AccountFrozen(dst.id).raiseError[F, Unit].unlessA(credited)
            completed <- txns.complete(tx.id)
            // This transaction created the row, so nobody else can have changed it.
            done <- completed.liftTo[F](IllegalStateException(s"${tx.id} is not pending"))
          } yield done
        }

      SameAccount(req.fromAccountId)
        .raiseError[F, Unit]
        .whenA(req.fromAccountId.equals(req.toAccountId)) *> run
    }

  private def check[F[_]: Concurrent](req: TransferRequest, account: Account): F[Unit] =
    AccountFrozen(account.id).raiseError[F, Unit].whenA(account.status != AccountStatus.Active) *>
      CurrencyMismatch(req.currency, account.currency)
        .raiseError[F, Unit]
        .whenA(account.currency != req.currency)

}
