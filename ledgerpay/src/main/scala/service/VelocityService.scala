package ledgerpay.service

import java.util.UUID

import cats.effect.*
import cats.syntax.all.*

import ledgerpay.db.Codecs.*
import ledgerpay.domain.*
import skunk.*
import skunk.codec.all.*
import skunk.implicits.*

trait VelocityService[F[_]] {

  /**
    * Checks a transfer against the owner's limits. `transferId` is the transfer itself, which is
    * already stored and must not be counted twice. The caller holds the lock on the account, so
    * that two transfers can't both use the last of the limit.
    */
  def checkDailyLimit(
      accountId: UUID,
      transferId: UUID,
      amount: Amount
  ): F[Either[String, Unit]]

}

object VelocityService {

  private val dailyVolume: Query[UUID *: UUID *: EmptyTuple, BigDecimal] =
    sql"""
      SELECT COALESCE(SUM(amount), 0)
      FROM transactions
      WHERE source_acct_id = $uuid
        AND id <> $uuid
        AND status IN ('completed', 'pending')
        AND created_at >= now() - interval '24 hours'
    """.query(numeric)

  private val accountOwnerKyc: Query[UUID, KycLevel] =
    sql"""
      SELECT u.kyc_level
      FROM accounts a
      JOIN users u ON u.id = a.user_id
      WHERE a.id = $uuid
    """.query(kycLevel)

  def fromSession[F[_]: MonadCancelThrow](s: Session[F]): F[VelocityService[F]] =
    (s.prepare(dailyVolume), s.prepare(accountOwnerKyc)).mapN { (pVolume, pKyc) =>
      new VelocityService[F] {

        def checkDailyLimit(
            accountId: UUID,
            transferId: UUID,
            amount: Amount
        ): F[Either[String, Unit]] =
          for {
            limits <- pKyc.unique(accountId).map(TransferLimits.of)
            volume <- pVolume.unique((accountId, transferId))
            total   = volume + amount.value
          } yield
            if (amount.value > limits.single)
              Left(s"Single transfer limit exceeded: ${limits.single}")
            else if (total > limits.daily)
              Left(s"Daily volume limit exceeded: ${limits.daily}")
            else Right(())

      }
    }

}
