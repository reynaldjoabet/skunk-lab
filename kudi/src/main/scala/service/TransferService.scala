package kudi.service

import cats.effect.*
import cats.syntax.all.*

import kudi.domain.*
import kudi.repo.*
import kudi.Instrumented
import org.typelevel.otel4s.metrics.Counter
import org.typelevel.otel4s.metrics.Meter
import org.typelevel.otel4s.trace.Tracer
import org.typelevel.otel4s.Attribute
import skunk.Session

trait TransferService[F[_]] {

  /**
    * Every movement runs once per reference id: a repeated request gets the original transaction,
    * and a reference id used for another movement fails with ReferenceReused.
    */
  def transfer(req: TransferRequest): F[Transaction]
  def topUp(req: TopUpRequest): F[Transaction]
  def withdraw(req: WithdrawalRequest): F[Transaction]

}

object TransferService {

  enum TransferError(message: String) extends Exception(message) {

    case SameWallet(id: Long) extends TransferError(s"Wallet $id can't transfer to itself")

    case WalletNotFound(id: Long) extends TransferError(s"Wallet $id not found")

    case WalletNotActive(id: Long) extends TransferError(s"Wallet $id is not active")

    case CurrencyMismatch(id: Long, expected: String, actual: String)
        extends TransferError(s"Wallet $id holds $actual, not $expected")

    case InsufficientFunds(id: Long) extends TransferError(s"Wallet $id doesn't hold enough")

    case LimitExceeded(id: Long, period: String, limit: BigDecimal)
        extends TransferError(s"Wallet $id would go over its $period limit of $limit")

    case ReferenceReused(referenceId: String)
        extends TransferError(s"Reference $referenceId was used for a different movement")

  }

  export TransferError.*

  private given CanEqual[TxnTypeId, TxnTypeId] = CanEqual.derived

  /**
    * What transfers, top-ups and withdrawals have in common: a wallet that pays, one that receives,
    * or both.
    */
  private final case class Movement(
      kind: String,
      txnTypeId: TxnTypeId,
      source: Option[Long],
      dest: Option[Long],
      amount: Amount,
      currencyCode: String,
      referenceId: String,
      description: Option[String]
  ) {

    def isStoredAs(txn: Transaction): Boolean =
      txn.txnTypeId == txnTypeId && txn.sourceWalletId == source && txn.destWalletId == dest &&
        txn.amount == amount.value && txn.sourceCurrency
          .orElse(txn.destCurrency)
          .contains(currencyCode)

  }

