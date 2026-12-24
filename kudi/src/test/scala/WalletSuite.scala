package kudi

import java.util.UUID

import cats.effect.IO
import cats.syntax.all.*

import kudi.domain.*
import kudi.repo.*
import kudi.service.*
import kudi.service.TransferService.*
import skunk.{Session, TypingStrategy}
import skunk.codec.all.*
import skunk.implicits.*
import testkit.{DatabaseSuite, TestDatabase}

class WalletSuite extends DatabaseSuite(TypingStrategy.BuiltinsOnly) {

  private def register(s: Session[IO], email: String = s"${UUID.randomUUID()}@example.com") =
    for {
      hash <- s.unique(sql"SELECT crypt('secret', gen_salt('bf', 4))".query(text))
      user <- UserService
                .fromSession(s)
                .flatMap(
                  _.register(CreateUser(email, UUID.randomUUID().toString, "Ada", "L", "NG", hash))
                )
    } yield user

  private def openWallet(s: Session[IO], balance: Int, held: Int = 0, currency: String = "USD") =
    for {
      user   <- register(s)
      wallet <- WalletService
                  .fromSession(s)
                  .flatMap(_.createWallet(user.userId, currency, WalletTypeId.Personal))
      _ <-
        s.execute(
          sql"UPDATE wallets SET balance = $int4, hold_amount = $int4, status_id = 2 WHERE wallet_id = $int8".command
        )((balance, held, wallet.walletId))
    } yield wallet.walletId

  private def balance(s: Session[IO], id: Long): IO[BigDecimal] =
    WalletRepo.fromSession(s).flatMap(_.findById(id)).map(_.get.balance)

  private def request(from: Long, to: Long, amount: Amount, reference: String) =
    TransferRequest(from, to, amount, "USD", reference, None)

