package ledgerpay

import java.util.UUID

import cats.effect.IO
import cats.syntax.all.*

import ledgerpay.domain.*
import ledgerpay.repo.*
import ledgerpay.service.*
import ledgerpay.service.TransferService.*
import skunk.{Session, TypingStrategy}
import skunk.codec.all.*
import skunk.implicits.*
import testkit.{DatabaseSuite, TestDatabase}

class TransferServiceSuite extends DatabaseSuite(TypingStrategy.SearchPath) {

  private val silent: NotificationService[IO] = new NotificationService[IO] {
    def publishBalanceChange(event: BalanceChangeEvent): IO[Unit] = IO.unit

    def subscribeBalanceChanges: fs2.Stream[IO, BalanceChangeEvent] = fs2.Stream.empty
  }

  private def openAccount(
      s: Session[IO],
      balance: Int,
      currency: CurrencyCode = CurrencyCode.USD,
      kyc: KycLevel = KycLevel.Verified
  ): IO[UUID] =
    for {
      users    <- UserRepo.fromSession(s)
      accounts <- AccountRepo.fromSession(s)
      user     <- users.create(CreateUser(s"${UUID.randomUUID()}@example.com", "Test User"))
      _        <- users.updateKycLevel(user.id, kyc)
      account  <- accounts.create(CreateAccount(user.id, currency))
      _        <- s.execute(sql"UPDATE accounts SET balance = $int4 WHERE id = $uuid".command)(
             (balance, account.id)
           )
    } yield account.id

  private def balance(s: Session[IO], id: UUID): IO[BigDecimal] =
    AccountRepo.fromSession(s).flatMap(_.findById(id)).map(_.get.balance)

  private def request(from: UUID, to: UUID, amount: Amount, key: String): TransferRequest =
    TransferRequest(key, from, to, amount, CurrencyCode.USD, None)

  /**
    * Runs each request on a connection of its own, all at the same time.
    */
  private def together(db: TestDatabase)(
      requests: List[TransferRequest]
  ): IO[List[Either[Throwable, Transaction]]] =
    requests.parTraverse { req =>
      db.session.use(s => TransferService.fromSession(s).flatMap(_.transfer(req)).attempt)
    }

  private def refused(
      name: String
  )(setUp: Session[IO] => IO[TransferRequest])(expected: PartialFunction[Throwable, Unit]): Unit =
    database.test(name) { db =>
      db.session.use { s =>
        for {
          req    <- setUp(s)
          before <- balance(s, req.fromAccountId)
          result <- TransferService.fromSession(s).flatMap(_.transfer(req)).attempt
          after  <- balance(s, req.fromAccountId)
          stored <- TransactionRepo
                      .fromSession(s)
                      .flatMap(_.findByIdempotencyKey(req.idempotencyKey))
        } yield {
          assert(result.left.exists(expected.isDefinedAt), result)
          assertEquals(after, before)
          assertEquals(stored, None)
        }
      }
    }

  database.test("a transfer moves the money and returns the completed transaction") { db =>
    db.session.use { s =>
      for {
        from <- openAccount(s, 100)
        to   <- openAccount(s, 5)
        tx   <- TransferService.fromSession(s).flatMap(_.transfer(request(from, to, Amount(30), "k")))
        left <- balance(s, from)
        got  <- balance(s, to)
      } yield {
        assertEquals(tx.status.label, "completed")
        assert(tx.completedAt.isDefined)
        assertEquals((left, got), (BigDecimal(70), BigDecimal(35)))
      }
    }
  }

  database.test("competing transfers never take out more than the balance") { db =>
    db.session.use { s =>
      for {
        from    <- openAccount(s, 100)
        to      <- openAccount(s, 0)
        results <-
          together(db)((1 to 10).toList.map(n => request(from, to, Amount(30), s"key-$n")))
        left <- balance(s, from)
        got  <- balance(s, to)
      } yield {
        assertEquals(results.count(_.isRight), 3)
        assert(results.flatMap(_.left.toOption).forall(_.isInstanceOf[InsufficientFunds]), results)
        assertEquals((left, got), (BigDecimal(10), BigDecimal(90)))
      }
    }
  }

  database.test("competing requests with one key move the money once") { db =>
    db.session.use { s =>
      for {
        from    <- openAccount(s, 100)
        to      <- openAccount(s, 0)
        results <- together(db)(List.fill(8)(request(from, to, Amount(10), "same-key")))
        left    <- balance(s, from)
      } yield {
        val moved      = results.flatMap(_.toOption).map(_.id)
        val duplicates = results.collect { case Left(DuplicateTransfer(_, tx)) => tx.id }
        assertEquals(moved.size, 1)
        assertEquals(duplicates.map(_.toString), List.fill(7)(moved.head.toString))
        assertEquals(left, BigDecimal(90))
      }
    }
  }

