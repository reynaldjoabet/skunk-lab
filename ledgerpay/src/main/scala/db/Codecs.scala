package ledgerpay.db

import ledgerpay.domain.*
import skunk.{Transaction as _, *}
import skunk.codec.`enum`.`enum`
import skunk.codec.all.*
import skunk.data.Type

object Codecs {

  // ─── Enum Codecs (require TypingStrategy.SearchPath) ───

  val accountStatus: Codec[AccountStatus] =
    `enum`(_.label, AccountStatus.fromLabel, Type("account_status"))

  val kycLevel: Codec[KycLevel] =
    `enum`(_.label, KycLevel.fromLabel, Type("kyc_level"))

  val txStatus: Codec[TxStatus] =
    `enum`(_.label, TxStatus.fromLabel, Type("tx_status"))

  val txType: Codec[TxType] =
    `enum`(_.label, TxType.fromLabel, Type("tx_type"))

  val currencyCode: Codec[CurrencyCode] =
    `enum`(_.label, CurrencyCode.fromLabel, Type("currency_code"))

  // ─── Money ───

  // Skunk compares a column's full type, so the codec needs the precision and scale too.
  val money: Codec[BigDecimal] = numeric(19, 4)

  val amount: Codec[Amount] = money.eimap(Amount.either)(_.value)

  // ─── Composite Codecs ───

  val user: Decoder[User] =
    (uuid *: varchar(255) *: varchar(255) *: kycLevel *: timestamptz *: timestamptz).to[User]

  val account: Decoder[Account] =
    (uuid *: uuid *: currencyCode *: money *: accountStatus *: timestamptz *: timestamptz).to[
      Account
    ]

  val transaction: Decoder[ledgerpay.domain.Transaction] =
    (uuid *: varchar(255) *: txType *: txStatus *: uuid.opt *: uuid.opt *:
      money *: currencyCode *: text.opt *: timestamptz *: timestamptz.opt).to[
      ledgerpay.domain.Transaction
    ]

}
