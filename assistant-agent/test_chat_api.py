import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, call, patch

from fastapi.testclient import TestClient

from chat_api import CHAT_PATH, INTERNAL_TOKEN_HEADER, REQUEST_ID_HEADER, REVIEW_PATH, app
from review_source import ReviewSourceError
from java_client import ShopSearchResult


class ChatApiTest(unittest.TestCase):
    def setUp(self):
        directory = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.enterContext(patch.dict("os.environ", {
            "HMDP_ASSISTANT_INTERNAL_TOKEN": "server-fixture",
            "HMDP_ASSISTANT_DB": str(directory / "sessions.sqlite"),
            "DEEPSEEK_API_KEY": "model-fixture",
        }))
        self.model = self.enterContext(patch("deepseek.requests.post"))
        self.search = self.enterContext(patch("java_client.JavaClient.search_shops"))
        self.verify = self.enterContext(patch("java_client.JavaClient.verify_shops"))
        self.headers = {INTERNAL_TOKEN_HEADER: "server-fixture", "authorization": "user-fixture",
                        REQUEST_ID_HEADER: "java-fixture-123"}

    def mock_model(self, proposal):
        response = Mock(ok=True)
        response.json.return_value = {
            "choices": [{"finish_reason": "stop", "message": {"content": json.dumps(proposal)}}]
        }
        self.model.return_value = response

    def post(self, client, message="第二家有券吗？", user_id=101, **fields):
        return client.post(CHAT_PATH, headers=self.headers, json={
            "user_id": user_id, "conversation_id": "same-session", "message": message, **fields,
        })

    def test_missing_service_or_login_credentials_do_not_start_a_turn(self):
        with TestClient(app) as client:
            for header in (INTERNAL_TOKEN_HEADER, "authorization"):
                with self.subTest(header=header):
                    headers = {name: value for name, value in self.headers.items() if name != header}
                    response = client.post(CHAT_PATH, headers=headers,
                                           json={"user_id": 101, "conversation_id": "same-session", "message": "查券"})
                    self.assertEqual(response.status_code, 401)
                    self.assertEqual(response.headers[REQUEST_ID_HEADER], "java-fixture-123")
            response = client.post(CHAT_PATH, headers={"authorization": "user-fixture"}, content=b"{")
            self.assertEqual(response.status_code, 401)
        self.model.assert_not_called()

    def test_logs_java_request_id_and_rejects_unexpected_body_fields(self):
        with TestClient(app) as client, self.assertLogs("uvicorn.error", level="INFO") as logs:
            response = self.post(client, search_context={"x": 120.1, "user_id": 202})
        self.assertEqual(response.status_code, 422)
        self.assertEqual(response.headers[REQUEST_ID_HEADER], "java-fixture-123")
        self.assertIn("request_id=java-fixture-123 status=422", "\n".join(logs.output))
        self.model.assert_not_called()

    def test_confirmed_search_and_short_coupon_questions_work_without_deepseek(self):
        self.search.return_value = ShopSearchResult([{"id": 205}], 1)
        self.verify.return_value = [{"shopId": 205, "coupons": []}]
        conditions = {"typeId": 1, "x": 120.0, "y": 30.0, "radiusMeters": 2000,
                      "arrivalTime": "2026-12-07T18:30:00+08:00", "people": 2, "budgetPerPersonCents": 8000}
        with patch.dict("os.environ", DEEPSEEK_API_KEY=""), TestClient(app) as client:
            search = self.post(client, message="请按页面已确认的条件找店。", search_context=conditions)
            for message in ("有券吗", "第一家有券吗"):
                with self.subTest(message=message):
                    result = self.post(client, message=message).json()["result"]
                    self.assertEqual(result["shop"], {"shopId": 205, "coupons": []})
            follow_up = self.post(client, message="人均预算改成 80 元")
        self.assertEqual(search.json()["result"]["shops"], [{"id": 205}])
        self.search.assert_called_once_with({**conditions, "current": 1})
        self.assertEqual(self.verify.call_args_list, [
            call({"shopIds": [205], "arrivalTime": conditions["arrivalTime"]}),
            call({"shopIds": [205], "arrivalTime": conditions["arrivalTime"]}),
        ])
        self.assertIn("DEEPSEEK_API_KEY", follow_up.json()["result"]["message"])
        self.model.assert_not_called()

    def test_search_and_followup_survive_restart_and_keep_accounts_separate(self):
        self.mock_model({"action": "search_shops", "arrival_time": "2026-12-07T18:30:00+08:00",
                         "radius_meters": 2000})
        self.search.side_effect = [ShopSearchResult([{"id": 101}, {"id": 205}], 2),
                                   ShopSearchResult([{"id": 401}, {"id": 502}], 2)]
        with TestClient(app) as client:
            for user_id in (101, 202):
                response = self.post(client, message="找附近两公里的店", user_id=user_id,
                                     search_context={"typeId": 1, "x": 120.0, "y": 30.0})
                self.assertEqual(response.status_code, 200)
                self.assertEqual(response.json()["request_id"], "java-fixture-123")
                self.assertEqual(response.json()["conversation_id"], "same-session")
                self.assertEqual(response.json()["result"]["status"], "ok")
                self.assertEqual(response.json()["search_conditions"], {
                    "typeId": 1, "x": 120.0, "y": 30.0, "radiusMeters": 2000,
                    "arrivalTime": "2026-12-07T18:30:00+08:00", "current": 1,
                })

        self.verify.side_effect = [[{"shopId": 205}], [{"shopId": 502}]]
        with TestClient(app) as restarted:
            self.assertEqual(self.post(restarted).json()["result"]["shop"]["shopId"], 205)
            self.assertEqual(self.post(restarted, user_id=202).json()["result"]["shop"]["shopId"], 502)
            self.assertEqual(self.post(restarted, user_id=303).json()["result"]["status"], "needs_clarification")
        self.assertEqual(self.verify.call_count, 2)
        self.assertEqual(self.model.call_count, 2)
        sent_to_model = self.model.call_args.kwargs["json"]["messages"][-1]["content"]
        self.assertNotIn("user-fixture", sent_to_model)
        self.assertNotIn("server-fixture", sent_to_model)

    def test_review_comparison_is_authenticated_ordered_and_reexecutes_lookup(self):
        evidence = [{"sourceType": "COMMENT", "sourceId": 2, "shopId": 205, "blogId": 9, "text": "很安静"}]

        def lookup(_base_url, login, shop_id, dimension, question):
            self.assertEqual(login, "user-fixture")
            if shop_id == 308:
                raise ReviewSourceError("核验接口暂不可用")
            return {"shopId": shop_id, "dimension": dimension, "checkedAt": "2026-12-07T18:00:00+08:00",
                    "evidenceStatus": "SUPPORTED" if evidence else "INSUFFICIENT", "supporting": list(evidence),
                    "conflicts": []}

        payload = {"shop_ids": [308, 205], "dimension": "quiet"}
        with TestClient(app) as client:
            self.assertEqual(client.post(REVIEW_PATH, json=payload).status_code, 401)
            self.assertEqual(client.post(REVIEW_PATH, headers=self.headers,
                                          json={**payload, "shop_ids": [205, 205]}).status_code, 422)
            with patch.object(app.state, "review_lookup", side_effect=lookup) as see:
                first = client.post(REVIEW_PATH, headers=self.headers, json=payload)
                self.assertEqual(first.headers[REQUEST_ID_HEADER], "java-fixture-123")
                self.assertEqual([row["shopId"] for row in first.json()["reviews"]], [308, 205])
                self.assertEqual(first.json()["reviews"][1]["supporting"], evidence)
                evidence.clear()
                refreshed = client.post(REVIEW_PATH, headers=self.headers, json=payload).json()["reviews"]
                self.assertEqual([row["evidenceStatus"] for row in refreshed], ["UNAVAILABLE", "INSUFFICIENT"])
                self.assertEqual(refreshed[1]["supporting"], [])
                self.assertEqual(see.call_count, 4)
        self.model.assert_not_called()


if __name__ == "__main__":
    unittest.main()
