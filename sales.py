"""Egg sales: stock pools, products and a public waiting list.

A *pool* is a stock of saleable eggs (e.g. duck eggs) fed by one or more flocks.
*Products* are pack sizes sold from a pool. Customers join the waiting list on a
public page (/egg/<username>) and confirm by email; the seller marks orders as
ready (eggs are taken from stock), delivered or cancelled.
"""

import json
import math
import os
import re
import secrets
from datetime import date, datetime, timedelta

import pymysql
from flask import Blueprint, render_template, request, redirect, url_for, g, flash, jsonify, abort
from flask_babel import gettext as _, force_locale, format_date, get_locale

import app as core
import vipps

bp = Blueprint("sales", __name__)

BASE_URL = os.environ.get("BASE_URL", "https://ringlog.no").rstrip("/")

OPEN_STATUSES = ("waiting", "ready")
MAX_PACKS = 20
ORDERS_PER_IP_PER_HOUR = 5
OPEN_ORDERS_PER_EMAIL = 3
UNCONFIRMED_TTL_HOURS = 48
# Sites whose own order form may post to /egg/<username>/api/order (space-separated origins)
ORDER_ORIGINS = os.environ.get("ORDER_ORIGINS", "https://egg.noteng.no").split()
LANG_NAMES = {"nb": "Norsk", "en": "English", "nl": "Nederlands"}
RATE_DAYS = 14
HISTORY_DAYS = 30

# (from, to) pairs a seller may apply; customers may only cancel.
TRANSITIONS = {
    ("unconfirmed", "waiting"), ("unconfirmed", "cancelled"),
    ("waiting", "ready"), ("waiting", "delivered"), ("waiting", "cancelled"),
    ("ready", "waiting"), ("ready", "delivered"), ("ready", "cancelled"),
    ("delivered", "ready"),
}
TAKES_STOCK = {("waiting", "ready"), ("waiting", "delivered")}
RETURNS_STOCK = {("ready", "waiting"), ("ready", "cancelled")}


class SalesError(Exception):
    """A message for the user. `field` names the form field at fault, `code` the HTTP status
    used by the public order API."""
    def __init__(self, message, field=None, code=400):
        super().__init__(message)
        self.field, self.code = field, code


# ---------------------------------------------------------------------------
# Formatting helpers
# ---------------------------------------------------------------------------

def parse_kr(value):
    """'45', '45,50' or '45.5' kroner -> øre (int), or None if blank/invalid."""
    value = (value or "").strip().replace(" ", "").replace(",", ".")
    if not value:
        return None
    try:
        ore = round(float(value) * 100)
    except ValueError:
        return None
    return ore if ore >= 0 else None


def fmt_kr(ore):
    if ore is None:
        return ""
    kr, rest = divmod(int(ore), 100)
    return f"{kr} kr" if rest == 0 else f"{kr},{rest:02d} kr"


def kr_input(ore):
    """Øre -> value for a form field ('45' or '45,50')."""
    return "" if ore is None else fmt_kr(ore)[:-3]


@bp.app_template_filter("kr")
def _kr_filter(ore):
    return fmt_kr(ore)


def fmt_est(d):
    if d is None:
        return _("unknown")
    if d <= date.today():
        return _("now")
    return _("week %(week)d (about %(date)s)", week=d.isocalendar()[1], date=format_date(d, "d. MMM"))


@bp.app_template_filter("est")
def _est_filter(d):
    return fmt_est(d)


def public_url(username):
    return f"{BASE_URL}/egg/{username}"


def order_url(token):
    return f"{BASE_URL}/egg/o/{token}"


# Seller-written texts (intro, pool and product names) have an optional <field>_i18n column
# with translations as JSON; the base field covers languages without one.

def translations(row, field):
    try:
        d = json.loads(row.get(field + "_i18n") or "{}")
    except ValueError:
        return {}
    return d if isinstance(d, dict) else {}


@bp.app_template_filter("tr")
def tr(row, field):
    """row[field] in the current language."""
    return translations(row, field).get(str(get_locale())) or row[field]


def merge_translations(row, field, form, prefix, maxlen):
    """JSON for <field>_i18n after applying form fields <prefix>_<lang>; absent ones are kept."""
    d = translations(row, field)
    for lang in core.SUPPORTED_LANGS:
        if f"{prefix}_{lang}" in form:
            d[lang] = _clean(form[f"{prefix}_{lang}"], maxlen)
    d = {k: v for k, v in d.items() if v}
    return json.dumps(d, ensure_ascii=False) if d else None


# ---------------------------------------------------------------------------
# Data access
# ---------------------------------------------------------------------------

def settings_for(user_id):
    row = core.get_db().execute("SELECT * FROM sales_settings WHERE user_id=?", (user_id,)).fetchone()
    return row or {"user_id": user_id, "enabled": 0, "shop_name": None, "intro": None, "intro_i18n": None,
                   "contact_info": None, "notify": 1, "vipps_allowed": 0,
                   "mail_failed_at": None, "mail_error": None,
                   **{k: None for k in COMPANY_FIELDS}}


COMPANY_FIELDS = {"legal_name": 150, "org_number": 20, "address": 300, "phone": 30,
                  "contact_email": 254, "terms": 20000}


def save_settings(user_id, **fields):
    s = dict(settings_for(user_id))
    s.update(fields)
    cols = ["enabled", "shop_name", "intro", "intro_i18n", "contact_info", "notify", *COMPANY_FIELDS]
    vals = [1 if s["enabled"] else 0, s["shop_name"] or None, s["intro"] or None, s["intro_i18n"] or None,
            s["contact_info"] or None, 1 if s["notify"] else 0, *[s[k] or None for k in COMPANY_FIELDS]]
    db = core.get_db()
    db.execute(
        f"""INSERT INTO sales_settings (user_id, {", ".join(cols)}) VALUES ({", ".join("?" * (len(cols) + 1))})
            ON DUPLICATE KEY UPDATE {", ".join(f"{c}=VALUES({c})" for c in cols)}""",
        (user_id, *vals)
    )
    db.commit()


def pools_for(user_id, active_only=False):
    """Pools with their products and linked flock ids."""
    db = core.get_db()
    pools = db.execute("SELECT * FROM sales_pools WHERE user_id=? ORDER BY id", (user_id,)).fetchall()
    for p in pools:
        p["flock_ids"] = [r["flock_id"] for r in db.execute(
            "SELECT flock_id FROM sales_pool_flocks WHERE pool_id=?", (p["id"],)).fetchall()]
        q = "SELECT * FROM sales_products WHERE pool_id=?"
        if active_only:
            q += " AND active=1"
        p["products"] = db.execute(q + " ORDER BY pack_size, id", (p["id"],)).fetchall()
    return pools


def own_pool(pool_id, user_id, lock=False):
    return core.get_db().execute(
        "SELECT * FROM sales_pools WHERE id=? AND user_id=?" + (" FOR UPDATE" if lock else ""),
        (pool_id, user_id)
    ).fetchone()


def own_product(product_id, user_id):
    return core.get_db().execute(
        """SELECT pr.* FROM sales_products pr JOIN sales_pools p ON p.id = pr.pool_id
           WHERE pr.id=? AND p.user_id=?""",
        (product_id, user_id)
    ).fetchone()


ORDER_SELECT = """
    SELECT o.*, pr.name AS product_name, pr.name_i18n AS product_name_i18n, pr.pack_size, pr.pool_id, p.name AS pool_name
    FROM sales_orders o
    JOIN sales_products pr ON pr.id = o.product_id
    JOIN sales_pools p ON p.id = pr.pool_id
"""


def own_order(order_id, user_id):
    return core.get_db().execute(ORDER_SELECT + " WHERE o.id=? AND o.seller_id=?",
                                 (order_id, user_id)).fetchone()


def orders_for(seller_id):
    """Open orders plus recently delivered/cancelled ones."""
    return core.get_db().execute(
        ORDER_SELECT + """
        WHERE o.seller_id=? AND (o.status IN ('waiting','ready')
              OR (o.status IN ('delivered','cancelled')
                  AND COALESCE(o.delivered_at, o.cancelled_at) > NOW() - INTERVAL ? DAY))
        ORDER BY o.queued_at, o.id""",
        (seller_id, HISTORY_DAYS)
    ).fetchall()


def flocks_for_pools(user_id):
    """Flocks a seller can link to a pool: own flocks and flocks shared with them."""
    own = core.user_flocks(user_id)
    shared = core.shared_flocks_for(user_id)
    return [{"id": f["id"], "name": f["name"]} for f in own] + \
           [{"id": f["id"], "name": f"{f['name']} ({f['username']})"} for f in shared]


# ---------------------------------------------------------------------------
# Production rate, stock suggestions and estimates
# ---------------------------------------------------------------------------

def daily_rate(pool):
    """Saleable eggs per day: average of logged days in the last RATE_DAYS, per flock, summed."""
    if not pool["flock_ids"]:
        return 0.0
    marks = ",".join("?" * len(pool["flock_ids"]))
    rows = core.get_db().execute(
        f"""SELECT flock_id, SUM(eggs_collected) AS eggs, COUNT(*) AS days
            FROM flock_log
            WHERE flock_id IN ({marks}) AND eggs_collected IS NOT NULL
              AND log_date > CURDATE() - INTERVAL ? DAY
            GROUP BY flock_id""",
        (*pool["flock_ids"], RATE_DAYS)
    ).fetchall()
    per_day = sum(float(r["eggs"]) / r["days"] for r in rows if r["days"])
    return per_day * pool["saleable_pct"] / 100


