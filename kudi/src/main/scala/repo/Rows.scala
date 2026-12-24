package kudi.repo

import cats.syntax.all.*
import cats.MonadThrow

import skunk.data.Completion

/**
  * A change by key that touched another number of rows than one: usually there is no such row.
  * Raised inside the transaction, so everything else in it is rolled back too.
  */
final case class UnexpectedRowCount(operation: String, completion: Completion)
    extends Exception(s"$operation should change one row, but the result was $completion")

private[repo] object Rows {

  def expectOne[F[_]: MonadThrow](operation: String)(result: F[Completion]): F[Unit] =
    result.flatMap {
      case Completion.Update(1) | Completion.Delete(1) => ().pure[F]
      case other                                       => UnexpectedRowCount(operation, other).raiseError[F, Unit]
    }

}
