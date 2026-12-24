package idmgmt

import java.time.OffsetDateTime

import cats.effect.IO
import cats.syntax.all.*

import idmgmt.domain.*
import idmgmt.repo.*
import idmgmt.service.*
import skunk.{SqlState, TypingStrategy}
import skunk.codec.all.*
import skunk.implicits.*
import testkit.DatabaseSuite

class GrantsAndClientsSuite extends DatabaseSuite(TypingStrategy.BuiltinsOnly) {

  private def grant(key: String, expiration: OffsetDateTime): CreatePersistedGrant =
    CreatePersistedGrant(
      Some(key),
      "authorization_code",
      Some("subject"),
      None,
      "client",
      None,
      expiration.minusHours(1),
      Some(expiration),
      "{}"
    )

  private val now: IO[OffsetDateTime] =
    IO.realTimeInstant.map(_.atOffset(java.time.ZoneOffset.UTC))

  database.test("a grant is used up by exactly one of many requests") { db =>
    db.session.use { s =>
      for {
        time   <- now
        grants <- GrantService.fromSession(s)
        _      <- grants.storeGrant(grant("code", time.plusMinutes(5)))
        used   <- List
                  .fill(8)(())
                  .parTraverse(_ =>
                    db.session.use(GrantService.fromSession(_).flatMap(_.consumeGrant("code")))
                  )
      } yield assertEquals(used.flatten.size, 1)
    }
  }

  database.test("an expired grant can't be used") { db =>
    db.session.use { s =>
      for {
        time   <- now
        grants <- GrantService.fromSession(s)
        _      <- grants.storeGrant(grant("code", time.minusMinutes(5)))
        used   <- grants.consumeGrant("code")
      } yield assertEquals(used, None)
    }
  }

  database.test("cleaning up deletes every expired grant, over several batches, and no other") { db =>
    db.session.use { s =>
      for {
        time   <- now
        grants <- GrantService.fromSession(s)
        _      <- s.execute(sql"""
               INSERT INTO idmgmt.persisted_grants (key, type, client_id, creation_time, expiration, data)
               SELECT 'old-' || n, 'code', 'client', now(), now() - interval '1 hour', ''
               FROM generate_series(1, 2500) n
             """.command)
        _       <- grants.storeGrant(grant("live", time.plusMinutes(5)))
        deleted <- grants.cleanupExpiredGrants
        left    <- s.unique(sql"SELECT count(*) FROM idmgmt.persisted_grants".query(int8))
      } yield assertEquals((deleted, left), (2500L, 1L))
    }
  }

  database.test("a session is found until it expires") { db =>
    def session(key: String, expires: Option[OffsetDateTime]) =
      CreateServerSideSession(key, "cookie", "subject", None, None, expires, "{}")

    db.session.use { s =>
      for {
        time     <- now
        sessions <- SessionManagementService.fromSession(s)
        _        <- sessions.createSession(session("forever", None))
        _        <- sessions.createSession(session("live", Some(time.plusMinutes(5))))
        _        <- sessions.createSession(session("over", Some(time.minusMinutes(5))))
        found    <- sessions.findSessionsBySubject("subject")
        over     <- sessions.findSession("over")
        deleted  <- sessions.cleanupExpired
      } yield {
        assertEquals(found.map(_.key).toSet, Set("forever", "live"))
        assertEquals(over, None)
        assertEquals(deleted, 1L)
      }
    }
  }

  database.test("signing keys can be stored and read back") { db =>
    db.session.use { s =>
      for {
        keys   <- KeyRepo.fromSession(s)
        stored <- keys.create(CreateSigningKey("k1", 1, Some("sig"), "ES256", false, true, "data"))
        found  <- keys.findByUse("sig")
      } yield assertEquals(found.map(_.id), List(stored.id))
    }
  }

  private val client =
    CreateClient("web", Some("Web"), "oidc", None, true, true, false)

  database.test("registering a client stores its scopes, grant types and redirect URIs") { db =>
    db.session.use { s =>
      for {
        clients <- ClientConfigService.fromSession(s)
        stored  <- clients.registerClient(
                    client,
                    List("openid", "profile", "openid"),
                    List("authorization_code"),
                    Nil
                  )
        repo     <- ClientRepo.fromSession(s)
        scopes   <- repo.listScopes(stored.id)
        grants   <- repo.listGrantTypes(stored.id)
        redirect <- repo.listRedirectUris(stored.id)
      } yield {
        assertEquals(scopes.map(_.scope).toSet, Set("openid", "profile"))
        assertEquals((scopes.size, grants.size, redirect.size), (2, 1, 0))
      }
    }
  }

  database.test("a client with an invalid redirect URI isn't stored at all") { db =>
    db.session.use { s =>
      for {
        clients <- ClientConfigService.fromSession(s)
        tooLong  = "https://example.com/" + "a" * 400
        result  <- clients.registerClient(client, List("openid"), Nil, List(tooLong)).attempt
        found   <- clients.getClient("web")
      } yield {
        assert(
          result.left.exists {
            case SqlState.StringDataRightTruncation(_) => true
            case _                                     => false
          },
          result
        )
        assertEquals(found, None)
      }
    }
  }

}