  def fromSession[F[_]: Temporal: Tracer](s: Session[F])(using
      m: Meter[F]
  ): F[TransferService[F]] =
    for {
      met      <- Instrumented.makeMetrics[F]("service.transfer")
      txnCount <- m.counter[Long]("service.transfer.completed")
                    .withUnit("{transactions}")
                    .withDescription("Completed transfer count by type")
                    .create
      wallets <- WalletRepo.fromSession(s)
      txns    <- TransactionRepo.fromSession(s)
      ledger  <- LedgerRepo.fromSession(s)
      audit   <- AuditRepo.fromSession(s)
    } yield new TransferService[F] {

      def transfer(req: TransferRequest): F[Transaction] =
        SameWallet(req.sourceWalletId)
          .raiseError[F, Unit]
          .whenA(req.sourceWalletId == req.destWalletId) *>
          run(
            Movement(
              "p2p_transfer",
              TxnTypeId.P2pSend,
              source = Some(req.sourceWalletId),
              dest = Some(req.destWalletId),
              req.amount,
              req.currencyCode,
              req.referenceId,
              req.description
            )
          )

      def topUp(req: TopUpRequest): F[Transaction] =
        run(
          Movement(
            "top_up",
            TxnTypeId.TopUp,
            source = None,
            dest = Some(req.destWalletId),
            req.amount,
            req.currencyCode,
            req.referenceId,
            req.description
          )
        )

      def withdraw(req: WithdrawalRequest): F[Transaction] =
        run(
          Movement(
            "withdrawal",
            TxnTypeId.Withdrawal,
            source = Some(req.sourceWalletId),
            dest = None,
            req.amount,
            req.currencyCode,
            req.referenceId,
            req.description
          )
        )

      // The key claim and every write share one database transaction: they commit together or not
      // at all, and a retried or concurrent request gets the stored result.
      private def run(movement: Movement): F[Transaction] =
        Instrumented.trace(
          s"TransferService.${movement.kind}",
          met,
          Attribute("txn.reference", movement.referenceId),
          Attribute("txn.amount", movement.amount.value.toDouble)
        )(
          s.transaction
            .surround(
              txns.claimReference(movement.referenceId).flatMap {
                case Some(stored) if movement.isStoredAs(stored) => (stored, false).pure[F]
                case Some(_)                                     =>
                  ReferenceReused(movement.referenceId).raiseError[F, (Transaction, Boolean)]
                case None => move(movement).map((_, true))
              }
            )
            // Counted after the commit, and not again for a repeated request.
            .flatTap((_, created) =>
              txnCount.add(1L, Attribute("txn.type", movement.kind)).whenA(created)
            )
            .map((txn, _) => txn)
        )

      private def move(movement: Movement): F[Transaction] = {
        val ids = movement.source.toList ++ movement.dest
        for {
          locked <- wallets.lockPair(ids.head, ids.last)
          _      <- ids.traverse_(id => check(movement, id, locked.find(_.walletId == id)))
          _      <- locked
                 .find(w => movement.source.contains(w.walletId))
                 .traverse_(checkLimits(movement, _))

          txn <- txns.create(
                   sourceWalletId = movement.source,
                   destWalletId = movement.dest,
                   amount = movement.amount,
                   feeAmount = BigDecimal(0),
                   txnTypeId = movement.txnTypeId,
                   sourceCurrency = movement.source.as(movement.currencyCode),
                   destCurrency = movement.dest.as(movement.currencyCode),
                   referenceId = movement.referenceId,
                   description = movement.description,
                   ipAddress = None
                 )

          _ <- movement.source.traverse_ { id =>
                 wallets
                   .debit(id, movement.amount, movement.currencyCode)
                   .flatMap(_.liftTo[F](InsufficientFunds(id)))
                   .flatMap(record(movement, txn, _, -movement.amount.value, EntryTypeId.Debit))
               }
          _ <- movement.dest.traverse_ { id =>
                 wallets
                   .credit(id, movement.amount, movement.currencyCode)
                   .flatMap(_.liftTo[F](WalletNotActive(id)))
                   .flatMap(record(movement, txn, _, movement.amount.value, EntryTypeId.Credit))
               }

          _ <- audit.log(
                 actorId = None,
                 action = movement.kind,
                 entityType = "transaction",
                 entityId = txn.txnId.toString,
                 ipAddress = None,
                 oldValues = None,
                 newValues = None
               )
          completed <- txns.complete(txn.txnId, txn.createdAt)
        } yield completed
      }

      private def check(movement: Movement, id: Long, wallet: Option[Wallet]): F[Unit] =
        wallet.liftTo[F](WalletNotFound(id)).flatMap { w =>
          WalletNotActive(id)
            .raiseError[F, Unit]
            .whenA(w.statusId.value != WalletStatusId.Active.value) *>
            CurrencyMismatch(id, movement.currencyCode, w.currencyCode)
              .raiseError[F, Unit]
              .whenA(w.currencyCode != movement.currencyCode)
        }

      private def checkLimits(movement: Movement, source: Wallet): F[Unit] =
        txns.outgoing(source.walletId).flatMap { sent =>
          def within(period: String, total: BigDecimal, limit: BigDecimal): F[Unit] =
            LimitExceeded(source.walletId, period, limit)
              .raiseError[F, Unit]
              .whenA(total + movement.amount.value > limit)

          within("daily", sent.day, source.dailyLimit) *>
            within("monthly", sent.month, source.monthlyLimit)
        }

      private def record(
          movement: Movement,
          txn: Transaction,
          after: Wallet,
          change: BigDecimal,
          entryTypeId: EntryTypeId
      ): F[Unit] =
        ledger
          .insertEntry(
            txnId = txn.txnId,
            txnCreatedAt = txn.createdAt,
            walletId = after.walletId,
            amount = change,
            balanceAfter = after.balance,
            entryTypeId = entryTypeId,
            currencyCode = movement.currencyCode,
            description = movement.description
          )
          .void

    }

}
