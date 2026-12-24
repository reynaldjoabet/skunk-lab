package idmgmt

import cats.effect.IO

import idmgmt.repo.*
import skunk.{Session, TypingStrategy}
import testkit.DatabaseSuite

/**
  * Each repository prepares its statements when it is built, and Skunk then compares every
  * parameter and column type with the real schema.
  */
class StatementsSuite extends DatabaseSuite(TypingStrategy.BuiltinsOnly) {

  private def prepares(name: String)(build: Session[IO] => IO[Any]): Unit =
    database.test(s"$name fits the schema")(_.session.use(build(_).void))

  prepares("ApiResourceRepo")(ApiResourceRepo.fromSession(_))
  prepares("ApiScopeRepo")(ApiScopeRepo.fromSession(_))
  prepares("ClientRepo")(ClientRepo.fromSession(_))
  prepares("DeviceCodeRepo")(DeviceCodeRepo.fromSession(_))
  prepares("IdentityProviderRepo")(IdentityProviderRepo.fromSession(_))
  prepares("IdentityResourceRepo")(IdentityResourceRepo.fromSession(_))
  prepares("KeyRepo")(KeyRepo.fromSession(_))
  prepares("PersistedGrantRepo")(PersistedGrantRepo.fromSession(_))
  prepares("ServerSideSessionRepo")(ServerSideSessionRepo.fromSession(_))

}
