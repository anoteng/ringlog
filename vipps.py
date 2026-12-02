"""Minimal Vipps MobilePay client: access token, ePayment and Webhooks.

Each seller uses their own sales-unit keys. Secrets are stored encrypted with
VIPPS_ENC_KEY (a Fernet key in .env). Only the standard library is used for HTTP.
"""

import base64
import hashlib
import hmac
import json
import os
import secrets
import time
import urllib.error
import urllib.parse
import urllib.request

from cryptography.fernet import Fernet, InvalidToken

HOSTS = {"test": "https://apitest.vipps.no", "prod": "https://api.vipps.no"}
SYSTEM_HEADERS = {
    "Vipps-System-Name": "ringlog",
    "Vipps-System-Version": "1",
    "Vipps-System-Plugin-Name": "ringlog-eggsales",
    "Vipps-System-Plugin-Version": "1",
}
EPAYMENT_EVENTS = [
    "epayments.payment.authorized.v1", "epayments.payment.aborted.v1",
    "epayments.payment.expired.v1", "epayments.payment.cancelled.v1",
    "epayments.payment.captured.v1", "epayments.payment.refunded.v1",
    "epayments.payment.terminated.v1",
]
TIMEOUT = 15


class VippsError(Exception):
    def __init__(self, message, status=None, code=None):
        super().__init__(message)
        self.status = status
        self.code = code


# ---------------------------------------------------------------------------
# Secret storage
# ---------------------------------------------------------------------------

def _fernet():
    key = os.environ.get("VIPPS_ENC_KEY")
    if not key:
        raise VippsError("VIPPS_ENC_KEY is not set")
    return Fernet(key.encode())


def encrypt(value):
    return _fernet().encrypt(value.encode()).decode() if value else None


def decrypt(value):
    if not value:
        return ""
    try:
        return _fernet().decrypt(value.encode()).decode()
    except InvalidToken:
        raise VippsError("Stored Vipps key can't be decrypted (VIPPS_ENC_KEY changed?)")


# ---------------------------------------------------------------------------
# Client
# ---------------------------------------------------------------------------

_token_cache = {}  # (env, msn, client_id) -> (token, expires_at); per gunicorn worker


class Client:
    def __init__(self, env, msn, client_id, client_secret, subscription_key):
        self.env = env
        self.base = HOSTS[env]
        self.msn = msn
        self.client_id = client_id
        self.client_secret = client_secret
        self.subscription_key = subscription_key

    @classmethod
    def from_row(cls, row):
        return cls(row["env"], row["msn"], row["client_id"],
                   decrypt(row["client_secret"]), decrypt(row["subscription_key"]))

    # -- HTTP ---------------------------------------------------------------

    def _headers(self, extra=None):
        h = {"Ocp-Apim-Subscription-Key": self.subscription_key,
             "Merchant-Serial-Number": self.msn, **SYSTEM_HEADERS}
        h.update(extra or {})
        return h

    def _request(self, method, path, body=None, headers=None):
        url = self.base + path
        if body is not None:
            data = json.dumps(body).encode()
            headers = {"Content-Type": "application/json", **(headers or {})}
        else:
            data = b"" if method == "POST" else None
            headers = headers or {}
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=TIMEOUT) as resp:
                raw = resp.read()
                return json.loads(raw) if raw else {}
        except urllib.error.HTTPError as e:
            raw = e.read().decode(errors="replace")
            raise VippsError(_describe_error(e.code, raw), status=e.code, code=_error_code(raw))
        except (urllib.error.URLError, TimeoutError) as e:
            raise VippsError(f"Vipps unreachable: {e}")

    def access_token(self):
        key = (self.env, self.msn, self.client_id)
        cached = _token_cache.get(key)
        if cached and cached[1] > time.time() + 60:
            return cached[0]
        r = self._request("POST", "/accesstoken/get", headers=self._headers({
            "client_id": self.client_id, "client_secret": self.client_secret}))
        token = r["access_token"]
        _token_cache[key] = (token, time.time() + int(r.get("expires_in") or 3600))
        return token

    def _api(self, method, path, body=None, idempotent=False):
        h = self._headers({"Authorization": f"Bearer {self.access_token()}"})
        if idempotent:
            h["Idempotency-Key"] = secrets.token_hex(16)
        return self._request(method, path, body=body, headers=h)

    # -- ePayment -----------------------------------------------------------

    def create_payment(self, reference, amount, description, return_url):
        return self._api("POST", "/epayment/v1/payments", {
            "amount": {"currency": "NOK", "value": int(amount)},
            "paymentMethod": {"type": "WALLET"},
            "reference": reference,
            "returnUrl": return_url,
            "userFlow": "WEB_REDIRECT",
            "paymentDescription": description[:100],
        }, idempotent=True)

    def get_payment(self, reference):
        return self._api("GET", f"/epayment/v1/payments/{urllib.parse.quote(reference)}")

    def capture(self, reference, amount):
        return self._api("POST", f"/epayment/v1/payments/{urllib.parse.quote(reference)}/capture",
                         {"modificationAmount": {"currency": "NOK", "value": int(amount)}}, idempotent=True)

    def cancel(self, reference):
        return self._api("POST", f"/epayment/v1/payments/{urllib.parse.quote(reference)}/cancel",
                         idempotent=True)

    def refund(self, reference, amount):
        return self._api("POST", f"/epayment/v1/payments/{urllib.parse.quote(reference)}/refund",
                         {"modificationAmount": {"currency": "NOK", "value": int(amount)}}, idempotent=True)

    # -- Webhooks -----------------------------------------------------------

    def list_webhooks(self):
        return self._api("GET", "/webhooks/v1/webhooks").get("webhooks", [])

    def register_webhook(self, url, events=EPAYMENT_EVENTS):
        return self._api("POST", "/webhooks/v1/webhooks", {"url": url, "events": events})

    def delete_webhook(self, webhook_id):
        self._api("DELETE", f"/webhooks/v1/webhooks/{urllib.parse.quote(webhook_id)}")


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------

def _error_code(raw):
    try:
        d = json.loads(raw)
    except ValueError:
        return None
    for x in d.get("extraDetails") or []:
        if x.get("name") == "ErrorCode":
            return x.get("reason")
    return None


def _describe_error(status, raw):
    try:
        d = json.loads(raw)
        msg = d.get("detail") or d.get("title") or d.get("error_description") or d.get("error") or d.get("message")
    except ValueError:
        msg = raw[:200]
    return f"Vipps {status}: {msg or 'error'}"


def verify_webhook(secret, method, path_and_query, host, headers, body):
    """Check the HMAC signature Vipps puts on webhook calls."""
    date = headers.get("x-ms-date", "")
    content_hash = headers.get("x-ms-content-sha256", "")
    auth = headers.get("Authorization", "")
    expected_hash = base64.b64encode(hashlib.sha256(body).digest()).decode()
    if not hmac.compare_digest(expected_hash, content_hash):
        return False
    signed = f"{method}\n{path_and_query}\n{date};{host};{content_hash}"
    sig = base64.b64encode(hmac.new(secret.encode(), signed.encode(), hashlib.sha256).digest()).decode()
    given = auth.split("Signature=", 1)[1] if "Signature=" in auth else ""
    return hmac.compare_digest(sig, given)


def aggregates(payment):
    agg = payment.get("aggregate") or {}
    get = lambda k: int((agg.get(k) or {}).get("value") or 0)
    return {"state": payment.get("state"), "authorized": get("authorizedAmount"),
            "captured": get("capturedAmount"), "cancelled": get("cancelledAmount"),
            "refunded": get("refundedAmount")}
