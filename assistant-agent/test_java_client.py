import unittest
from unittest.mock import Mock, patch

import requests

from java_client import JavaBusinessError, JavaClient, JavaClientError, JavaTimeoutError, ShopSearchRequest


class JavaClientTest(unittest.TestCase):
    def setUp(self):
        self.client = self.enterContext(JavaClient("http://127.0.0.1:8081", "test-token"))
        self.send = self.enterContext(patch.object(self.client.session, "request"))
        self.search: ShopSearchRequest = {
            "typeId": 1,
            "x": 120.0,
            "y": 30.0,
            "radiusMeters": 2000,
            "arrivalTime": "2026-12-03T23:00:00+08:00",
            "people": 3,
            "budgetPerPersonCents": 10000,
        }

    def respond(self, status, result):
        response = Mock(status_code=status)
        response.json.return_value = result
        self.send.return_value = response

    def test_search_sends_java_fields_and_preserves_card_order_and_total(self):
        cards = [
            {"id": 32, "avgPrice": 120, "registeredAvgPriceCents": 12000,
             "offerEstimate": {"offerId": 320, "perPersonCents": 9000}, "withinBudget": True},
            {"id": 15, "avgPrice": 80},
        ]
        self.respond(200, {"success": True, "data": cards, "total": 7})

        result = self.client.search_shops(self.search)

        self.assertEqual(result.shops, cards)
        self.assertEqual(result.total, 7)
        self.assertEqual(self.client.session.headers["authorization"], "test-token")
        self.send.assert_called_once_with(
            "POST", "http://127.0.0.1:8081/internal/assistant/shops/search",
            json=self.search, timeout=(5, 20), allow_redirects=False,
        )

    def test_empty_page_is_a_success_and_keeps_total(self):
        for total in (0, 7):
            with self.subTest(total=total):
                self.respond(200, {"success": True, "data": [], "total": total})
                result = self.client.search_shops(self.search)
                self.assertEqual(result.shops, [])
                self.assertEqual(result.total, total)

    def test_specific_cuisine_search_requires_java_to_confirm_filtering(self):
        request = {**self.search, "foodKeyword": "火锅"}
        self.respond(200, {"success": True, "data": [{"id": 32, "name": "面馆"}], "total": 1})
        self.send.return_value.headers = {}
        with self.assertRaisesRegex(JavaBusinessError, "还未加载菜品筛选"):
            self.client.search_shops(request)

        self.respond(200, {"success": True, "data": [{"id": 71, "name": "火锅店"}], "total": 1})
        self.send.return_value.headers = {"X-Hmdp-Food-Filter": "applied"}
        self.assertEqual(self.client.search_shops(request).shops, [{"id": 71, "name": "火锅店"}])

    def test_business_failure_uses_java_error_message(self):
        for status, message in [(200, "搜索半径必须大于 0 米"), (400, "到店时间须包含时区偏移")]:
            with self.subTest(status=status):
                self.respond(status, {"success": False, "errorMsg": message})
                with self.assertRaisesRegex(JavaBusinessError, message):
                    self.client.search_shops(self.search)

    def test_timeout_raises_instead_of_returning_no_candidates(self):
        self.send.side_effect = requests.Timeout
        with self.assertRaises(JavaTimeoutError):
            self.client.search_shops(self.search)

    def test_unauthorized_and_invalid_success_response_raise(self):
        cases = [(401, {}, "HTTP 401"), (200, {"success": True}, "商家列表和总数"),
                 (200, {"success": True, "data": [{"id": "32"}], "total": 1}, "商家 ID")]
        for status, payload, message in cases:
            with self.subTest(status=status, payload=payload):
                self.respond(status, payload)
                with self.assertRaisesRegex(JavaClientError, message):
                    self.client.search_shops(self.search)

    def test_verify_preserves_opening_source_coupon_status_and_missing_shop(self):
        request = {"shopIds": [32, 15, 99, 32], "arrivalTime": self.search["arrivalTime"]}
        timestamps = {"arrivalTime": request["arrivalTime"], "checkedAt": "2026-12-03T21:02:00+08:00"}
        snapshots = [
            {**timestamps, "shopId": 32, "openingStatus": "TEMPORARILY_CLOSED",
             "openingSource": "MERCHANT_CONFIRMED", "merchantEvidence": {"recordId": 4},
             "offers": [{"offerId": 320, "status": "ON_SALE"}],
             "coupons": [{"couponActivityId": 21, "status": "SOLD_OUT", "stock": 0}]},
            {**timestamps, "shopId": 15, "openingStatus": "OPEN", "openingSource": "PUBLISHED_HOURS",
             "offers": [], "coupons": [{"voucherId": 18, "status": "UNKNOWN"}]},
            {**timestamps, "shopId": 99, "openingStatus": "NOT_FOUND", "openingSource": "UNKNOWN",
             "offers": [], "coupons": []},
        ]
        self.respond(200, {"success": True, "data": snapshots})

        self.assertEqual(self.client.verify_shops(request), snapshots)
        self.send.assert_called_once_with(
            "POST", "http://127.0.0.1:8081/internal/assistant/shops/verify",
            json=request, timeout=(5, 20), allow_redirects=False,
        )

    def test_verify_rejects_a_snapshot_for_another_shop(self):
        self.respond(200, {"success": True, "data": [{
            "shopId": 15, "arrivalTime": self.search["arrivalTime"], "checkedAt": "2026-12-03T21:02:00+08:00",
            "openingStatus": "OPEN", "openingSource": "PUBLISHED_HOURS", "offers": [], "coupons": [],
        }]})

        with self.assertRaisesRegex(JavaClientError, "与请求的商家不一致"):
            self.client.verify_shops({"shopIds": [32], "arrivalTime": self.search["arrivalTime"]})

    def test_quote_preserves_amounts_and_coupon_breakdown(self):
        request = {"offer_id": 320, "quantity": 1}
        quote = {
            "quote_id": "quote-001", **request, "expires_at": "2026-12-03T21:10:00+08:00",
            "original_amount_cents": 28000, "order_payable_cents": 22000, "purchase_cost_cents": 4500,
            "total_cash_outlay_cents": 26500, "optimality": "exact",
            "coupon_breakdown": [{"coupon_id": 21, "discount_cents": 6000, "requires_claim": False,
                                  "requires_purchase": True, "purchase_cost_cents": 4500, "rule_version": 1}],
        }
        self.respond(200, {"success": True, "data": quote})

        self.assertEqual(self.client.create_quote(request), quote)
        self.send.assert_called_once_with(
            "POST", "http://127.0.0.1:8081/checkout/quotes",
            json=request, timeout=(5, 20), allow_redirects=False,
        )

        for incomplete_quote in ({**quote, "offer_id": 321}, {**quote, "total_cash_outlay_cents": "26500"}):
            with self.subTest(quote=incomplete_quote):
                self.respond(200, {"success": True, "data": incomplete_quote})
                with self.assertRaisesRegex(JavaClientError, "无效的报价快照"):
                    self.client.create_quote(request)

        large_id = 2128383256070930433
        precise_quote = {**quote, "offer_id": str(large_id)}
        self.respond(200, {"success": True, "data": precise_quote})
        self.assertEqual(self.client.create_quote({**request, "offer_id": large_id}), precise_quote)

    def test_get_batch_preserves_partial_success_and_does_not_submit_claim(self):
        batch = {"batch_id": 42, "status": "partial", "items": [
            {"claim_item_id": 1, "coupon_id": 21, "status": "succeeded", "user_coupon_id": 13},
            {"claim_item_id": 2, "coupon_id": 22, "status": "failed", "failure_code": "COUPON_SOLD_OUT"},
        ]}
        self.respond(200, {"success": True, "data": batch})

        self.assertEqual(self.client.get_claim_batch(42), batch)
        self.send.assert_called_once_with(
            "GET", "http://127.0.0.1:8081/coupon-claim-batches/42",
            timeout=(5, 20), allow_redirects=False,
        )

        large_id = 2128383256070930433
        precise_batch = {**batch, "batch_id": str(large_id)}
        self.respond(200, {"success": True, "data": precise_batch})
        self.assertEqual(self.client.get_claim_batch(large_id), precise_batch)

    def test_get_batch_rejects_an_invalid_id_or_a_mismatched_result(self):
        with self.assertRaisesRegex(ValueError, "批次 ID 必须是正整数"):
            self.client.get_claim_batch(0)
        self.send.assert_not_called()

        self.respond(200, {"success": True, "data": {"batch_id": 43, "status": "processing", "items": []}})
        with self.assertRaisesRegex(JavaClientError, "无效的领券批次"):
            self.client.get_claim_batch(42)

        self.respond(200, {"success": False, "errorMsg": "批次不存在"})
        with self.assertRaisesRegex(JavaBusinessError, "批次不存在"):
            self.client.get_claim_batch(42)


if __name__ == "__main__":
    unittest.main()