  private def together(db: TestDatabase)(requests: List[TransferRequest]) =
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
          before <- balance(s, req.sourceWalletId)
          result <- TransferService.fromSession(s).flatMap(_.transfer(req)).attempt
          after  <- balance(s, req.sourceWalletId)
          stored <-
            TransactionRepo.fromSession(s).flatMap(_.findByReference(req.referenceId))
        } yield {
          assert(result.left.exists(expected.isDefinedAt), result)
          assertEquals(after, before)
          assert(stored.isEmpty)
        }
      }
    }

  database.test("a transfer moves the money, writes both ledger entries and completes") { db =>
    db.session.use { s =>
      for {
        from <- openWallet(s, 100)
        to   <- openWallet(s, 0)
        txn  <-
          TransferService.fromSession(s).flatMap(_.transfer(request(from, to, Amount(30), "r")))
        left   <- (balance(s, from), balance(s, to)).tupled
        ledger <- LedgerRepo.fromSession(s).flatMap(_.findByTxn(txn.txnId, txn.createdAt))
        listed <- TransactionRepo.fromSession(s).flatMap(_.findByWallet(to, 10))
      } yield {
        assertEquals(txn.statusId.value, TxnStatusId.Completed.value)
        assertEquals(left, (BigDecimal(70), BigDecimal(30)))
        assertEquals(ledger.map(_.amount), List(BigDecimal(-30), BigDecimal(30)))
        assertEquals(listed.map(_.txnId), List(txn.txnId))
      }
    }
  }

  database.test("top-up and withdrawal change one wallet") { db =>
    db.session.use { s =>
      for {
        id   <- openWallet(s, 100)
        svc  <- TransferService.fromSession(s)
        _    <- svc.topUp(TopUpRequest(id, Amount(50), "USD", "in", None))
        _    <- svc.withdraw(WithdrawalRequest(id, Amount(120), "USD", "out", None))
        left <- balance(s, id)
      } yield assertEquals(left, BigDecimal(30))
    }
  }

  database.test("competing transfers never take out more than the balance") { db =>
    db.session.use { s =>
      for {
        from    <- openWallet(s, 100)
        to      <- openWallet(s, 0)
        results <- together(db)((1 to 10).toList.map(n => request(from, to, Amount(30), s"r-$n")))
        left    <- (balance(s, from), balance(s, to)).tupled
      } yield {
        assertEquals(results.count(_.isRight), 3)
        assertEquals(left, (BigDecimal(10), BigDecimal(90)))
      }
    }
  }

  database.test("competing requests with one reference move the money once") { db =>
    db.session.use { s =>
      for {
        from    <- openWallet(s, 100)
        to      <- openWallet(s, 0)
        results <- together(db)(List.fill(8)(request(from, to, Amount(10), "same")))
        left    <- balance(s, from)
      } yield {
        assertEquals(results.flatMap(_.toOption).map(_.txnId).distinct.size, 1)
        assert(results.forall(_.isRight), results)
        assertEquals(left, BigDecimal(90))
      }
    }
  }

  database.test("a reference used for another amount is refused") { db =>
    db.session.use { s =>
      for {
        from   <- openWallet(s, 100)
        to     <- openWallet(s, 0)
        svc    <- TransferService.fromSession(s)
        _      <- svc.transfer(request(from, to, Amount(10), "r"))
        second <- svc.transfer(request(from, to, Amount(20), "r")).attempt
        left   <- balance(s, from)
      } yield {
        assert(second.left.exists(_.isInstanceOf[ReferenceReused]), second)
        assertEquals(left, BigDecimal(90))
      }
    }
  }

  refused("money on hold can't be transferred")(s =>
    (openWallet(s, 100, held = 95), openWallet(s, 0)).mapN(request(_, _, Amount(10), "r"))
  ) { case _: InsufficientFunds => () }

  // New wallets may send 5,000 a day and 50,000 a month.
  database.test("competing transfers can't go over the daily limit together") { db =>
    db.session.use { s =>
      for {
        from    <- openWallet(s, 20000)
        to      <- openWallet(s, 0)
        results <- together(db)((1 to 5).toList.map(n => request(from, to, Amount(2000), s"r-$n")))
        left    <- balance(s, from)
      } yield {
        assertEquals(results.count(_.isRight), 2)
        assert(results.flatMap(_.left.toOption).forall(_.isInstanceOf[LimitExceeded]), results)
        assertEquals(left, BigDecimal(16000))
      }
    }
  }

  database.test("withdrawals count towards the monthly limit, top-ups don't") { db =>
    db.session.use { s =>
      for {
        id <- openWallet(s, 1000)
        _  <-
          s.execute(sql"UPDATE wallets SET monthly_limit = 100 WHERE wallet_id = $int8".command)(id)
        svc  <- TransferService.fromSession(s)
        _    <- svc.topUp(TopUpRequest(id, Amount(500), "USD", "in", None))
        _    <- svc.withdraw(WithdrawalRequest(id, Amount(100), "USD", "out-1", None))
        over <- svc.withdraw(WithdrawalRequest(id, Amount(1), "USD", "out-2", None)).attempt
      } yield assertEquals(
        over.left.toOption.collect { case e: LimitExceeded => e.period },
        Some("monthly")
      )
    }
  }

  refused("a wallet in another currency is refused")(s =>
    (openWallet(s, 100), openWallet(s, 0, currency = "NGN")).mapN(request(_, _, Amount(10), "r"))
  ) { case _: CurrencyMismatch => () }

  refused("a transfer to the same wallet is refused")(s =>
    openWallet(s, 100).map(id => request(id, id, Amount(10), "r"))
  ) { case _: SameWallet => () }

  database.test("a registered user can log in, whatever the case of the address") { db =>
    db.session.use { s =>
      for {
        user  <- register(s, "Ada@Example.com")
        auth  <- AuthService.fromSession(s)
        right <- auth.login("ada@example.com", "secret", "10.0.0.1", None)
        wrong <- auth.login("ada@example.com", "guess", "10.0.0.1", None)
        found <- UserRepo.fromSession(s).flatMap(_.findByEmail("ADA@example.com"))
      } yield {
        assert(right.isValid)
        assert(!wrong.isValid)
        assertEquals(found.map(_.userId), Some(user.userId))
      }
    }
  }

  database.test("changing the password ends every session but the current one") { db =>
    db.session.use { s =>
      def open(auth: AuthService[IO], userId: Long, token: Byte) =
        auth.createSession(userId, Array(token), "10.0.0.1", None, None, 24)
      for {
        user    <- register(s)
        auth    <- AuthService.fromSession(s)
        current <- open(auth, user.userId, 1)
        _       <- open(auth, user.userId, 2)
        _       <- auth.changePassword(user.userId, "new-hash", Some(current))
        left    <- auth.getActiveSessions(user.userId)
      } yield assertEquals(left.map(_.sessionId), List(current))
    }
  }

  database.test("a refresh token is used up by exactly one of many requests") { db =>
    db.session.use { s =>
      val hash = Array[Byte](1, 2, 3)
      for {
        user    <- register(s)
        auth    <- AuthService.fromSession(s)
        session <- auth.createSession(user.userId, Array(9), "10.0.0.1", None, None, 24)
        tokens  <- TokenRepo.fromSession(s)
        _       <- tokens.createRefreshToken(session, user.userId, hash, "family", 1)
        used    <- List
                  .fill(8)(())
                  .parTraverse(_ =>
                    db.session.use(TokenRepo.fromSession(_).flatMap(_.consumeRefreshToken(hash)))
                  )
      } yield assertEquals(used.flatten.size, 1)
    }
  }

  database.test("a KYC document is reviewed once") { db =>
    db.session.use { s =>
      for {
        user   <- register(s)
        kyc    <- KycService.fromSession(s)
        doc    <- kyc.submitDocument(user.userId, "passport", "s3://x", Array(1))
        _      <- kyc.reviewDocument(doc.documentId, user.userId, approved = false, None)
        second <- kyc.reviewDocument(doc.documentId, user.userId, approved = true, None).attempt
        after  <- UserRepo.fromSession(s).flatMap(_.findById(user.userId))
      } yield {
        assert(second.left.exists(_.isInstanceOf[KycService.NotAwaitingReview]), second)
        assertEquals(after.map(_.kycStatusId.value), Some(KycStatusId.Rejected.value))
      }
    }
  }

}
