package ledgerpay.repo

import cats.syntax.all.*
import cats.MonadThrow

import skunk.data.Completion

/**
  * A change by key that touched another number of rows than one. Raised inside the transaction, so
  * the change is rolled back.
  */
final case class UnexpectedRowCount(operation: String, completion: Completion)
    extends Exception(s"$operation should change one row, but the result was $completion")

private[repo] object Rows {

  /**
    * True if one row changed, false if none did. More than one is a bug, because the key is unique.
    */
  def changedOne[F[_]: MonadThrow](operation: String)(result: F[Completion]): F[Boolean] =
    result.flatMap {
      case Completion.Update(1) => true.pure[F]
      case Completion.Update(0) => false.pure[F]
      case other                => UnexpectedRowCount(operation, other).raiseError[F, Boolean]
    }

}
