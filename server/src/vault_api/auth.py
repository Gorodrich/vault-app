"""Cloudflare Access が付ける Cf-Access-Jwt-Assertion を確かめる（requirements 3.1）。

Cloudflare 公式は「オリジンでも検証すべき」としている:
https://developers.cloudflare.com/cloudflare-one/access-controls/applications/http-apps/authorization-cookie/validating-json/
鍵は <チームのドメイン>/cdn-cgi/access/certs から、JWT の kid に合うものを選ぶ（PyJWKClient が kid で選び、鍵を覚えておく）。
"""
from __future__ import annotations

import jwt
from fastapi import HTTPException, Request

from .config import Settings


class AccessVerifier:
    def __init__(self, settings: Settings):
        self.settings = settings
        self.client = None
        if not settings.auth_disabled:
            if not settings.team_domain or not settings.aud:
                raise RuntimeError("VAULT_API_TEAM_DOMAIN と VAULT_API_AUD を設定する（開発だけなら VAULT_API_AUTH_DISABLED=1）")
            self.client = jwt.PyJWKClient(f"{settings.team_domain}/cdn-cgi/access/certs", cache_keys=True)

    def __call__(self, request: Request) -> None:
        if self.settings.auth_disabled:
            return
        token = request.headers.get("Cf-Access-Jwt-Assertion")
        if not token:
            raise HTTPException(403, "Cf-Access-Jwt-Assertion がありません")
        try:
            key = self.client.get_signing_key_from_jwt(token)
            jwt.decode(
                token,
                key=key.key,
                audience=self.settings.aud,
                issuer=self.settings.team_domain,
                algorithms=["RS256"],
                options={"require": ["exp", "iss", "aud"]},   # nbf は付いていれば PyJWT が確かめる
            )
        except jwt.PyJWTError as e:
            raise HTTPException(403, f"Access の JWT が無効です: {type(e).__name__}") from None