def suggested_add(pool):
    """Saleable share of eggs logged since the last stock addition (or the last 7 days)."""
    if not pool["flock_ids"]:
        return 0
    db = core.get_db()
    last = db.execute(
        "SELECT MAX(created_at) AS t FROM sales_stock_log WHERE pool_id=? AND reason='add'",
        (pool["id"],)
    ).fetchone()["t"]
    since = last.date() if last else date.today() - timedelta(days=7)
    marks = ",".join("?" * len(pool["flock_ids"]))
    eggs = db.execute(
        f"""SELECT COALESCE(SUM(eggs_collected), 0) AS n FROM flock_log
            WHERE flock_id IN ({marks}) AND log_date > ?""",
        (*pool["flock_ids"], since)
    ).fetchone()["n"]
    return int(int(eggs) * pool["saleable_pct"] / 100)


def queue_info(pools, orders):
    """{order_id: {"position": n, "est": date|None}} for waiting orders, FIFO per pool."""
    info = {}
    today = date.today()
    for p in pools:
        rate = p.get("rate")
        if rate is None:
            rate = p["rate"] = daily_rate(p)
        cumulative = 0
        position = 0
        for o in orders:
            if o["pool_id"] != p["id"] or o["status"] != "waiting":
                continue
            position += 1
            cumulative += o["eggs"]
            shortfall = cumulative - max(p["stock"], 0)
            if shortfall <= 0:
                est = today
            elif rate > 0:
                est = today + timedelta(days=math.ceil(shortfall / rate))
            else:
                est = None
            info[o["id"]] = {"position": position, "est": o["est_override"] or est}
    return info


def order_queue_info(order):
    """Queue position and estimate for a single order (public status page)."""
    pools = [p for p in pools_for(order["seller_id"]) if p["id"] == order["pool_id"]]
    orders = core.get_db().execute(
        ORDER_SELECT + " WHERE p.id=? AND o.status='waiting' ORDER BY o.queued_at, o.id",
        (order["pool_id"],)
    ).fetchall()
    return queue_info(pools, orders).get(order["id"], {"position": None, "est": order["est_override"]})


# ---------------------------------------------------------------------------
# Stock and order changes
# ---------------------------------------------------------------------------

def _log_stock(pool_id, delta, reason, order_id=None):
    db = core.get_db()
    db.execute("UPDATE sales_pools SET stock = stock + ? WHERE id=?", (delta, pool_id))
    db.execute("INSERT INTO sales_stock_log (pool_id, delta, reason, order_id) VALUES (?,?,?,?)",
               (pool_id, delta, reason, order_id))


def adjust_stock(pool_id, user_id, delta=None, set_to=None):
    pool = own_pool(pool_id, user_id, lock=True)
    if not pool:
        raise SalesError(_("Not found."))
    if set_to is not None:
        delta, reason = set_to - pool["stock"], "adjust"
    else:
        reason = "add" if delta > 0 else "adjust"
    if delta:
        _log_stock(pool_id, delta, reason)
    core.get_db().commit()


def create_order(seller_id, product, quantity, returns_packaging, name, email, phone,
                 delivery, delivery_note, customer_note, source, lang, ip=None, seller_note=None):
    status = "unconfirmed" if source == "web" else "waiting"
    returns_packaging = bool(returns_packaging) and product["price_return"] is not None
    unit_price = product["price_return"] if returns_packaging else product["price"]
    token = secrets.token_urlsafe(32)
    db = core.get_db()
    db.execute(
        """INSERT INTO sales_orders
           (seller_id, product_id, quantity, eggs, returns_packaging, unit_price,
            customer_name, customer_email, customer_phone, delivery, delivery_note,
            customer_note, seller_note, status, token, lang, source, ip, queued_at)
           VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?, IF(?='waiting', NOW(), NULL))""",
        (seller_id, product["id"], quantity, quantity * product["pack_size"],
         1 if returns_packaging else 0, unit_price, name, email or None, phone or None,
         delivery, delivery_note or None, customer_note or None, seller_note or None,
         status, token, lang, source, ip, status)
    )
    order_id = db.execute("SELECT LAST_INSERT_ID() AS id").fetchone()["id"]
    db.commit()
    return own_order(order_id, seller_id)


def change_status(order, new, by_customer=False):
    """Apply a status change, moving stock as needed, and send notification emails."""
    old = order["status"]
    if old == new:
        return order
    if (old, new) not in TRANSITIONS or (by_customer and new != "cancelled"):
        raise SalesError(_("That status change isn't possible."))
    db = core.get_db()
    pool = db.execute("SELECT * FROM sales_pools WHERE id=? FOR UPDATE", (order["pool_id"],)).fetchone()
    current = db.execute("SELECT * FROM sales_orders WHERE id=? FOR UPDATE", (order["id"],)).fetchone()
    if current["status"] != old:  # changed by someone else meanwhile (e.g. double click)
        db.commit()
        raise SalesError(_("The order was changed in the meantime. Reload and try again."))
    if (current["vipps_ref"] and new in ("delivered", "waiting", "cancelled")
            and current["vipps_state"] not in FINAL_EMPTY_STATES
            and not _stale_test_payment(current)):
        try:
            _settle_payment({**order, **current}, new)
        except (vipps.VippsError, SalesError) as e:
            db.rollback()
            core.app.logger.warning("vipps settle order %s -> %s failed: %s", order["id"], new, e)
            raise SalesError(_("Vipps: %(error)s. The order was not changed.", error=str(e)))
    if (old, new) in TAKES_STOCK:
        if pool["stock"] < order["eggs"]:
            db.commit()
            raise SalesError(_("Not enough eggs in stock: %(eggs)d needed, %(stock)d available.",
                               eggs=order["eggs"], stock=pool["stock"]))
        _log_stock(pool["id"], -order["eggs"], "ready", order["id"])
    elif (old, new) in RETURNS_STOCK:
        _log_stock(pool["id"], order["eggs"], "unready", order["id"])

    sets = ["status=?"]
    if new == "waiting" and old == "unconfirmed":
        sets.append("queued_at=NOW()")
    if new == "ready":
        sets += ["ready_at=NOW()", "delivered_at=NULL"]
    if new == "delivered":
        sets.append("delivered_at=NOW()")
        if old == "waiting":
            sets.append("ready_at=NOW()")
    if new == "cancelled":
        sets.append("cancelled_at=NOW()")
    db.execute(f"UPDATE sales_orders SET {', '.join(sets)} WHERE id=?", (new, order["id"]))
    db.commit()

    updated = own_order(order["id"], order["seller_id"])
    _notify(updated, old, new, by_customer)
    return updated


def returns_price(order, product, returns):
    """Unit price after switching the packaging-return option. Keeps the price agreed at
    order time and only applies the product's current return discount, so later price
    changes don't affect orders already in the queue."""
    if returns == bool(order["returns_packaging"]):
        return order["unit_price"]
    if product["price_return"] is None:  # return option removed since the order was placed
        return product["price"]
    discount = product["price"] - product["price_return"]
    return max(order["unit_price"] + (-discount if returns else discount), 0)


def set_returns_packaging(order, returns):
    product = core.get_db().execute("SELECT * FROM sales_products WHERE id=?",
                                    (order["product_id"],)).fetchone()
    returns = bool(returns) and product["price_return"] is not None
    if returns == bool(order["returns_packaging"]):
        return  # unchanged: keep the agreed price
    core.get_db().execute("UPDATE sales_orders SET returns_packaging=?, unit_price=? WHERE id=?",
                          (1 if returns else 0, returns_price(order, product, returns), order["id"]))


EDITABLE_ITEMS = ("unconfirmed", "waiting", "ready")


def _payment_open(o):
    """True while a Vipps payment is started or holds a reservation, so the amount is fixed."""
    return bool(o["vipps_ref"]) and pay_status(o) in ("pending", "reserved") \
        and not _stale_test_payment(o)


