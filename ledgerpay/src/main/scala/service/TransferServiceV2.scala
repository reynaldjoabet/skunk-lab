package ledgerpay.service

import cats.effect.*
import cats.syntax.all.*

import io.circe.syntax.*
import io.circe.Json
import ledgerpay.domain.*
import ledgerpay.repo.*
import skunk.Session

/**
  * TransferService plus an audit entry and a notification of the new balances.
  */
object TransferServiceV2 {

  def fromSession[F[_]: Concurrent](
      s: Session[F],
      notifications: NotificationService[F]
  ): F[TransferService[F]] =
    (
      TransferService.moneyMovement(s),
      AccountRepo.fromSession(s),
      AuditRepo.fromSession(s)
    ).mapN { (move, accounts, audit) => req =>
      def writeAudit(tx: Transaction): F[Unit] =
        audit.log(
          "transaction",
          tx.id,
          "transfer_completed",
          None,
          Some(
            Json.obj(
              "from"     -> req.fromAccountId.asJson,
              "to"       -> req.toAccountId.asJson,
              "amount"   -> req.amount.value.toString.asJson,
              "currency" -> req.currency.label.asJson
            )
          )
        )

      // After the commit, so nobody is told about a transfer that was rolled back.
      def notifyOwners(tx: Transaction): F[Unit] =
        List(req.fromAccountId, req.toAccountId).traverse_ { id =>
          accounts
            .findById(id)
            .flatMap(
              _.traverse_(account =>
                notifications.publishBalanceChange(BalanceChangeEvent(id, account.balance, tx.id))
              )
            )
        }

      // The money has moved by then. A failed notification must not make the transfer look failed.
      move(req)(writeAudit).flatTap(notifyOwners(_).attempt)
    }

}
