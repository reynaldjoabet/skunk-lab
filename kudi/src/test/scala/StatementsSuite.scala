package kudi

import cats.effect.IO

import kudi.repo.*
import skunk.{Session, TypingStrategy}
import testkit.DatabaseSuite

/**
  * Each repository prepares its statements when it is built, and Skunk then compares every
  * parameter and column type with the real schema.
  */
class StatementsSuite extends DatabaseSuite(TypingStrategy.BuiltinsOnly) {

  private def prepares(name: String)(build: Session[IO] => IO[Any]): Unit =
    database.test(s"$name fits the schema")(_.session.use(build(_).void))

  prepares("AuditRepo")(AuditRepo.fromSession(_))
  prepares("CredentialRepo")(CredentialRepo.fromSession(_))
  prepares("KycDocumentRepo")(KycDocumentRepo.fromSession(_))
  prepares("LedgerRepo")(LedgerRepo.fromSession(_))
  prepares("LoginAttemptRepo")(LoginAttemptRepo.fromSession(_))
  prepares("MfaRepo")(MfaRepo.fromSession(_))
  prepares("NotificationRepo")(NotificationRepo.fromSession(_))
  prepares("RoleRepo")(RoleRepo.fromSession(_))
  prepares("SessionRepo")(SessionRepo.fromSession(_))
  prepares("TokenRepo")(TokenRepo.fromSession(_))
  prepares("TransactionRepo")(TransactionRepo.fromSession(_))
  prepares("UserRepo")(UserRepo.fromSession(_))
  prepares("WalletRepo")(WalletRepo.fromSession(_))

}