def update_order(order, src, partial=False):
    """Edit an order from a form or JSON dict. With partial=True only keys present in src
    are changed (API PATCH); otherwise every editable field is taken from src (web form).
    Product, quantity and packaging can be changed until the order is delivered; stock
    already taken for a ready order is moved accordingly."""
    db = core.get_db()
    has = (lambda k: k in src) if partial else (lambda k: True)
    o = db.execute("SELECT * FROM sales_orders WHERE id=? FOR UPDATE", (order["id"],)).fetchone()
    if not o:
        db.commit()
        raise SalesError(_("Not found."))
    sets, args = [], []

    def put(col, val):
        sets.append(f"{col}=?")
        args.append(val)

    # Product, quantity and packaging (affect price and stock)
    product = None
    try:
        product_id = int(src.get("product_id") or 0) if has("product_id") else o["product_id"]
        quantity = int(src.get("quantity") or 0) if has("quantity") else o["quantity"]
    except (TypeError, ValueError):
        db.commit()
        raise SalesError(_("Choose a product and quantity."))
    if not partial or has("returns_packaging"):
        returns = src.get("returns_packaging") in (True, "1", "on", "true", 1)
    else:
        returns = bool(o["returns_packaging"])
    if product_id != o["product_id"] or quantity != o["quantity"] \
            or returns != bool(o["returns_packaging"]):
        if o["status"] not in EDITABLE_ITEMS:
            db.commit()
            raise SalesError(_("Delivered or cancelled orders can't be changed."))
        if _payment_open(o):
            db.commit()
            raise SalesError(_("A Vipps payment has been started for this order. "
                               "Set it back to waiting first, which releases the payment."))
        product = own_product(product_id, o["seller_id"])
        if not product or (not product["active"] and product_id != o["product_id"]):
            db.commit()
            raise SalesError(_("Choose a product and quantity."))
        if not 1 <= quantity <= MAX_PACKS:
            db.commit()
            raise SalesError(_("Quantity must be between 1 and %(max)d.", max=MAX_PACKS))
        returns = returns and product["price_return"] is not None
        eggs = quantity * product["pack_size"]
        if product_id != o["product_id"]:
            price = product["price_return"] if returns else product["price"]
        else:  # same product: keep the agreed price, adjusting only for packaging return
            price = returns_price(o, product, returns)
        if o["status"] == "ready":
            old_pool = db.execute("SELECT pool_id FROM sales_products WHERE id=?",
                                  (o["product_id"],)).fetchone()["pool_id"]
            new_pool = product["pool_id"]
            pools = {r["id"]: r for r in db.execute(
                "SELECT * FROM sales_pools WHERE id IN (?, ?) ORDER BY id FOR UPDATE",
                (old_pool, new_pool)).fetchall()}
            need = eggs - (o["eggs"] if new_pool == old_pool else 0)
            if need > pools[new_pool]["stock"]:
                db.commit()
                raise SalesError(_("Not enough eggs in stock: %(eggs)d needed, %(stock)d available.",
                                   eggs=need, stock=pools[new_pool]["stock"]))
            if new_pool == old_pool:
                if eggs != o["eggs"]:
                    _log_stock(new_pool, o["eggs"] - eggs, "adjust", o["id"])
            else:
                _log_stock(old_pool, o["eggs"], "unready", o["id"])
                _log_stock(new_pool, -eggs, "ready", o["id"])
        put("product_id", product_id)
        put("quantity", quantity)
        put("eggs", eggs)
        put("returns_packaging", 1 if returns else 0)
        put("unit_price", price)

    # Customer details and notes
    if has("customer_name"):
        name = _clean(src.get("customer_name"), 100)
        if not name:
            db.commit()
            raise SalesError(_("Name is required."))
        put("customer_name", name)
    if has("customer_email"):
        email = _clean(src.get("customer_email"), 254)
        if email and not EMAIL_RE.match(email):
            db.commit()
            raise SalesError(_("Enter a valid email address."))
        if not email and o["source"] == "web":
            email = o["customer_email"]  # the customer's own link and receipts depend on it
        put("customer_email", email or None)
    if has("customer_phone"):
        put("customer_phone", _clean(src.get("customer_phone"), 30) or None)
    if has("delivery"):
        put("delivery", "meet" if src.get("delivery") == "meet" else "pickup")
    if has("delivery_note"):
        put("delivery_note", _clean(src.get("delivery_note"), 500) or None)
    if has("seller_note"):
        put("seller_note", _clean(src.get("seller_note"), 2000) or None)
    if has("est_override"):
        est = src.get("est_override") or None
        try:
            est = date.fromisoformat(est) if est else None
        except (TypeError, ValueError):
            db.commit()
            raise SalesError(_("Invalid date."))
        put("est_override", est)

    if sets:
        db.execute(f"UPDATE sales_orders SET {', '.join(sets)} WHERE id=?", (*args, o["id"]))
    db.commit()
    return own_order(o["id"], o["seller_id"])


def purge_unconfirmed():
    db = core.get_db()
    db.execute("DELETE FROM sales_orders WHERE status='unconfirmed' AND created_at < NOW() - INTERVAL ? HOUR",
               (UNCONFIRMED_TTL_HOURS,))
    db.commit()


# ---------------------------------------------------------------------------
# Email
# ---------------------------------------------------------------------------

def _send(seller_id, to, subject, body):
    """Send an email about one of the seller's orders. Returns False on failure, which is
    recorded so the seller sees a warning; a later successful send clears it."""
    if not to:
        return True
    db = core.get_db()
    try:
        core.send_email(to=to, subject=subject, body=body)
    except Exception as e:  # never let a mail failure break an order change
        core.app.logger.warning("sales email to %s failed: %s", to, e)
        db.execute("""INSERT INTO sales_settings (user_id, mail_failed_at, mail_error) VALUES (?, NOW(), ?)
                      ON DUPLICATE KEY UPDATE mail_failed_at=NOW(), mail_error=VALUES(mail_error)""",
                   (seller_id, str(e)[:200]))
        db.commit()
        return False
    db.execute("UPDATE sales_settings SET mail_failed_at=NULL, mail_error=NULL "
               "WHERE user_id=? AND mail_failed_at IS NOT NULL", (seller_id,))
    db.commit()
    return True


def _order_summary(o):
    lines = [
        f"{o['quantity']} × {tr(o, 'product_name')} — {fmt_kr(o['quantity'] * o['unit_price'])}",
    ]
    if o["returns_packaging"]:
        lines.append(_("Packaging will be returned."))
    lines.append(_("Delivery: %(how)s", how=delivery_label(o["delivery"])) +
                 (f" ({o['delivery_note']})" if o["delivery_note"] else ""))
    return "\n".join(lines)


def delivery_label(value):
    return _("pickup") if value == "pickup" else _("delivery at an agreed place")


# Seller row with "name": the shop name if set, else the username.
SELLER_SELECT = """SELECT u.id, u.username, u.email, u.lang,
                          COALESCE(NULLIF(s.shop_name, ''), u.username) AS name
                   FROM users u LEFT JOIN sales_settings s ON s.user_id=u.id"""


def _seller(o):
    return core.get_db().execute(SELLER_SELECT + " WHERE u.id=?", (o["seller_id"],)).fetchone()


def send_confirmation(o):
    seller = _seller(o)
    with force_locale(o["lang"]):
        return _send(o["seller_id"], o["customer_email"],
              _("Confirm your egg order from %(seller)s", seller=seller["name"]),
              _("Hi %(name)s,\n\nPlease confirm your place on the waiting list by opening this link:\n\n"
                "%(url)s\n\n%(summary)s\n\n"
                "If you didn't place this order, you can ignore this email; it will be deleted in 48 hours.\n\n"
                "— RingLog",
                name=o["customer_name"], url=f"{order_url(o['token'])}/confirm?lang={o['lang']}",
                summary=_order_summary(o)))


def _notify(o, old, new, by_customer):
    seller = _seller(o)
    settings = settings_for(seller["id"])
    if new == "waiting" and old == "unconfirmed" and settings["notify"]:
        with force_locale(seller["lang"] or "en"):
            _send(seller["id"], seller["email"], _("New egg order from %(name)s", name=o["customer_name"]),
                  _("%(name)s joined your waiting list.\n\n%(summary)s\n\n%(url)s",
                    name=o["customer_name"], summary=_order_summary(o), url=f"{BASE_URL}/sales"))
    if new == "cancelled" and by_customer and settings["notify"]:
        with force_locale(seller["lang"] or "en"):
            _send(seller["id"], seller["email"], _("Egg order cancelled by %(name)s", name=o["customer_name"]),
                  _("%(name)s cancelled their order.\n\n%(summary)s",
                    name=o["customer_name"], summary=_order_summary(o)))
    if o["source"] != "web":
        return
    with force_locale(o["lang"]):
        if new == "ready" and old == "waiting":
            contact = settings["contact_info"] or ""
            if pay_client(seller["id"]) and order_amount(o) >= 100:
                contact = (contact + "\n\n" + _(
                    "You can pay with Vipps on the order page. The amount is only reserved, "
                    "and is charged when you receive the eggs.")).strip()
            _send(seller["id"], o["customer_email"], _("Your eggs from %(seller)s are ready", seller=seller["name"]),
                  _("Hi %(name)s,\n\nYour eggs are ready.\n\n%(summary)s\n\n%(contact)s\n\n"
                    "Order status: %(url)s\n\n— RingLog",
                    name=o["customer_name"], summary=_order_summary(o), contact=contact,
                    url=f"{order_url(o['token'])}?lang={o['lang']}"))
        if new == "cancelled" and not by_customer and old != "unconfirmed":
            _send(seller["id"], o["customer_email"], _("Your egg order from %(seller)s was cancelled", seller=seller["name"]),
                  _("Hi %(name)s,\n\n%(seller)s has cancelled your order.\n\n%(summary)s\n\n— RingLog",
                    name=o["customer_name"], seller=seller["name"], summary=_order_summary(o)))


# ---------------------------------------------------------------------------
# Vipps ePayment: the customer reserves when the order is ready; the amount is
# captured when the seller marks it delivered, released if it goes back to the
# queue, and released/refunded if it is cancelled.
# ---------------------------------------------------------------------------

