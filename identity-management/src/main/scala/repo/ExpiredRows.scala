package idmgmt.repo

import cats.syntax.all.*
import cats.Monad

import skunk.data.Completion

private[repo] object ExpiredRows {

  inline val BatchSize = 1000

  /**
    * Repeats a delete of at most BatchSize rows until one finds fewer. Each batch commits by
    * itself.
    */
  def deleteAll[F[_]: Monad](deleteBatch: F[Completion]): F[Long] =
    0L.tailRecM { deleted =>
      deleteBatch.map {
        case Completion.Delete(rows) if rows >= BatchSize => Left(deleted + rows)
        case Completion.Delete(rows)                      => Right(deleted + rows)
        case _                                            => Right(deleted)
      }
    }

}
