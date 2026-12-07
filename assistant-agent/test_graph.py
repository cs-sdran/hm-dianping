import tempfile
import unittest
from pathlib import Path
from threading import Barrier
from unittest.mock import Mock

from langgraph.checkpoint.sqlite import SqliteSaver
from milvus_lite.server_manager import server_manager_instance

from graph import AssistantContext, build_assistant_graph
from java_client import JavaBusinessError, JavaClient, JavaTimeoutError, ShopSearchRequest, ShopSearchResult
from review_index import ReviewIndex, sync_reviews
from review_retriever import create_shop_review_lookup
from review_source import ReviewSourceError
from session import build_thread_id
from test_review_pipeline import TestEmbeddings, evidence, fake_java


class AssistantGraphTest(unittest.TestCase):
    def setUp(self):
        self.directory = self.enterContext(tempfile.TemporaryDirectory())
        self.checkpoint = str(Path(self.directory) / "sessions.sqlite")
        self.saver = self.enterContext(SqliteSaver.from_conn_string(self.checkpoint))
        self.graph = build_assistant_graph(self.saver)
        self.config = {"configurable": {"thread_id": build_thread_id(101, "dinner-001")}}
        self.java = Mock(spec=JavaClient)
        self.lookup = Mock()
        self.context = AssistantContext(java=self.java, review_lookup=self.lookup)
        self.request: ShopSearchRequest = {
            "typeId": 1, "x": 120.149192, "y": 30.316078, "radiusMeters": 2000,
            "arrivalTime": "2026-12-06T18:30:00+08:00", "current": 2,
            "people": 3, "budgetPerPersonCents": 10000,
        }

    def invoke(self, action, **fields):
        return self.graph.invoke({"intent": {"action": action, **fields}},
                                 self.config, context=self.context)["result"]

    def seed_candidates(self):
        self.java.search_shops.return_value = ShopSearchResult(shops=[{"id": 101}, {"id": 205}, {"id": 308}], total=8)
        self.invoke("search_shops", search_request=self.request)
        self.java.reset_mock()

    def test_coupon_question_only_verifies_second_shop_even_after_reopening_sqlite(self):
        self.seed_candidates()
        shop = {"shopId": 205, "offers": [{"offerId": 20}], "coupons": [{"status": "AVAILABLE"}]}
        self.java.verify_shops.return_value = [shop]
        with SqliteSaver.from_conn_string(self.checkpoint) as reopened:
            graph = build_assistant_graph(reopened)
            result = graph.invoke({"intent": {"action": "check_coupons", "shop_position": 2}},
                                  self.config, context=self.context)["result"]
        self.assertEqual(result, {"status": "ok", "shop": shop})
        self.java.verify_shops.assert_called_once_with({"shopIds": [205], "arrivalTime": self.request["arrivalTime"]})
        self.java.search_shops.assert_not_called()
        self.lookup.assert_not_called()

    def test_update_budget_uses_previous_conditions_and_replaces_display_order(self):
        self.seed_candidates()
        self.java.search_shops.return_value = ShopSearchResult(shops=[{"id": 308}, {"id": 101}], total=2)

        result = self.invoke("update_budget", budget_per_person_cents=8000)

        updated_request = {**self.request, "budgetPerPersonCents": 8000, "current": 1}
        self.java.search_shops.assert_called_once_with(updated_request)
        self.java.verify_shops.assert_not_called()
        self.lookup.assert_not_called()
        self.assertEqual(result, {"status": "ok", "shops": [{"id": 308}, {"id": 101}], "total": 2})
        state = self.graph.get_state(self.config).values
        self.assertEqual(state["search_request"], updated_request)
        self.assertEqual(state["candidate_shop_ids"], [308, 101])

    def test_search_preserves_prior_state_on_timeout_or_business_error(self):
        self.seed_candidates()
        for failure, status in [(JavaTimeoutError(), "timeout"), (JavaBusinessError("条件有误"), "business_error")]:
            with self.subTest(status=status):
                self.java.search_shops.side_effect = failure
                self.assertEqual(self.invoke("update_budget", budget_per_person_cents=8000)["status"], status)
                state = self.graph.get_state(self.config).values
                self.assertEqual(state["search_request"], self.request)
                self.assertEqual(state["candidate_shop_ids"], [101, 205, 308])

    def test_empty_search_is_success_and_clears_old_candidates(self):
        self.seed_candidates()
        self.java.search_shops.return_value = ShopSearchResult(shops=[], total=0)
        self.assertEqual(self.invoke("update_budget", budget_per_person_cents=0),
                         {"status": "ok", "shops": [], "total": 0})
        self.assertEqual(self.graph.get_state(self.config).values["candidate_shop_ids"], [])
        self.assertEqual(self.invoke("check_coupons", shop_position=2)["status"], "needs_clarification")
        self.java.verify_shops.assert_not_called()

    def test_invalid_followups_do_not_call_any_backend(self):
        self.assertEqual(self.invoke("update_budget", budget_per_person_cents=8000)["status"], "needs_clarification")
        self.seed_candidates()
        self.assertEqual(self.invoke("check_coupons", shop_position=4)["status"], "needs_clarification")
        self.assertEqual(self.invoke("update_budget", budget_per_person_cents=-1)["status"], "needs_clarification")
        self.assertEqual(self.invoke("compare_reviews", shop_positions=[1, 1], dimension="quiet")["status"],
                         "needs_clarification")
        self.assertEqual(self.invoke("compare_reviews", shop_positions=[1, 2], dimension="taste")["status"],
                         "needs_clarification")
        self.assertEqual(self.java.mock_calls, [])
        self.lookup.assert_not_called()

    def test_reviews_run_in_parallel_and_keep_request_order_without_stale_results(self):
        self.seed_candidates()
        ready = Barrier(2, timeout=5)

        def lookup(shop_id, dimension, question):
            ready.wait()
            return {"shopId": shop_id, "dimension": dimension, "evidenceStatus": "INSUFFICIENT"}

        self.lookup.side_effect = lookup
        for positions, expected in [([3, 1], [308, 101]), ([2, 3], [205, 308])]:
            with self.subTest(positions=positions):
                result = self.invoke("compare_reviews", shop_positions=positions, dimension="quiet")
                self.assertEqual(result["status"], "ok")
                self.assertEqual([report["shopId"] for report in result["reviews"]], expected)
        self.assertEqual(self.lookup.call_count, 4)
        self.assertEqual(self.java.mock_calls, [])

    def test_unverifiable_review_is_reported_separately_from_insufficient_evidence(self):
        self.seed_candidates()

        def lookup(shop_id, dimension, question):
            if shop_id == 205:
                raise ReviewSourceError("Java 核验失败")
            return {"shopId": shop_id, "dimension": dimension, "evidenceStatus": "INSUFFICIENT"}

        self.lookup.side_effect = lookup
        result = self.invoke("compare_reviews", shop_positions=[1, 2], dimension="quiet")
        self.assertEqual(result["status"], "partial")
        self.assertEqual(result["unavailable_shop_ids"], [205])
        self.assertEqual(result["reviews"][0]["evidenceStatus"], "INSUFFICIENT")

        self.lookup.side_effect = ReviewSourceError("Java 核验失败")
        result = self.invoke("compare_reviews", shop_positions=[1, 2], dimension="quiet")
        self.assertEqual(result["status"], "service_error")
        self.assertEqual(result["reviews"], [])

    def test_parallel_branch_uses_real_review_index_and_current_source_verification(self):
        self.seed_candidates()
        index_dir = Path(self.directory) / "index"
        # Lite keeps its server for this path alive after individual clients close.
        self.addCleanup(server_manager_instance.release_server, str((index_dir / "reviews.db").resolve()))
        embeddings = TestEmbeddings()
        first = evidence(101, 1, "工作日很安静。")
        second = evidence(205, 2, "周末很吵。")
        other = evidence(308, 3, "环境安静。")
        with fake_java([first, second, other]) as (source, records):
            with ReviewIndex(index_dir, embeddings) as index:
                sync_reviews(source, index)
            del records[first.ref]
            lookup = create_shop_review_lookup(source.url.removesuffix("/internal/assistant/reviews"), "test-token",
                                               index_dir, embeddings=embeddings)
            self.context = AssistantContext(java=self.java, review_lookup=lookup)
            result = self.invoke("compare_reviews", shop_positions=[1, 2], dimension="quiet")
        self.assertEqual(result["status"], "ok")
        self.assertEqual([(row["shopId"], row["evidenceStatus"]) for row in result["reviews"]],
                         [(101, "INSUFFICIENT"), (205, "AGAINST")])
        self.assertEqual(result["reviews"][1]["conflicts"][0]["sourceId"], 2)
        self.assertEqual(self.java.mock_calls, [])


if __name__ == "__main__":
    unittest.main()