FINAL_EMPTY_STATES = ("ABORTED", "EXPIRED", "TERMINATED")  # nothing to capture/cancel


def webhook_url(user_id):
    return f"{BASE_URL}/egg/vipps/webhook/{user_id}"


def vipps_row(user_id):
    return core.get_db().execute("SELECT * FROM sales_vipps WHERE user_id=?", (user_id,)).fetchone()


def missing_company_info(settings):
    """Labels of the business details Vipps requires on the website that are still empty."""
    labels = {"legal_name": _("Business name"), "org_number": _("Organisation number"),
              "address": _("Address"), "phone": _("Phone"), "contact_email": _("Email address"),
              "terms": _("Terms of sale")}
    return [label for k, label in labels.items() if not (settings.get(k) or "").strip()]


def pay_client(user_id):
    """Client for taking new payments, or None if the seller can't take Vipps payments."""
    settings = settings_for(user_id)
    if not settings["vipps_allowed"] or missing_company_info(settings):
        return None
    row = vipps_row(user_id)
    if not row or not row["pay_enabled"] or not row["verified_at"]:
        return None
    try:
        return vipps.Client.from_row(row)
    except vipps.VippsError:
        return None


def _payment_client(o):
    """Client for handling an existing payment (works even if new payments are turned off)."""
    row = vipps_row(o["seller_id"])
    if not row or row["env"] != o["vipps_env"]:
        raise SalesError(_("The Vipps keys used for this payment are no longer set up. "
                           "Handle the payment in the Vipps portal."))
    return vipps.Client.from_row(row)


def _stale_test_payment(o):
    """A payment made with test keys after the seller switched to production: no real money, skip it."""
    if o["vipps_env"] != "test":
        return False
    row = vipps_row(o["seller_id"])
    return not row or row["env"] != "test"


def order_amount(o):
    return o["quantity"] * o["unit_price"]


def pay_uncaptured(o):
    return max(o["vipps_authorized"] - o["vipps_captured"] - o["vipps_cancelled"], 0)


def pay_status(o):
    """None, or one of pending, reserved, paid, refunded, released, failed."""
    if not o.get("vipps_ref"):
        return None
    if o["vipps_captured"]:
        return "refunded" if o["vipps_refunded"] >= o["vipps_captured"] else "paid"
    if o["vipps_state"] == "AUTHORIZED":
        return "reserved" if pay_uncaptured(o) > 0 else "released"
    if o["vipps_state"] == "CREATED":
        return "pending"
    return "failed"


@bp.app_template_global()
def pay_label(o):
    st = pay_status(o)
    return {
        None: "",
        "pending": _("Vipps payment started"),
        "reserved": _("%(amount)s reserved in Vipps", amount=fmt_kr(pay_uncaptured(o))),
        "paid": _("%(amount)s paid with Vipps", amount=fmt_kr(o["vipps_captured"] - o["vipps_refunded"])),
        "refunded": _("Refunded in Vipps"),
        "released": _("Vipps reservation released"),
        "failed": _("Vipps payment not completed"),
    }[st]


def _store_payment(order_id, agg):
    core.get_db().execute(
        """UPDATE sales_orders SET vipps_state=?, vipps_authorized=?, vipps_captured=?,
                  vipps_cancelled=?, vipps_refunded=? WHERE id=?""",
        (agg["state"], agg["authorized"], agg["captured"], agg["cancelled"], agg["refunded"], order_id))


def refresh_payment(o):
    """Fetch the payment's state from Vipps and store it. Returns the updated order."""
    if not o["vipps_ref"]:
        return o
    agg = vipps.aggregates(_payment_client(o).get_payment(o["vipps_ref"]))
    _store_payment(o["id"], agg)
    core.get_db().commit()
    return own_order(o["id"], o["seller_id"])


def _settle_payment(o, new):
    """Capture, release or refund the order's payment for a status change. Raises on failure."""
    client = _payment_client(o)
    ref = o["vipps_ref"]
    agg = vipps.aggregates(client.get_payment(ref))
    captured_before, take = agg["captured"], 0
    if agg["state"] == "CREATED":
        client.cancel(ref)  # customer is mid-payment: stop it so it can't be authorized later
    elif agg["state"] == "AUTHORIZED":
        uncaptured = agg["authorized"] - agg["captured"] - agg["cancelled"]
        if new == "delivered":
            take = min(max(order_amount(o) - agg["captured"], 0), uncaptured)
            if take > 0:
                client.capture(ref, take)
            if uncaptured - take > 0:
                client.cancel(ref)  # e.g. packaging returned: release the difference
        elif new in ("waiting", "cancelled") and uncaptured > 0:
            client.cancel(ref)
        if new == "cancelled" and agg["captured"] - agg["refunded"] > 0:
            client.refund(ref, agg["captured"] - agg["refunded"])
    final = vipps.aggregates(client.get_payment(ref))
    if take and final["captured"] < captured_before + take:
        raise vipps.VippsError("capture not confirmed")
    _store_payment(o["id"], final)


def save_vipps(user_id, f):
    row = vipps_row(user_id)
    env = "prod" if f.get("env") == "prod" else "test"
    msn = re.sub(r"\D", "", f.get("msn") or "")[:10]
    client_id = _clean(f.get("client_id"), 100)
    secret, sub_key = (f.get("client_secret") or "").strip(), (f.get("subscription_key") or "").strip()
    secret_enc = vipps.encrypt(secret) if secret else (row["client_secret"] if row else None)
    sub_key_enc = vipps.encrypt(sub_key) if sub_key else (row["subscription_key"] if row else None)
    if not (msn and client_id and secret_enc and sub_key_enc):
        raise SalesError(_("Fill in all the Vipps keys."))
    db = core.get_db()
    db.execute(
        """INSERT INTO sales_vipps (user_id, env, msn, client_id, client_secret, subscription_key, pay_enabled)
           VALUES (?,?,?,?,?,?,?)
           ON DUPLICATE KEY UPDATE env=VALUES(env), msn=VALUES(msn), client_id=VALUES(client_id),
               client_secret=VALUES(client_secret), subscription_key=VALUES(subscription_key),
               pay_enabled=VALUES(pay_enabled), verified_at=NULL""",
        (user_id, env, msn, client_id, secret_enc, sub_key_enc, 1 if f.get("pay_enabled") else 0))
    db.commit()
    check_vipps(user_id)


def check_vipps(user_id):
    """Get an access token and (re)register the webhook. Stores the result; raises SalesError on failure."""
    db = core.get_db()
    vipps._token_cache.clear()
    try:
        client = vipps.Client.from_row(vipps_row(user_id))
        client.access_token()
        url = webhook_url(user_id)
        for w in client.list_webhooks():
            if w.get("url") == url:
                client.delete_webhook(w["id"])
        hook = client.register_webhook(url)
    except vipps.VippsError as e:
        db.execute("UPDATE sales_vipps SET verified_at=NULL, last_error=? WHERE user_id=?",
                   (str(e)[:500], user_id))
        db.commit()
        raise SalesError(_("Vipps answered: %(error)s", error=str(e)))
    db.execute("""UPDATE sales_vipps SET verified_at=NOW(), last_error=NULL, webhook_id=?, webhook_secret=?
                  WHERE user_id=?""", (hook["id"], vipps.encrypt(hook["secret"]), user_id))
    db.commit()


def delete_vipps(user_id):
    row = vipps_row(user_id)
    if not row:
        return
    try:
        if row["webhook_id"]:
            vipps.Client.from_row(row).delete_webhook(row["webhook_id"])
    except vipps.VippsError:
        pass
    core.get_db().execute("DELETE FROM sales_vipps WHERE user_id=?", (user_id,))
    core.get_db().commit()


# ---------------------------------------------------------------------------
# Shared form parsing
# ---------------------------------------------------------------------------

EMAIL_RE = re.compile(r"^[^@\s]+@[^@\s]+\.[^@\s]+$")


def _clean(value, maxlen):
    return str(value or "").strip()[:maxlen]


def parse_order_fields(src, seller_id, require_email):
    """Validate order fields from a form or JSON dict. Returns (product, fields) or raises SalesError."""
    try:
        product_id = int(src.get("product_id") or 0)
    except (TypeError, ValueError, OverflowError):
        raise SalesError(_("Choose a product and quantity."), "product_id")
    try:
        quantity = int(src.get("quantity") or 0)
    except (TypeError, ValueError, OverflowError):
        raise SalesError(_("Choose a product and quantity."), "quantity")
    product = own_product(product_id, seller_id)
    if not product or not product["active"]:
        raise SalesError(_("Choose a product and quantity."), "product_id")
    if not 1 <= quantity <= MAX_PACKS:
        raise SalesError(_("Quantity must be between 1 and %(max)d.", max=MAX_PACKS), "quantity")
    name = _clean(src.get("customer_name"), 100)
    email = _clean(src.get("customer_email"), 254)
    phone = _clean(src.get("customer_phone"), 30)
    if not name:
        raise SalesError(_("Name is required."), "customer_name")
    if (require_email or email) and not EMAIL_RE.match(email):
        raise SalesError(_("Enter a valid email address."), "customer_email")
    delivery = "meet" if src.get("delivery") == "meet" else "pickup"
    returns = src.get("returns_packaging") in (True, "1", "on", "true", 1)
    return product, dict(
        quantity=quantity, returns_packaging=returns, name=name, email=email, phone=phone,
        delivery=delivery, delivery_note=_clean(src.get("delivery_note"), 500),
        customer_note=_clean(src.get("customer_note"), 2000),
    )


