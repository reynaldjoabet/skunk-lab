package idmgmt.db

import idmgmt.domain.*
import skunk.*
import skunk.codec.all.*

object Codecs {

  // Skunk compares a column's full type, so each decoder needs the declared length: a varchar(200)
  // column doesn't match `text`, and the statement is refused when it is prepared.

  // ── Main entity decoders ───────────────────────────────────────────

  val apiResource: Decoder[ApiResource] =
    (int4 *: varchar(200) *: varchar(200).opt *: varchar(1000).opt *:
      bool *: bool *: bool *: varchar(100).opt *:
      timestamptz *: timestamptz.opt *: timestamptz.opt *: bool).to[ApiResource]

  val client: Decoder[Client] =
    (int4 *: varchar(200) *: varchar(200).opt *: varchar(200) *: bool *: varchar(
      1000
    ).opt *: varchar(2000).opt *: varchar(2000).opt *:
      bool *: bool *: bool *: bool *: bool *:
      int4 *: int4 *: int4 *:
      int4 *: int4 *: int4 *: int4 *:
      int4.opt *: int4.opt *: bool.opt *:
      bool *: int4 *: interval *:
      varchar(2000).opt *: int4.opt *: bool *:
      timestamptz *: timestamptz.opt *: timestamptz.opt *: bool).to[Client]

  val apiScope: Decoder[ApiScope] =
    (int4 *: varchar(200) *: varchar(200).opt *: varchar(1000).opt *:
      bool *: bool *: bool *: bool *:
      timestamptz *: timestamptz.opt *: timestamptz.opt *: bool).to[ApiScope]

  val identityResource: Decoder[IdentityResource] =
    (int4 *: varchar(200) *: varchar(200).opt *: varchar(1000).opt *:
      bool *: bool *: bool *: bool *:
      timestamptz *: timestamptz.opt *: bool).to[IdentityResource]

  val identityProvider: Decoder[IdentityProvider] =
    (int4 *: varchar(200) *: varchar(200).opt *: bool *:
      varchar(20) *: text.opt *:
      timestamptz *: timestamptz.opt *: timestamptz.opt *: bool).to[IdentityProvider]

  // ── Client child decoders ──────────────────────────────────────────

  val clientScope: Decoder[ClientScope] =
    (int4 *: varchar(200) *: int4).to[ClientScope]

  val clientRedirectUri: Decoder[ClientRedirectUri] =
    (int4 *: varchar(400) *: int4).to[ClientRedirectUri]

  val clientPostLogoutRedirectUri: Decoder[ClientPostLogoutRedirectUri] =
    (int4 *: varchar(400) *: int4).to[ClientPostLogoutRedirectUri]

  val clientGrantType: Decoder[ClientGrantType] =
    (int4 *: varchar(250) *: int4).to[ClientGrantType]

  val clientSecret: Decoder[ClientSecret] =
    (int4 *: varchar(4000) *: varchar(2000).opt *: timestamptz.opt *:
      varchar(250) *: timestamptz *: int4).to[ClientSecret]

  val clientClaim: Decoder[ClientClaim] =
    (int4 *: varchar(250) *: varchar(250) *: int4).to[ClientClaim]

  val clientCorsOrigin: Decoder[ClientCorsOrigin] =
    (int4 *: varchar(150) *: int4).to[ClientCorsOrigin]

  val clientIdpRestriction: Decoder[ClientIdpRestriction] =
    (int4 *: varchar(200) *: int4).to[ClientIdpRestriction]

  val clientProperty: Decoder[ClientProperty] =
    (int4 *: varchar(250) *: varchar(2000) *: int4).to[ClientProperty]

  // ── API Resource child decoders ────────────────────────────────────

  val apiResourceScope: Decoder[ApiResourceScope] =
    (int4 *: varchar(200) *: int4).to[ApiResourceScope]

  val apiResourceClaim: Decoder[ApiResourceClaim] =
    (int4 *: varchar(200) *: int4).to[ApiResourceClaim]

  val apiResourceSecret: Decoder[ApiResourceSecret] =
    (int4 *: varchar(4000) *: varchar(1000).opt *: timestamptz.opt *:
      varchar(250) *: timestamptz *: int4).to[ApiResourceSecret]

  val apiResourceProperty: Decoder[ApiResourceProperty] =
    (int4 *: varchar(250) *: varchar(2000) *: int4).to[ApiResourceProperty]

  // ── API Scope child decoders ───────────────────────────────────────

  val apiScopeClaim: Decoder[ApiScopeClaim] =
    (int4 *: varchar(200) *: int4).to[ApiScopeClaim]

  val apiScopeProperty: Decoder[ApiScopeProperty] =
    (int4 *: varchar(250) *: varchar(2000) *: int4).to[ApiScopeProperty]

  // ── Identity Resource child decoders ───────────────────────────────

  val identityResourceClaim: Decoder[IdentityResourceClaim] =
    (int4 *: varchar(200) *: int4).to[IdentityResourceClaim]

  val identityResourceProperty: Decoder[IdentityResourceProperty] =
    (int4 *: varchar(250) *: varchar(2000) *: int4).to[IdentityResourceProperty]

  // ── Operational entity decoders (idmgmt schema) ────────────────────

  val deviceCode: Decoder[DeviceCode] =
    (varchar(200) *: varchar(200) *: varchar(200).opt *: varchar(100).opt *:
      varchar(200) *: varchar(200).opt *:
      timestamptz *: timestamptz *: varchar(50000)).to[DeviceCode]

  val signingKey: Decoder[SigningKey] =
    (text *: int4 *: timestamptz *: text.opt *:
      varchar(100) *: bool *: bool *: text).to[SigningKey]

  val persistedGrant: Decoder[PersistedGrant] =
    (int8 *: varchar(200).opt *: varchar(50) *: varchar(200).opt *: varchar(100).opt *:
      varchar(200) *: varchar(200).opt *:
      timestamptz *: timestamptz.opt *: timestamptz.opt *: varchar(50000)).to[PersistedGrant]

  val pushedAuthorizationRequest: Decoder[PushedAuthorizationRequest] =
    (int8 *: varchar(64) *: timestamptz *: text).to[PushedAuthorizationRequest]

  val serverSideSession: Decoder[ServerSideSession] =
    (int8 *: varchar(100) *: varchar(100) *: varchar(100) *: varchar(100).opt *: varchar(100).opt *:
      timestamptz *: timestamptz *: timestamptz.opt *: text).to[ServerSideSession]

}
