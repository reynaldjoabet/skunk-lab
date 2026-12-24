package meterbill

import cats.effect.IO

import meterbill.repo.*
import skunk.{Session, TypingStrategy}
import testkit.DatabaseSuite

class RepositoriesSuite extends DatabaseSuite(TypingStrategy.SearchPath) {

  private def prepares(name: String)(build: Session[IO] => IO[Any]): Unit =
    database.test(s"$name fits the schema")(_.session.use(build(_).void))

  prepares("InvoiceRepo")(InvoiceRepo.make(_))
  prepares("PlanRepo")(PlanRepo.make(_))
  prepares("SubscriptionRepo")(SubscriptionRepo.make(_))
  prepares("TenantRepo")(TenantRepo.make(_))
  prepares("UsageRepo")(UsageRepo.make(_))

  database.test("canceling twice keeps the first date, and the plan can be taken again") { db =>
    db.session.use { s =>
      for {
        tenant <- TenantRepo.make(s).flatMap(_.create("acme", "Acme", "a@example.com"))
        plans  <- PlanRepo.make(s).flatMap(_.listActive)
        subs   <- SubscriptionRepo.make(s)
        sub    <- subs.create(tenant.id, plans.head.id).map(_.get)
        _      <- subs.cancel(sub.id)
        first  <- subs.findById(sub.id)
        _      <- subs.cancel(sub.id)
        second <- subs.findById(sub.id)
        again  <- subs.create(tenant.id, plans.head.id)
      } yield {
        assert(first.flatMap(_.canceledAt).isDefined)
        assertEquals(second, first)
        assert(again.isDefined)
      }
    }
  }

}