# ---------------------------------------------------------------------------
# Public pages
# ---------------------------------------------------------------------------

def estimate_for(pool, eggs):
    """Date a new order of `eggs` eggs could be ready, or None if unknown (after add_public_estimates)."""
    shortfall = pool["queue_eggs"] + eggs - max(pool["stock"], 0)
    if shortfall <= 0:
        return date.today()
    return date.today() + timedelta(days=math.ceil(shortfall / pool["rate"])) if pool["rate"] > 0 else None


def add_public_estimates(seller_id, pools):
    """Per pool: queue_orders, queue_eggs, free_eggs (stock not promised to the queue), rate,
    est_new (estimate for a new order of the smallest pack) and per product est_new."""
    waiting = {r["pool_id"]: r for r in core.get_db().execute(
        """SELECT pr.pool_id, COUNT(*) AS orders, SUM(o.eggs) AS eggs
           FROM sales_orders o JOIN sales_products pr ON pr.id=o.product_id
           WHERE o.seller_id=? AND o.status='waiting' GROUP BY pr.pool_id""",
        (seller_id,)).fetchall()}
    for p in pools:
        w = waiting.get(p["id"])
        p["queue_orders"] = w["orders"] if w else 0
        p["queue_eggs"] = int(w["eggs"]) if w else 0
        p["free_eggs"] = max(max(p["stock"], 0) - p["queue_eggs"], 0)
        p["rate"] = daily_rate(p)
        p["product_est"] = {pr["id"]: estimate_for(p, pr["pack_size"]) for pr in p["products"]}
        p["est_new"] = p["product_est"][p["products"][0]["id"]] if p["products"] else None


@bp.route("/egg/<username>/status.json")
def public_status_json(username):
    """Public, read-only stock and waiting-time summary for a shop (same data as the order
    page, plus free stock). No customer data. CORS open so other sites can show it."""
    seller = _public_seller(username)
    pools = [p for p in pools_for(seller["id"], active_only=True) if p["products"]]
    add_public_estimates(seller["id"], pools)
    resp = jsonify({
        "shop": seller["name"],
        "order_url": public_url(seller["username"]),
        "updated_at": datetime.now().astimezone().isoformat(timespec="seconds"),
        "pools": [{
            "id": p["id"],
            "name": p["name"],
            "names": translations(p, "name"),
            "free_eggs": p["free_eggs"],
            "queue_orders": p["queue_orders"],
            "queue_eggs": p["queue_eggs"],
            "eggs_per_day": round(p["rate"], 1),
            "est_new_order": _iso(p["est_new"]),
            "products": [{
                "id": pr["id"], "name": pr["name"], "names": translations(pr, "name"),
                "pack_size": pr["pack_size"],
                "price": pr["price"] / 100,
                "price_return": pr["price_return"] / 100 if pr["price_return"] is not None else None,
                "est_new_order": _iso(p["product_est"][pr["id"]]),
            } for pr in p["products"]],
        } for p in pools],
    })
    resp.headers["Access-Control-Allow-Origin"] = "*"
    resp.headers["Cache-Control"] = "public, max-age=300"
    return resp


def _public_seller(username):
    seller = core.get_db().execute(SELLER_SELECT + " WHERE u.username=?", (username,)).fetchone()
    if not seller or not settings_for(seller["id"])["enabled"]:
        abort(404)
    return seller


def place_web_order(seller, src):
    """Create an unconfirmed order from a customer's form or JSON and email the confirmation
    link, in the current language. Raises SalesError."""
    db = core.get_db()
    ip = core._client_ip()
    purge_unconfirmed()
    recent = db.execute(
        "SELECT COUNT(*) AS n FROM sales_orders WHERE ip=? AND created_at > NOW() - INTERVAL 1 HOUR",
        (ip,)).fetchone()["n"]
    if recent >= ORDERS_PER_IP_PER_HOUR:
        raise SalesError(_("Too many orders from your network. Please try again later."), code=429)
    product, f = parse_order_fields(src, seller["id"], require_email=True)
    open_orders = db.execute(
        """SELECT COUNT(*) AS n FROM sales_orders
           WHERE seller_id=? AND customer_email=? AND status IN ('unconfirmed','waiting','ready')""",
        (seller["id"], f["email"])).fetchone()["n"]
    if open_orders >= OPEN_ORDERS_PER_EMAIL:
        raise SalesError(_("You already have %(n)d open orders with this seller.", n=open_orders), code=409)
    order = create_order(seller["id"], product, f["quantity"], f["returns_packaging"],
                         f["name"], f["email"], f["phone"], f["delivery"], f["delivery_note"],
                         f["customer_note"], "web", str(get_locale()), ip=ip)
    if not send_confirmation(order):
        db.execute("DELETE FROM sales_orders WHERE id=?", (order["id"],))
        db.commit()
        raise SalesError(_("We couldn't send the confirmation email, so the order was not "
                           "registered. Please try again later or contact the seller."), code=503)
    return order


@bp.route("/egg/<username>/api/order", methods=["POST", "OPTIONS"])
def public_order_api(username):
    """Public order form as JSON, for a seller's own website. Same fields, limits and email
    confirmation as the order page. The order token is never returned: the confirmation link
    must come from the email. JSON is required, so browsers on other origins fail the preflight."""
    if request.method == "OPTIONS":
        resp = core.app.make_response(("", 204))
    else:
        seller = _public_seller(username)
        src = request.get_json(silent=True)
        if not isinstance(src, dict):
            src = {}
        lang = src.get("lang")
        if lang not in core.SUPPORTED_LANGS:
            lang = "en" if lang else str(get_locale())
        with force_locale(lang):
            resp = _order_api_response(seller, src)
    resp.headers["Vary"] = "Origin"
    origin = request.headers.get("Origin")
    if origin in ORDER_ORIGINS:
        resp.headers["Access-Control-Allow-Origin"] = origin
        resp.headers["Access-Control-Allow-Methods"] = "POST"
        resp.headers["Access-Control-Allow-Headers"] = "Content-Type"
        resp.headers["Access-Control-Max-Age"] = "3600"
    return resp


def _order_api_response(seller, src):
    if src.get("website"):  # honeypot: look successful, store nothing
        return jsonify({"ok": True})
    try:
        o = place_web_order(seller, src)
    except SalesError as e:
        resp = jsonify({"ok": False, "error": str(e), "errors": {e.field: str(e)} if e.field else {}})
        resp.status_code = e.code
        return resp
    pool = next(p for p in pools_for(seller["id"]) if p["id"] == o["pool_id"])
    add_public_estimates(seller["id"], [pool])
    est = estimate_for(pool, o["eggs"])
    return jsonify({
        "ok": True,
        "message": _("We have sent a confirmation link to %(email)s. Open it to confirm your place "
                     "on the waiting list.", email=o["customer_email"]),
        "queue_position": pool["queue_orders"] + 1,
        "estimated_date": _iso(est),
        "estimated_text": fmt_est(est),
        "total": o["quantity"] * o["unit_price"] / 100,
    })


@bp.route("/egg/<username>", methods=["GET", "POST"])
def public_order(username):
    seller = _public_seller(username)
    settings = settings_for(seller["id"])
    pools = [p for p in pools_for(seller["id"], active_only=True) if p["products"]]
    form = request.form if request.method == "POST" else {}

    if request.method == "POST":
        if form.get("website"):  # honeypot: humans never see this field
            return redirect(url_for("sales.public_order", username=seller["username"]))
        try:
            order = place_web_order(seller, form)
            return render_template("sales/public_sent.html", seller=seller, email=order["customer_email"])
        except SalesError as e:
            flash(str(e), "error")

    add_public_estimates(seller["id"], pools)
    return render_template("sales/public_order.html", seller=seller, settings=settings, info=settings,
                           pools=pools, form=form, max_packs=MAX_PACKS)


def default_terms():
    """Editable terms-of-sale template in the current language (Norwegian or English)."""
    lang = "nb" if str(get_locale()) == "nb" else "en"
    return render_template(f"sales/terms_default.{lang}.txt").strip()


@bp.route("/egg/<username>/terms")
def public_terms(username):
    seller = _public_seller(username)
    info = settings_for(seller["id"])
    if not (info["terms"] or "").strip():
        abort(404)
    return render_template("sales/public_terms.html", seller=seller, info=info)


def _order_by_token(token):
    o = core.get_db().execute(ORDER_SELECT + " WHERE o.token=?", (token,)).fetchone()
    if not o:
        abort(404)
    return o


