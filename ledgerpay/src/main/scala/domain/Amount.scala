package ledgerpay.domain

import scala.compiletime.error

import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.numeric.Positive

/**
  * At most 4 decimals, as the NUMERIC(19,4) columns hold. PostgreSQL would round anything finer.
  */
final class FitsMoneyColumn

object FitsMoneyColumn {

  given Constraint[BigDecimal, FitsMoneyColumn] {

    override inline def test(inline value: BigDecimal): Boolean =
      value.scale <= 4 && value.precision - value.scale <= 15

    override inline def message: String = "Should have at most 15 digits and 4 decimals"

  }

}

type Amount = Amount.T

/**
  * An amount of money to move: above zero. A RefinedType, so that it can't be mixed up with a
  * balance or another number; `.value` is for the database codec and messages only.
  */
object Amount extends RefinedType[BigDecimal, Positive & FitsMoneyColumn] {

  // iron can't check a BigDecimal while compiling, but it can be done for whole numbers.
  inline def apply(inline units: Int): Amount =
    inline if (units > 0) assume(BigDecimal(units))
    else error("Should be above 0; use Amount.either for a value known only at run time")

}
