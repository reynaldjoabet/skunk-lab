package ledgerpay

import cats.effect.IO

import ledgerpay.repo.*
import ledgerpay.service.VelocityService
import skunk.{Session, TypingStrategy}
import testkit.DatabaseSuite

/**
  * Each repository prepares its statements when it is built, and Skunk then compares every
  * parameter and column type with the real schema.
  */
class StatementsSuite extends DatabaseSuite(TypingStrategy.SearchPath) {

  private def prepares(name: String)(build: Session[IO] => IO[Any]): Unit =
    database.test(s"$name fits the schema")(_.session.use(build(_).void))

  prepares("AccountRepo")(AccountRepo.fromSession(_))
  prepares("AuditRepo")(AuditRepo.fromSession(_))
  prepares("TransactionRepo")(TransactionRepo.fromSession(_))
  prepares("UserRepo")(UserRepo.fromSession(_))
  prepares("VelocityService")(VelocityService.fromSession(_))

}