@bp.route("/egg/o/<token>")
def public_status(token):
    o = _order_by_token(token)
    seller = _seller(o)
    q = order_queue_info(o) if o["status"] == "waiting" else {}
    contact = settings_for(seller["id"])["contact_info"] if o["status"] == "ready" else None
    can_pay = (o["status"] == "ready" and pay_status(o) not in ("reserved", "paid")
               and order_amount(o) >= 100 and pay_client(seller["id"]) is not None)
    return render_template("sales/public_status.html", o=o, seller=seller, q=q, contact=contact,
                           info=settings_for(seller["id"]),
                           can_pay=can_pay)


@bp.route("/egg/o/<token>/confirm")
def public_confirm(token):
    o = _order_by_token(token)
    if o["status"] == "unconfirmed":
        change_status(o, "waiting")
        flash(_("Thanks! You're on the waiting list."), "success")
    return redirect(url_for("sales.public_status", token=token))


@bp.route("/egg/o/<token>/cancel", methods=["POST"])
def public_cancel(token):
    o = _order_by_token(token)
    if o["status"] in ("unconfirmed", "waiting", "ready"):
        change_status(o, "cancelled", by_customer=True)
        flash(_("Your order has been cancelled."), "success")
    return redirect(url_for("sales.public_status", token=token))


@bp.route("/egg/o/<token>/pay", methods=["POST"])
def public_pay(token):
    o = _order_by_token(token)
    client = pay_client(o["seller_id"])
    back = redirect(url_for("sales.public_status", token=token))
    if o["status"] != "ready" or not client:
        flash(_("Vipps payment isn't available for this order."), "error")
        return back
    if o["vipps_ref"]:
        try:
            o = refresh_payment(o)
        except (vipps.VippsError, SalesError) as e:
            core.app.logger.warning("vipps refresh %s failed: %s", o["vipps_ref"], e)
        st = pay_status(o)
        if st in ("reserved", "paid"):
            flash(_("This order is already paid."), "success")
            return back
        if st == "pending":
            try:
                client.cancel(o["vipps_ref"])
            except vipps.VippsError:
                pass
    amount = order_amount(o)
    if amount < 100:
        flash(_("Vipps payment isn't available for this order."), "error")
        return back
    ref = f"rl{o['id']}-{secrets.token_hex(6)}"
    desc = f"{o['quantity']} x {tr(o, 'product_name')} - {_seller(o)['name']}"
    try:
        r = client.create_payment(ref, amount, desc, order_url(token) + "/paid")
    except vipps.VippsError as e:
        core.app.logger.warning("vipps create payment for order %s failed: %s", o["id"], e)
        flash(_("Vipps isn't available right now. Please try again later."), "error")
        return back
    db = core.get_db()
    db.execute("""UPDATE sales_orders SET vipps_ref=?, vipps_env=?, vipps_state='CREATED', vipps_authorized=0,
                  vipps_captured=0, vipps_cancelled=0, vipps_refunded=0 WHERE id=?""",
               (ref, client.env, o["id"]))
    db.commit()
    return redirect(r["redirectUrl"])


@bp.route("/egg/o/<token>/paid")
def public_paid(token):
    """Vipps sends the customer back here after the payment screen."""
    o = _order_by_token(token)
    try:
        o = refresh_payment(o)
    except (vipps.VippsError, SalesError) as e:
        core.app.logger.warning("vipps refresh for order %s failed: %s", o["id"], e)
    st = pay_status(o)
    if st == "reserved":
        flash(_("Payment reserved. The amount is charged when you receive the eggs."), "success")
    elif st == "pending":
        flash(_("Waiting for confirmation from Vipps. Reload the page in a moment."), "success")
    elif st == "failed":
        flash(_("The payment was not completed."), "error")
    return redirect(url_for("sales.public_status", token=token))


@bp.route("/egg/vipps/webhook/<int:user_id>", methods=["POST"])
def vipps_webhook(user_id):
    row = vipps_row(user_id)
    if not row or not row["webhook_secret"]:
        return "", 404
    body = request.get_data()
    path = request.full_path.rstrip("?")
    try:
        secret = vipps.decrypt(row["webhook_secret"])
    except vipps.VippsError:
        return "", 500
    hosts = {request.host, BASE_URL.split("://", 1)[-1]}
    if not any(vipps.verify_webhook(secret, "POST", path, h, request.headers, body) for h in hosts):
        core.app.logger.warning("vipps webhook for user %s: bad signature", user_id)
        return "", 401
    ref = (request.get_json(silent=True) or {}).get("reference")
    o = core.get_db().execute(ORDER_SELECT + " WHERE o.vipps_ref=? AND o.seller_id=?",
                              (ref, user_id)).fetchone() if ref else None
    if o:
        try:
            refresh_payment(o)
        except (vipps.VippsError, SalesError) as e:
            core.app.logger.warning("vipps webhook refresh %s failed: %s", ref, e)
            return "", 503  # Vipps retries
    return "", 204


# ---------------------------------------------------------------------------
# Shop access: the owner, or users the owner shared the shop with.
#   view: read only; edit: stock and orders; full: everything except Vipps keys and sharing.
# ---------------------------------------------------------------------------

LEVELS = {"view": 1, "edit": 2, "full": 3, "owner": 4}
SHARE_LEVELS = ("view", "edit", "full")


def shop_level(owner_id, user=None):
    user = user or g.user
    if owner_id == user["id"]:
        return "owner"
    row = core.get_db().execute("SELECT level FROM sales_shares WHERE owner_id=? AND grantee_id=?",
                                (owner_id, user["id"])).fetchone()
    return row["level"] if row else None


@bp.app_template_global("can_level")
def can(level, need):
    return bool(level) and LEVELS[level] >= LEVELS[need]


def require_level(owner_id, need):
    """Owner row of a shop the current user may access at `need`; 404 if no access, 403 if too little."""
    level = shop_level(owner_id)
    if not level:
        abort(404)
    if not can(level, need):
        abort(403)
    owner = core.get_db().execute(SELLER_SELECT + " WHERE u.id=?", (owner_id,)).fetchone()
    g.shop_level = level
    return owner


def shop_param(owner):
    """Value for the ?shop= parameter: None for the user's own shop."""
    return None if owner["id"] == g.user["id"] else owner["username"]


def shared_shops(user_id):
    return core.get_db().execute(
        """SELECT u.id, u.username, COALESCE(NULLIF(s.shop_name, ''), u.username) AS name, ss.level
           FROM sales_shares ss JOIN users u ON u.id = ss.owner_id
           LEFT JOIN sales_settings s ON s.user_id = u.id
           WHERE ss.grantee_id=? ORDER BY name""", (user_id,)).fetchall()


def resolve_shop(need="view", default_shared=False):
    """The shop named by ?shop=<username>, else the user's own. With default_shared, a user whose own
    shop is off lands in the first shop shared with them."""
    name = request.args.get("shop")
    db = core.get_db()
    if name and name.lower() != g.user["username"].lower():
        owner = db.execute("SELECT id FROM users WHERE username=?", (name,)).fetchone() or abort(404)
        return require_level(owner["id"], need)
    if "shop" not in request.args and default_shared and not settings_for(g.user["id"])["enabled"]:
        shops = shared_shops(g.user["id"])
        if shops:
            return require_level(shops[0]["id"], need)
    return require_level(g.user["id"], need)


def shop_menu(owner):
    """Shops to switch between (empty if only the user's own)."""
    shops = shared_shops(g.user["id"])
    if not shops:
        return []
    own = core.get_db().execute(SELLER_SELECT + " WHERE u.id=?", (g.user["id"],)).fetchone()
    return ([{"param": None, "name": own["name"], "level": "owner", "current": owner["id"] == own["id"]}] +
            [{"param": s["username"], "name": s["name"], "level": s["level"], "current": owner["id"] == s["id"]}
             for s in shops])


def order_access(order_id, need):
    """(order, owner) if the current user may access the order at `need`."""
    o = core.get_db().execute(ORDER_SELECT + " WHERE o.id=?", (order_id,)).fetchone() or abort(404)
    return o, require_level(o["seller_id"], need)


def shares_for(owner_id):
    return core.get_db().execute(
        """SELECT ss.id, ss.level, u.username FROM sales_shares ss JOIN users u ON u.id = ss.grantee_id
           WHERE ss.owner_id=? ORDER BY u.username""", (owner_id,)).fetchall()


def add_share(owner_id, username, level):
    if level not in SHARE_LEVELS:
        raise SalesError(_("Choose an access level."))
    db = core.get_db()
    target = db.execute("SELECT id, username FROM users WHERE username=?", ((username or "").strip(),)).fetchone()
    if not target:
        raise SalesError(_("User not found."))
    if target["id"] == owner_id:
        raise SalesError(_("You can't share with yourself."))
    db.execute("""INSERT INTO sales_shares (owner_id, grantee_id, level) VALUES (?,?,?)
                  ON DUPLICATE KEY UPDATE level=VALUES(level)""", (owner_id, target["id"], level))
    db.commit()
    return target


def remove_share(owner_id, share_id):
    core.get_db().execute("DELETE FROM sales_shares WHERE id=? AND owner_id=?", (share_id, owner_id))
    core.get_db().commit()


@bp.app_template_global()
def share_level_label(level):
    return {"view": _("View only"), "edit": _("Stock and orders"), "full": _("Full access"),
            "owner": _("Owner")}[level]


# ---------------------------------------------------------------------------
# Seller web pages
# ---------------------------------------------------------------------------