  database.test("opposite transfers don't deadlock") { db =>
    db.session.use { s =>
      for {
        a       <- openAccount(s, 100)
        b       <- openAccount(s, 100)
        results <- together(db)(
                     (1 to 6).toList.flatMap(n =>
                       List(request(a, b, Amount(5), s"ab-$n"), request(b, a, Amount(5), s"ba-$n"))
                     )
                   )
        left <- (balance(s, a), balance(s, b)).tupled
      } yield {
        assert(results.forall(_.isRight), results)
        assertEquals(left, (BigDecimal(100), BigDecimal(100)))
      }
    }
  }

  // It used to write the balance twice, and the second write created money.
  refused("a transfer to the same account is refused")(s =>
    openAccount(s, 100).map(id => request(id, id, Amount(10), "k"))
  ) { case _: SameAccount => () }

  refused("a transfer to an account in another currency is refused")(s =>
    (openAccount(s, 100), openAccount(s, 0, CurrencyCode.EUR)).mapN(request(_, _, Amount(10), "k"))
  ) { case _: CurrencyMismatch => () }

  refused("a transfer to a frozen account is refused")(s =>
    for {
      from <- openAccount(s, 100)
      to   <- openAccount(s, 0)
      _    <- AccountRepo.fromSession(s).flatMap(_.freeze(to))
    } yield request(from, to, Amount(10), "k")
  ) { case _: AccountFrozen => () }

  refused("a transfer to an unknown account is refused")(s =>
    openAccount(s, 100).map(request(_, UUID.randomUUID(), Amount(10), "k"))
  ) { case _: AccountNotFound => () }

  refused("a user without KYC can't transfer at all")(s =>
    (openAccount(s, 100, kyc = KycLevel.None), openAccount(s, 0))
      .mapN(request(_, _, Amount(1), "k"))
  ) { case _: LimitExceeded => () }

  refused("a transfer over the limit for one transfer is refused")(s =>
    (openAccount(s, 5000, kyc = KycLevel.Basic), openAccount(s, 0))
      .mapN(request(_, _, Amount(501), "k"))
  ) { case _: LimitExceeded => () }

  database.test("competing transfers can't go over the daily limit together") { db =>
    db.session.use { s =>
      for {
        from    <- openAccount(s, 5000, kyc = KycLevel.Basic)
        to      <- openAccount(s, 0)
        results <- together(db)((1 to 5).toList.map(n => request(from, to, Amount(400), s"k-$n")))
        left    <- balance(s, from)
      } yield {
        assertEquals(results.count(_.isRight), 2)
        assert(results.flatMap(_.left.toOption).forall(_.isInstanceOf[LimitExceeded]), results)
        assertEquals(left, BigDecimal(4200))
      }
    }
  }

  database.test("the transfer with audit entry writes exactly one") { db =>
    db.session.use { s =>
      for {
        from    <- openAccount(s, 100)
        to      <- openAccount(s, 0)
        svc     <- TransferServiceV2.fromSession(s, silent)
        tx      <- svc.transfer(request(from, to, Amount(10), "k"))
        _       <- svc.transfer(request(from, to, Amount(10), "k")).attempt
        entries <-
          AuditRepo.fromSession(s).flatMap(_.findByEntity("transaction", tx.id).compile.toList)
      } yield assertEquals(entries.map(_.action), List("transfer_completed"))
    }
  }

  database.test("history has each transaction once, newest first, and pages continue") { db =>
    db.session.use { s =>
      for {
        a    <- openAccount(s, 100)
        b    <- openAccount(s, 100)
        svc  <- TransferService.fromSession(s)
        sent <- (1 to 5).toList.traverse { n =>
                  val (from, to) = if (n % 2 == 0) (a, b) else (b, a)
                  svc.transfer(request(from, to, Amount(1), s"k-$n"))
                }
        history <- TransactionRepo.fromSession(s).flatMap(_.findByAccount(a).compile.toList)
        search   = TransactionSearchRepo.fromSession(s)
        first   <- search.search(TransactionFilter(accountId = Some(a), limit = 2))
        next    <- search.search(
                  TransactionFilter(
                    accountId = Some(a),
                    limit = 10,
                    pageAfter = first.lastOption.map(tx => (tx.createdAt, tx.id))
                  )
                )
      } yield {
        val newestFirst = sent.reverse.map(_.idempotencyKey)
        assertEquals(history.map(_.idempotencyKey), newestFirst)
        assertEquals((first ++ next).map(_.idempotencyKey), newestFirst)
      }
    }
  }

  test("amounts the database can't hold exactly are refused") {
    assert(Amount.either(BigDecimal("0.0001")).isRight)
    List("0", "-1", "0.00001", "1.00005", "1000000000000000").foreach { value =>
      assert(Amount.either(BigDecimal(value)).isLeft, value)
    }
  }

}
