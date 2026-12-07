import json
import unittest
from unittest.mock import Mock, patch

import requests
from langgraph.checkpoint.memory import InMemorySaver

from extract_intent import run_assistant_turn
from graph import AssistantContext, build_assistant_graph
from java_client import JavaClient, JavaTimeoutError, ShopSearchResult
from session import build_thread_id


class IntentExtractionTest(unittest.TestCase):
    def setUp(self):
        self.java = Mock(spec=JavaClient)
        self.lookup = Mock()
        self.context = AssistantContext(java=self.java, review_lookup=self.lookup)
        self.graph = build_assistant_graph(InMemorySaver())
        self.thread = {"configurable": {"thread_id": build_thread_id(101, "dinner-001")}}
        self.search_request = {
            "typeId": 1, "x": 120.149192, "y": 30.316078, "radiusMeters": 2000,
            "arrivalTime": "2026-12-06T18:30:00+08:00", "current": 2, "people": 3,
            "budgetPerPersonCents": 10000,
        }
        self.enterContext(patch.dict("os.environ", DEEPSEEK_API_KEY="test-key"))
        self.send = self.enterContext(patch("deepseek.requests.post"))

    def respond(self, proposal):
        response = Mock(ok=True)
        response.json.return_value = {
            "choices": [{"finish_reason": "stop", "message": {"content": json.dumps(proposal)}}]
        }
        self.send.return_value = response

    def seed_candidates(self):
        self.java.search_shops.return_value = ShopSearchResult([{"id": 101}, {"id": 205}, {"id": 308}], 8)
        self.graph.invoke({"intent": {"action": "search_shops", "search_request": self.search_request}},
                          self.thread, context=self.context)
        self.java.reset_mock()

    def invoke(self, message, **kwargs):
        return run_assistant_turn(self.graph, self.context, user_id=101, conversation_id="dinner-001",
                                  message=message, **kwargs)

    def test_coupon_intent_runs_only_matching_shop(self):
        self.seed_candidates()
        self.respond({"action": "check_coupons", "shop_position": 2})
        self.java.verify_shops.return_value = [{"shopId": 205, "coupons": [{"status": "AVAILABLE"}]}]

        output = self.invoke("帮我查一下第二家的优惠券。")

        self.assertEqual(output["result"]["shop"]["shopId"], 205)
        self.java.verify_shops.assert_called_once_with(
            {"shopIds": [205], "arrivalTime": self.search_request["arrivalTime"]})
        self.java.search_shops.assert_not_called()
        self.assertEqual(self.send.call_args.kwargs["json"]["response_format"], {"type": "json_object"})

    def test_short_coupon_question_requires_a_valid_target(self):
        result = self.invoke("第一家有券吗")["result"]
        self.assertEqual(result["status"], "needs_clarification")
        self.assertIn("请先找店", result["message"])

        self.seed_candidates()
        for message in ("有券吗", "第四家有券吗？"):
            with self.subTest(message=message):
                self.assertEqual(self.invoke(message)["result"]["status"], "needs_clarification")
        self.java.verify_shops.assert_not_called()
        self.java.search_shops.assert_not_called()
        self.send.assert_not_called()

    def test_small_talk_replies_without_replacing_search_results(self):
        self.seed_candidates()
        saved = self.graph.get_state(self.thread).values
        self.assertIn("你好", self.invoke("你好！")["result"]["message"])
        self.send.assert_not_called()

        self.respond({"action": "chat", "reply": "熊猫主要吃竹子。"})
        self.assertEqual(self.invoke("熊猫吃什么？")["result"], {"status": "ok", "message": "熊猫主要吃竹子。"})
        self.assertEqual(self.graph.get_state(self.thread).values, saved)
        self.assertEqual(self.java.mock_calls, [])

    def test_nearby_food_uses_page_conditions_without_calling_model(self):
        self.java.search_shops.return_value = ShopSearchResult([{"id": 101}], 1)
        output = self.invoke("附近有什么好吃的店", search_context=self.search_request)
        self.assertEqual(output["result"]["shops"], [{"id": 101}])
        self.java.search_shops.assert_called_once_with({**self.search_request, "current": 1})
        self.send.assert_not_called()

    def test_recommendation_uses_previous_search_and_keeps_shop_positions(self):
        self.seed_candidates()
        shops = [{"id": 205, "name": "桥西茶餐厅", "withinBudget": True},
                 {"id": 101, "name": "运河回声", "withinBudget": False}]
        self.java.search_shops.return_value = ShopSearchResult(shops, 2)

        result = self.invoke("你有什么推荐吗")["result"]

        self.assertIn("第 1 家「桥西茶餐厅」", result["message"])
        self.assertNotIn("运河回声", result["message"])
        self.assertEqual(result["shops"], shops)
        self.java.search_shops.assert_called_once_with({**self.search_request, "current": 1})
        self.send.assert_not_called()

    def test_hotpot_request_applies_cuisine_to_existing_search_and_never_widens(self):
        self.seed_candidates()
        shops = [{"id": 205, "name": "北岸牛肉火锅", "withinBudget": True}]
        self.java.search_shops.return_value = ShopSearchResult(shops, 1)
        self.assertIn("想吃「火锅」", self.invoke("我想吃火锅")["result"]["message"])
        expected = {**self.search_request, "current": 1, "foodKeyword": "火锅"}
        self.java.search_shops.assert_called_once_with(expected)
        self.send.assert_not_called()

        self.java.search_shops.return_value = ShopSearchResult([], 0)
        result = self.invoke("你有什么推荐吗")["result"]
        self.assertEqual(result["shops"], [])
        self.assertIn("没找到和「火锅」匹配的店", result["message"])
        self.assertEqual(self.java.search_shops.call_args.args[0], expected)

    def test_model_extracted_food_keyword_and_price_conditions_are_sent_to_java(self):
        self.respond({"action": "search_shops", "food_keyword": "寿司", "budget_per_person_cents": 6000})
        self.java.search_shops.return_value = ShopSearchResult([], 0)
        context = {**self.search_request, "typeId": 2}
        self.invoke("想找寿司，人均 60 元", search_context=context)
        self.java.search_shops.assert_called_once_with(
            {**self.search_request, "current": 1, "foodKeyword": "寿司", "budgetPerPersonCents": 6000})

    def test_general_reviews_and_unconfigured_topics_use_verified_excerpts(self):
        self.seed_candidates()
        report = {"shopId": 101, "dimension": "general", "evidenceStatus": "REVIEWED",
                  "related": [{"text": "酸菜鱼有点辣，鱼肉嫩。"}]}
        self.lookup.return_value = report
        self.respond({"reply": "这条评价提到鱼肉嫩，酸菜鱼有一点辣。"})
        result = self.invoke("第一家评价怎么样")["result"]
        self.assertEqual(result["reviews"], [report])
        self.assertIn("鱼肉嫩", result["message"])

        self.respond({"action": "check_reviews", "shop_position": 1, "dimension": "taste"})
        intent_response = self.send.return_value
        self.respond({"reply": "有顾客提到酸菜鱼有一点辣。"})
        self.send.side_effect = [intent_response, self.send.return_value]
        result = self.invoke("第一家的菜会不会太辣？")["result"]
        self.assertIn("一点辣", result["message"])
        self.lookup.assert_called_with(101, "general", "第一家的菜会不会太辣？")
        self.assertEqual(self.java.mock_calls, [])

    def test_model_clarify_falls_back_to_natural_response_with_candidate_context(self):
        shops = [{"id": 205, "name": "桥西茶餐厅", "distance": 120}]
        self.java.search_shops.return_value = ShopSearchResult(shops, 1)
        self.invoke("请按页面已确认的条件找店。", search_context=self.search_request)
        self.java.reset_mock()
        self.respond({"action": "clarify"})
        intent_response = self.send.return_value
        self.respond({"reply": "如果希望少走路，可以看看距离约 120 米的桥西茶餐厅。"})
        self.send.side_effect = [intent_response, self.send.return_value]

        result = self.invoke("我不想走太多路，有什么主意？")["result"]

        self.assertEqual(result["status"], "ok")
        self.assertIn("桥西茶餐厅", result["message"])
        sent = json.loads(self.send.call_args.kwargs["json"]["messages"][-1]["content"])
        self.assertEqual(sent["candidate_shops"], [{"position": 1, "name": "桥西茶餐厅", "distance": 120}])
        self.assertEqual(self.java.mock_calls, [])

    def test_explicit_id_must_belong_to_current_candidates(self):
        self.seed_candidates()
        for shop_id in [999, 101]:
            with self.subTest(shop_id=shop_id):
                self.respond({"action": "check_coupons", "shop_id": shop_id})
                self.assertEqual(self.invoke("商家 ID 205 有券吗？")["result"]["status"], "needs_clarification")
        self.java.verify_shops.assert_not_called()

        self.respond({"action": "check_coupons", "shop_id": 205})
        self.java.verify_shops.return_value = [{"shopId": 205}]
        self.assertEqual(self.invoke("商家 ID 205 有券吗？")["result"]["shop"]["shopId"], 205)

    def test_ambiguous_conflicting_and_out_of_range_targets_never_start_graph(self):
        self.seed_candidates()
        saved = self.graph.get_state(self.thread).values
        for message, proposal in [
            ("那家有券吗？", {"action": "check_coupons", "shop_position": 2}),
            ("帮我查一下第二家的优惠券。", {"action": "check_coupons", "shop_position": 1}),
            ("帮我查一下第四家的优惠券。", {"action": "check_coupons", "shop_position": 4}),
            ("帮我查一下第二家的优惠券。", {"action": "check_coupons", "shop_position": 2, "shop_id": 101}),
            ("帮我查一下第二家的优惠券。", {"action": "check_coupons", "shop_position": "2"}),
        ]:
            with self.subTest(message=message, proposal=proposal):
                self.respond(proposal)
                self.assertEqual(self.invoke(message)["result"]["status"], "needs_clarification")
        self.assertEqual(self.java.mock_calls, [])
        self.assertEqual(self.graph.get_state(self.thread).values, saved)

    def test_graph_rechecks_target_when_candidate_order_changes(self):
        self.seed_candidates()
        self.graph.update_state(self.thread, {"candidate_shop_ids": [205, 101, 308]})
        observed = self.graph.invoke(
            {"intent": {"action": "check_coupons", "shop_position": 2, "target_shop_ids": [205]}},
            self.thread, context=self.context)["result"]
        self.assertEqual(observed["status"], "needs_clarification")
        self.java.verify_shops.assert_not_called()

    def test_budget_value_is_grounded_and_reuses_previous_filters(self):
        self.seed_candidates()
        self.respond({"action": "update_budget", "budget_per_person_cents": 80})
        self.assertEqual(self.invoke("人均改成 80 元")["result"]["status"], "needs_clarification")
        self.java.search_shops.assert_not_called()

        self.respond({"action": "update_budget", "budget_per_person_cents": 8000})
        self.java.search_shops.return_value = ShopSearchResult([{"id": 205}], 1)
        self.assertEqual(self.invoke("人均改成 80 元")["result"]["shops"], [{"id": 205}])
        self.java.search_shops.assert_called_once_with(
            {**self.search_request, "budgetPerPersonCents": 8000, "current": 1})

    def test_first_search_uses_confirmed_location_and_category(self):
        self.respond({"action": "search_shops", "radius_meters": 2000, "people": 3,
                      "budget_per_person_cents": 8000, "arrival_time": "2026-12-06T18:30:00+08:00"})
        message = "找附近两公里今晚六点半营业的店，3 人，人均 80 元"
        self.assertEqual(self.invoke(message)["result"]["status"], "needs_clarification")
        self.java.search_shops.assert_not_called()

        self.java.search_shops.return_value = ShopSearchResult([], 0)
        self.assertEqual(self.invoke(message, search_context={"typeId": 1, "x": 120.149192, "y": 30.316078})["result"],
                         {"status": "ok", "shops": [], "total": 0})
        self.java.search_shops.assert_called_once_with(
            {**self.search_request, "budgetPerPersonCents": 8000, "current": 1})

    def test_comparison_extracts_first_two_and_calls_only_the_review_lookup(self):
        self.seed_candidates()
        self.respond({"action": "compare_reviews", "shop_positions": [1, 2], "dimension": "quiet"})
        self.lookup.side_effect = lambda shop_id, dimension, question: {"shopId": shop_id, "dimension": dimension}
        result = self.invoke("前两家哪家更适合聊天？")["result"]
        self.assertEqual(result["reviews"], [{"shopId": 101, "dimension": "quiet"},
                                             {"shopId": 205, "dimension": "quiet"}])
        self.assertEqual(self.lookup.call_count, 2)
        self.assertEqual(self.java.mock_calls, [])

    def test_single_shop_parking_question_checks_only_the_specified_candidate(self):
        self.seed_candidates()
        question = "第一家好停车吗"
        report = {"shopId": 101, "dimension": "parking", "evidenceStatus": "INSUFFICIENT"}
        self.lookup.return_value = report

        self.assertEqual(self.invoke(question)["result"], {"status": "ok", "reviews": [report]})
        self.assertEqual(self.invoke("第四家好停车吗")["result"]["status"], "needs_clarification")
        self.lookup.assert_called_once_with(101, "parking", question)
        self.send.assert_not_called()
        self.assertEqual(self.java.mock_calls, [])

    def test_claim_guidance_uses_checked_shop_without_submitting_any_operation(self):
        self.seed_candidates()
        self.assertEqual(self.invoke("帮我领取")["result"]["status"], "needs_clarification")
        self.java.verify_shops.return_value = [{
            "shopId": 205, "shopName": "演示茶餐厅", "offers": [{"status": "ON_SALE"}], "coupons": [],
        }]
        self.invoke("第二家有券吗")
        self.java.reset_mock()
        saved = self.graph.get_state(self.thread).values

        for message in ("帮我领取", "帮我领券", "领一下", "可以帮我领取这家店的优惠券吗？"):
            with self.subTest(message=message):
                result = self.invoke(message)["result"]
                self.assertEqual(result["status"], "ok")
                self.assertIn("演示茶餐厅", result["message"])
                self.assertIn("试算", result["message"])
                self.assertIn("确认领取", result["message"])
        self.assertEqual(self.graph.get_state(self.thread).values, saved)
        self.assertEqual(self.java.mock_calls, [])
        self.send.assert_not_called()

    def test_timeout_preserves_latest_success_even_after_business_graph_failure(self):
        self.seed_candidates()
        self.respond({"action": "update_budget", "budget_per_person_cents": 8000})
        self.java.search_shops.side_effect = JavaTimeoutError()
        self.assertEqual(self.invoke("预算改成80元")["result"]["status"], "timeout")
        self.java.reset_mock()
        saved = self.graph.get_state(self.thread).values

        self.send.side_effect = requests.Timeout()
        result = self.invoke("帮我查一下第二家的优惠券。")

        self.assertEqual(result["result"]["status"], "timeout")
        self.assertEqual(result["previous_result"]["shops"], [{"id": 101}, {"id": 205}, {"id": 308}])
        self.assertEqual(self.graph.get_state(self.thread).values, saved)
        self.assertEqual(self.java.mock_calls, [])

    def test_invalid_model_json_leaves_state_unchanged(self):
        self.seed_candidates()
        response = Mock(ok=True)
        response.json.return_value = {"choices": [{"finish_reason": "stop", "message": {"content": "  "}}]}
        self.send.return_value = response
        saved = self.graph.get_state(self.thread).values

        result = self.invoke("帮我查一下第二家的优惠券。")

        self.assertEqual(result["result"]["status"], "service_error")
        self.assertIn("previous_result", result)
        self.assertEqual(self.graph.get_state(self.thread).values, saved)
        self.assertEqual(self.java.mock_calls, [])

    def test_batch_question_requires_matching_explicit_id_and_only_reads_batch(self):
        self.respond({"action": "check_claim_batch", "batch_id": 41})
        self.assertEqual(self.invoke("帮我查一下领券批次 42 的结果")["result"]["status"], "needs_clarification")
        self.java.get_claim_batch.assert_not_called()
        self.respond({"action": "check_claim_batch", "batch_id": 42})
        self.java.get_claim_batch.return_value = {
            "batch_id": 42, "status": "partial",
            "items": [{"status": "succeeded"}, {"status": "failed", "failure_code": "COUPON_SOLD_OUT"}],
        }
        result = self.invoke("帮我查一下领券批次 42 的结果")["result"]
        self.assertIn("已到账 1 张，失败 1 张", result["message"])
        self.assertEqual(result["batch"]["items"][1]["failure_code"], "COUPON_SOLD_OUT")
        self.java.get_claim_batch.assert_called_once_with(42)
        self.java.search_shops.assert_not_called()


if __name__ == "__main__":
    unittest.main()