@bp.app_context_processor
def _inject_sales():
    enabled = False
    if getattr(g, "user", None):
        row = core.get_db().execute(
            """SELECT (SELECT enabled FROM sales_settings WHERE user_id=?) AS own,
                      (SELECT COUNT(*) FROM sales_shares WHERE grantee_id=?) AS shared""",
            (g.user["id"], g.user["id"])).fetchone()
        enabled = bool(row["own"] or row["shared"])
    return {"sales_enabled": enabled}


def _group_orders(orders, info):
    for o in orders:
        o.update(info.get(o["id"], {}))
    return {
        "ready":   [o for o in orders if o["status"] == "ready"],
        "waiting": [o for o in orders if o["status"] == "waiting"],
        "done":    sorted([o for o in orders if o["status"] in ("delivered", "cancelled")],
                          key=lambda o: o["delivered_at"] or o["cancelled_at"], reverse=True),
    }


@bp.route("/sales")
@core.login_required
def queue():
    owner = resolve_shop("view", default_shared=True)
    uid = owner["id"]
    pools = pools_for(uid)
    for p in pools:
        p["rate"] = daily_rate(p)
        p["suggested"] = suggested_add(p)
    orders = orders_for(uid)
    groups = _group_orders(orders, queue_info(pools, orders))
    return render_template("sales/queue.html", settings=settings_for(uid), pools=pools,
                           groups=groups, public_url=public_url(owner["username"]),
                           max_packs=MAX_PACKS, shop=shop_param(owner), level=g.shop_level,
                           shops=shop_menu(owner), owner=owner)


@bp.route("/sales/order", methods=["POST"])
@core.login_required
def add_order():
    owner = resolve_shop("edit")
    try:
        product, f = parse_order_fields(request.form, owner["id"], require_email=False)
        create_order(owner["id"], product, f["quantity"], f["returns_packaging"], f["name"],
                     f["email"], f["phone"], f["delivery"], f["delivery_note"], f["customer_note"],
                     "manual", str(get_locale()), seller_note=_clean(request.form.get("seller_note"), 2000))
        flash(_("Order added to the waiting list."), "success")
    except SalesError as e:
        flash(str(e), "error")
    return redirect(url_for("sales.queue", shop=shop_param(owner)))


@bp.route("/sales/order/<int:order_id>/status", methods=["POST"])
@core.login_required
def order_status(order_id):
    o, owner = order_access(order_id, "edit")
    try:
        if "returns_packaging" in request.form:
            set_returns_packaging(o, request.form.get("returns_packaging") == "1")
            o = own_order(order_id, owner["id"])
        change_status(o, request.form.get("status", ""))
    except SalesError as e:
        flash(str(e), "error")
    return redirect(url_for("sales.queue", shop=shop_param(owner)))


@bp.route("/sales/order/<int:order_id>", methods=["GET", "POST"])
@core.login_required
def order_edit(order_id):
    o, owner = order_access(order_id, "view" if request.method == "GET" else "edit")
    if request.method == "POST":
        try:
            update_order(o, request.form)
            flash(_("Order updated."), "success")
            return redirect(url_for("sales.queue", shop=shop_param(owner)))
        except SalesError as e:
            flash(str(e), "error")
            return redirect(url_for("sales.order_edit", order_id=order_id))
    pools = pools_for(owner["id"])
    for p in pools:
        p["products"] = [pr for pr in p["products"] if pr["active"] or pr["id"] == o["product_id"]]
    return render_template("sales/order_edit.html", o=o, shop=shop_param(owner),
                           can_edit=can(g.shop_level, "edit"), pools=pools,
                           items_editable=o["status"] in EDITABLE_ITEMS and not _payment_open(o),
                           max_packs=MAX_PACKS)


@bp.route("/sales/pool/<int:pool_id>/stock", methods=["POST"])
@core.login_required
def pool_stock(pool_id):
    pool = core.get_db().execute("SELECT * FROM sales_pools WHERE id=?", (pool_id,)).fetchone() or abort(404)
    owner = require_level(pool["user_id"], "edit")
    f = request.form
    try:
        if f.get("set_to", "").strip():
            adjust_stock(pool_id, owner["id"], set_to=int(f["set_to"]))
        else:
            adjust_stock(pool_id, owner["id"], delta=int(f.get("delta") or 0))
        flash(_("Stock updated."), "success")
    except (ValueError, TypeError):
        flash(_("Invalid number."), "error")
    except SalesError as e:
        flash(str(e), "error")
    view = "sales.setup" if f.get("back") == "setup" else "sales.queue"
    return redirect(url_for(view, shop=shop_param(owner)))


@bp.route("/sales/setup", methods=["GET", "POST"])
@core.login_required
def setup():
    owner = resolve_shop("full")
    uid, level = owner["id"], g.shop_level
    db = core.get_db()
    if request.method == "POST":
        action = request.form.get("action")
        f = request.form
        try:
            if action == "settings":
                save_settings(uid, enabled=bool(f.get("enabled")), shop_name=_clean(f.get("shop_name"), 100),
                              intro=_clean(f.get("intro"), 5000),
                              intro_i18n=merge_translations(settings_for(uid), "intro", f, "intro", 5000),
                              contact_info=_clean(f.get("contact_info"), 2000), notify=bool(f.get("notify")))
                flash(_("Settings saved."), "success")
            elif action == "company":
                email = _clean(f.get("contact_email"), 254)
                if email and not EMAIL_RE.match(email):
                    raise SalesError(_("Enter a valid email address."))
                save_settings(uid, **{k: _clean(f.get(k), n) for k, n in COMPANY_FIELDS.items()})
                flash(_("Settings saved."), "success")
            elif action == "add_pool":
                name = _clean(f.get("name"), 100)
                if not name:
                    raise SalesError(_("Name is required."))
                db.execute("INSERT INTO sales_pools (user_id, name) VALUES (?,?)", (uid, name))
                db.commit()
            elif action == "update_pool":
                pool = own_pool(int(f.get("pool_id", 0)), uid) or abort(404)
                pct = max(0, min(100, int(f.get("saleable_pct") or 100)))
                db.execute("UPDATE sales_pools SET name=?, saleable_pct=? WHERE id=?",
                           (_clean(f.get("name"), 100) or pool["name"], pct, pool["id"]))
                allowed = {fl["id"] for fl in flocks_for_pools(uid)}
                db.execute("DELETE FROM sales_pool_flocks WHERE pool_id=?", (pool["id"],))
                for fid in f.getlist("flock_ids"):
                    if fid.isdigit() and int(fid) in allowed:
                        db.execute("INSERT INTO sales_pool_flocks (pool_id, flock_id) VALUES (?,?)",
                                   (pool["id"], int(fid)))
                db.commit()
                flash(_("Saved."), "success")
            elif action == "pool_translations":
                pool = own_pool(int(f.get("pool_id", 0)), uid) or abort(404)
                db.execute("UPDATE sales_pools SET name_i18n=? WHERE id=?",
                           (merge_translations(pool, "name", f, "pool", 100), pool["id"]))
                for pr in db.execute("SELECT * FROM sales_products WHERE pool_id=?", (pool["id"],)).fetchall():
                    db.execute("UPDATE sales_products SET name_i18n=? WHERE id=?",
                               (merge_translations(pr, "name", f, f"product_{pr['id']}", 100), pr["id"]))
                db.commit()
                flash(_("Saved."), "success")
            elif action == "stock":
                pool_id = int(f.get("pool_id", 0))
                if f.get("set_to", "").strip():
                    adjust_stock(pool_id, uid, set_to=int(f["set_to"]))
                else:
                    adjust_stock(pool_id, uid, delta=int(f.get("delta") or 0))
                flash(_("Stock updated."), "success")
            elif action == "delete_pool":
                pool = own_pool(int(f.get("pool_id", 0)), uid) or abort(404)
                try:
                    db.execute("DELETE FROM sales_pools WHERE id=?", (pool["id"],))
                    db.commit()
                except pymysql.IntegrityError:
                    raise SalesError(_("This stock has orders and can't be deleted. Deactivate its products instead."))
            elif action in ("add_product", "update_product"):
                price, price_return = parse_kr(f.get("price")), parse_kr(f.get("price_return"))
                pack = int(f.get("pack_size") or 0)
                name = _clean(f.get("name"), 100)
                if not name or pack < 1 or price is None:
                    raise SalesError(_("Name, pack size and price are required."))
                if action == "add_product":
                    pool = own_pool(int(f.get("pool_id", 0)), uid) or abort(404)
                    db.execute("""INSERT INTO sales_products (pool_id, name, pack_size, price, price_return)
                                  VALUES (?,?,?,?,?)""", (pool["id"], name, pack, price, price_return))
                else:
                    prod = own_product(int(f.get("product_id", 0)), uid) or abort(404)
                    db.execute("""UPDATE sales_products SET name=?, pack_size=?, price=?, price_return=?, active=?
                                  WHERE id=?""",
                               (name, pack, price, price_return, 1 if f.get("active") else 0, prod["id"]))
                db.commit()
                flash(_("Saved."), "success")
            elif action == "delete_product":
                prod = own_product(int(f.get("product_id", 0)), uid) or abort(404)
                try:
                    db.execute("DELETE FROM sales_products WHERE id=?", (prod["id"],))
                    db.commit()
                except pymysql.IntegrityError:
                    raise SalesError(_("This product has orders and can't be deleted. Deactivate it instead."))
            elif action in ("share_add", "share_remove"):
                if level != "owner":
                    abort(403)
                if action == "share_add":
                    target = add_share(uid, f.get("username"), f.get("level"))
                    flash(_("Shop shared with %(username)s (%(level)s).", username=target["username"],
                            level=share_level_label(f.get("level"))), "success")
                else:
                    remove_share(uid, int(f.get("share_id", 0)))
                    flash(_("Share removed."), "success")
            elif action in ("vipps", "vipps_check", "vipps_delete"):
                if level != "owner" or not settings_for(uid)["vipps_allowed"]:
                    abort(403)
                if action == "vipps":
                    save_vipps(uid, f)
                    flash(_("Vipps keys saved and verified."), "success")
                elif action == "vipps_check":
                    check_vipps(uid)
                    flash(_("The connection to Vipps works."), "success")
                else:
                    delete_vipps(uid)
                    flash(_("Vipps keys removed."), "success")
        except (ValueError, TypeError):
            flash(_("Invalid number."), "error")
        except SalesError as e:
            flash(str(e), "error")
        return redirect(url_for("sales.setup", shop=shop_param(owner)))

    pools = pools_for(uid)
    for p in pools:
        p["rate"] = daily_rate(p)
        p["suggested"] = suggested_add(p)
    return render_template("sales/setup.html", settings=settings_for(uid), pools=pools,
                           flocks=flocks_for_pools(uid), public_url=public_url(owner["username"]),
                           tr_langs=[(k, v) for k, v in LANG_NAMES.items() if k != owner["lang"]],
                           translations=translations,
                           tr_products=lambda p: [(f"product_{pr['id']}", pr) for pr in p["products"]],
                           kr_input=kr_input, vipps_cfg=vipps_row(uid) if level == "owner" else None,
                           shop=shop_param(owner), level=level, shops=shop_menu(owner), owner=owner,
                           shares=shares_for(uid) if level == "owner" else [],
                           missing_info=missing_company_info(settings_for(uid)),
                           default_terms=default_terms())


