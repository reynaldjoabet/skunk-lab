package ledgerpay.domain

/**
  * How much may leave one account: in one transfer, and in any 24 hours.
  */
final case class TransferLimits(single: BigDecimal, daily: BigDecimal)

object TransferLimits {

  /**
    * The only table of limits. A new KYC level without limits doesn't compile.
    */
  def of(level: KycLevel): TransferLimits =
    level match {
      case KycLevel.None     => TransferLimits(single = 0, daily = 0)
      case KycLevel.Basic    => TransferLimits(single = 500, daily = 1000)
      case KycLevel.Verified => TransferLimits(single = 10000, daily = 50000)
      case KycLevel.Enhanced => TransferLimits(single = 250000, daily = 1000000)
    }

}