# ---------------------------------------------------------------------------
# JSON API (Android)
# ---------------------------------------------------------------------------

def _iso(v):
    return v.isoformat() if v else None


def _order_json(o):
    return {
        "id": o["id"], "status": o["status"], "source": o["source"],
        "product_id": o["product_id"], "product_name": o["product_name"],
        "pool_id": o["pool_id"], "pool_name": o["pool_name"],
        "quantity": o["quantity"], "eggs": o["eggs"],
        "returns_packaging": bool(o["returns_packaging"]),
        "amount": o["quantity"] * o["unit_price"],
        "customer_name": o["customer_name"], "customer_email": o["customer_email"],
        "customer_phone": o["customer_phone"], "delivery": o["delivery"],
        "delivery_note": o["delivery_note"], "customer_note": o["customer_note"],
        "seller_note": o["seller_note"],
        "created_at": _iso(o["created_at"]), "queued_at": _iso(o["queued_at"]),
        "ready_at": _iso(o["ready_at"]), "delivered_at": _iso(o["delivered_at"]),
        "cancelled_at": _iso(o["cancelled_at"]),
        "position": o.get("position"), "est_date": _iso(o.get("est")),
        "est_override": _iso(o["est_override"]),
        "payment": pay_status(o), "payment_label": pay_label(o),
        "pay_reserved": pay_uncaptured(o) if o["vipps_ref"] else 0,
        "pay_captured": o["vipps_captured"] - o["vipps_refunded"],
    }


def _api_error(e, code=400):
    return jsonify({"error": str(e)}), code


@bp.route("/api/v1/sales")
@core.api_login_required
def api_sales():
    owner = resolve_shop("view")
    uid = owner["id"]
    s = settings_for(uid)
    pools = pools_for(uid)
    orders = orders_for(uid)
    info = queue_info(pools, orders)
    for o in orders:
        o.update(info.get(o["id"], {}))
    return jsonify({
        "settings": {"enabled": bool(s["enabled"]), "shop_name": s["shop_name"] or "",
                     "intro": s["intro"] or "",
                     "contact_info": s["contact_info"] or "", "notify": bool(s["notify"]),
                     "mail_failed_at": _iso(s["mail_failed_at"])},
        "public_url": public_url(owner["username"]),
        "shop": shop_param(owner), "shop_name": owner["name"], "level": g.shop_level,
        "shops": [{"shop": None, "name": settings_for(g.user["id"])["shop_name"] or g.user["username"],
                   "level": "owner", "enabled": bool(settings_for(g.user["id"])["enabled"])}] + [{"shop": x["username"], "name": x["name"], "level": x["level"]}
                                         for x in shared_shops(g.user["id"])],
        "pools": [{
            "id": p["id"], "name": p["name"], "stock": p["stock"], "saleable_pct": p["saleable_pct"],
            "rate": round(p["rate"], 1), "suggested_add": suggested_add(p),
            "products": [{"id": pr["id"], "name": pr["name"], "pack_size": pr["pack_size"],
                          "price": pr["price"], "price_return": pr["price_return"],
                          "active": bool(pr["active"])} for pr in p["products"]],
        } for p in pools],
        "orders": [_order_json(o) for o in orders],
    })


@bp.route("/api/v1/sales/settings", methods=["PUT"])
@core.api_login_required
def api_sales_settings():
    f = request.get_json(silent=True) or {}
    owner = resolve_shop("full")
    cur = settings_for(owner["id"])
    save_settings(owner["id"],
                  enabled=bool(f.get("enabled", cur["enabled"])),
                  shop_name=_clean(f.get("shop_name", cur["shop_name"]), 100),
                  intro=_clean(f.get("intro", cur["intro"]), 5000),
                  contact_info=_clean(f.get("contact_info", cur["contact_info"]), 2000),
                  notify=bool(f.get("notify", cur["notify"])))
    return jsonify({"ok": True})


@bp.route("/api/v1/sales/pools/<int:pool_id>/stock", methods=["POST"])
@core.api_login_required
def api_stock(pool_id):
    f = request.get_json(silent=True) or {}
    pool = core.get_db().execute("SELECT user_id FROM sales_pools WHERE id=?", (pool_id,)).fetchone()
    if not pool:
        return _api_error(_("Not found."), 404)
    owner = require_level(pool["user_id"], "edit")
    try:
        if f.get("set") is not None:
            adjust_stock(pool_id, owner["id"], set_to=int(f["set"]))
        else:
            adjust_stock(pool_id, owner["id"], delta=int(f.get("delta") or 0))
    except (TypeError, ValueError):
        return _api_error(_("Invalid number."))
    except SalesError as e:
        return _api_error(e, 404)
    return jsonify({"ok": True})


@bp.route("/api/v1/sales/orders", methods=["POST"])
@core.api_login_required
def api_add_order():
    f = request.get_json(silent=True) or {}
    owner = resolve_shop("edit")
    try:
        product, p = parse_order_fields(f, owner["id"], require_email=False)
    except SalesError as e:
        return _api_error(e)
    o = create_order(owner["id"], product, p["quantity"], p["returns_packaging"], p["name"],
                     p["email"], p["phone"], p["delivery"], p["delivery_note"], p["customer_note"],
                     "manual", g.user.get("lang") or "nb", seller_note=_clean(f.get("seller_note"), 2000))
    return jsonify(_order_json(o)), 201


@bp.route("/api/v1/sales/orders/<int:order_id>/status", methods=["POST"])
@core.api_login_required
def api_order_status(order_id):
    o, owner = order_access(order_id, "edit")
    f = request.get_json(silent=True) or {}
    try:
        if f.get("returns_packaging") is not None:
            set_returns_packaging(o, bool(f["returns_packaging"]))
            core.get_db().commit()
            o = own_order(order_id, owner["id"])
        o = change_status(o, f.get("status", ""))
    except SalesError as e:
        return _api_error(e, 409)
    return jsonify(_order_json(o))


@bp.route("/api/v1/sales/orders/<int:order_id>", methods=["PATCH"])
@core.api_login_required
def api_order_patch(order_id):
    o, owner = order_access(order_id, "edit")
    try:
        o = update_order(o, request.get_json(silent=True) or {}, partial=True)
    except SalesError as e:
        return _api_error(e, 409)
    return jsonify(_order_json(o))


@bp.route("/api/v1/sales/shares", methods=["GET", "POST"])
@core.api_login_required
def api_shares():
    uid = g.user["id"]
    if request.method == "POST":
        f = request.get_json(silent=True) or {}
        try:
            add_share(uid, f.get("username"), f.get("level"))
        except SalesError as e:
            return _api_error(e)
    return jsonify([{"id": x["id"], "username": x["username"], "level": x["level"]} for x in shares_for(uid)])


@bp.route("/api/v1/sales/shares/<int:share_id>", methods=["DELETE"])
@core.api_login_required
def api_share_delete(share_id):
    remove_share(g.user["id"], share_id)
    return jsonify({"ok": True})
