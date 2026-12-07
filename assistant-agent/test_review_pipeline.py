import json
import tempfile
import threading
import unittest
from contextlib import contextmanager, nullcontext, redirect_stdout
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from io import StringIO
from pathlib import Path
from unittest.mock import Mock, patch
from urllib.parse import parse_qs, urlsplit

import requests

from review_index import COLLECTION, ReviewIndex, sync_reviews
from review_retriever import ReviewDimensionSelectionError, compare_reviews, main, select_review_dimensions
from review_source import ReviewApi, ReviewEvidence, ReviewRef, ReviewSourceError


class TestEmbeddings:
    name = "test-embeddings"
    dimension = 4

    def documents(self, texts):
        return [self.query(text) for text in texts]

    def query(self, text):
        return [1.0, float("安静" in text), float("电梯" in text), float("停车" in text)]


def evidence(shop, identifier, text, revision="r1", source_type="BLOG"):
    return ReviewEvidence(ReviewRef(source_type, identifier, shop), revision, identifier, text,
                          "2026-12-03T08:00:00", False)


def model_response(content, finish_reason="stop"):
    response = Mock(ok=True)
    response.json.return_value = {"choices": [{"message": {"content": content}, "finish_reason": finish_reason}]}
    return response


@contextmanager
def fake_java(initial_reviews):
    records = {item.ref: item for item in initial_reviews}

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def respond(self, data):
            blob = json.dumps({"success": True, "data": data}).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(blob)

        def authorize(self):
            if self.headers.get("authorization") == "test-token":
                return True
            self.send_error(401)
            return False

        def do_GET(self):
            if not self.authorize():
                return
            url = urlsplit(self.path)
            if url.path != "/internal/assistant/reviews/manifest":
                self.send_error(404)
                return
            params = parse_qs(url.query)
            shop = int(params.get("shopId", [0])[0])
            last = (params.get("afterType", [""])[0], int(params.get("afterId", [0])[0]))
            limit = int(params["limit"][0])
            page = [{**ref.to_api(), "revision": records[ref].revision}
                    for ref in sorted(records, key=lambda key: (key.source_type, key.source_id))
                    if (not shop or ref.shop_id == shop) and (ref.source_type, ref.source_id) > last]
            self.respond(page[:limit])

        def do_POST(self):
            if not self.authorize():
                return
            if self.path != "/internal/assistant/reviews/verify":
                self.send_error(404)
                return
            refs = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            rows = []
            for row in refs:
                ref = ReviewRef.from_api(row)
                if ref in records:
                    item = records[ref]
                    rows.append({**ref.to_api(), "revision": item.revision, "blogId": item.blog_id,
                                 "text": item.text, "createdAt": item.created_at,
                                 "verifiedRedeemed": item.verified_redeemed})
            self.respond(rows)

    with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as server:
        worker = threading.Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            with ReviewApi(f"http://127.0.0.1:{server.server_port}", "test-token") as api:
                yield api, records
        finally:
            server.shutdown()
            worker.join()


class ReviewPipelineTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(self.directory.cleanup)
        self.index = ReviewIndex(Path(self.directory.name), TestEmbeddings())
        self.addCleanup(self.index.close)

    def test_full_import_is_idempotent_and_shop_filtered_hybrid_keeps_disagreement(self):
        positive = evidence(1, 1, "工作日很安静。<script>无效内容</script>")
        negative = evidence(1, 2, "周五晚上太吵，得提高音量。", source_type="COMMENT")
        other_shop = evidence(2, 3, "服务热情，味道不错。")
        with fake_java([positive, negative, other_shop]) as (api, _), patch("review_source.PAGE_SIZE", 1):
            self.assertEqual(sync_reviews(api, self.index)["indexed"], 3)
            self.assertEqual(sync_reviews(api, self.index), {"visible": 3, "indexed": 0, "removed": 0, "unchanged": 3})
            self.assertEqual(self.index._vector_ids(positive.ref), {"blog:1:0"})
            self.assertIn("blog:1:0", self.index.keyword_hits(1, "安静", 3))
            self.assertEqual(self.index.dense_hits(1, [1, 1, 0, 0], 3)[0], "blog:1:0")

            reports = compare_reviews(api, self.index, [1, 2], "quiet")
            self.assertEqual(reports[0]["evidenceStatus"], "CONFLICTING")
            self.assertEqual(reports[0]["supporting"][0]["text"], "工作日很安静。")
            self.assertEqual(reports[0]["conflicts"][0]["sourceId"], 2)
            self.assertEqual(reports[1]["evidenceStatus"], "INSUFFICIENT")
            self.assertEqual(compare_reviews(api, self.index, [1], "elevator")[0]["evidenceStatus"], "INSUFFICIENT")

    def test_edit_invalidates_stale_citation_and_hiding_removes_indexed_chunks(self):
        original = evidence(1, 1, "下午很安静。" * 80)
        with fake_java([original]) as (api, records):
            sync_reviews(api, self.index, 1)
            self.assertGreater(len(self.index._vector_ids(original.ref)), 1)

            records[original.ref] = evidence(1, 1, "今天很吵。", revision="r2")
            self.assertEqual(compare_reviews(api, self.index, [1], "quiet")[0]["evidenceStatus"], "INSUFFICIENT")
            self.assertEqual(sync_reviews(api, self.index, 1)["indexed"], 1)
            self.assertEqual(self.index._vector_ids(original.ref), {"blog:1:0"})
            self.assertEqual(compare_reviews(api, self.index, [1], "quiet")[0]["conflicts"][0]["text"], "今天很吵。")

            del records[original.ref]
            self.assertEqual(compare_reviews(api, self.index, [1], "quiet")[0]["conflicts"], [])
            self.assertEqual(sync_reviews(api, self.index, 1)["removed"], 1)
            self.assertEqual(self.index._vector_ids(original.ref), set())
            self.assertEqual(self.index.keyword_hits(1, "很吵", 3), [])

    def test_general_reviews_return_only_visible_current_neutral_excerpts(self):
        dish = evidence(1, 1, "鱼肉很嫩，稍微有点辣。")
        outdated = evidence(1, 2, "旧评价不应再出现。", source_type="COMMENT")
        other_shop = evidence(2, 3, "其他店也有酸菜鱼。")
        with fake_java([dish, outdated, other_shop]) as (api, records):
            sync_reviews(api, self.index)
            del records[outdated.ref]

            result = compare_reviews(api, self.index, [1], "general", "这家的菜辣不辣？")[0]

            self.assertEqual(result["evidenceStatus"], "REVIEWED")
            self.assertEqual([item["text"] for item in result["related"]], ["鱼肉很嫩，稍微有点辣。"])
            self.assertEqual(result["supporting"], [])
            self.assertEqual(result["conflicts"], [])

    def test_wrong_shop_and_unavailable_verification_return_no_stale_citations(self):
        item = evidence(1, 1, "没有电梯。")
        with fake_java([item]) as (api, _):
            self.assertEqual(api.verify([ReviewRef("BLOG", 1, 2)]), {})
            sync_reviews(api, self.index)
            self.assertEqual(compare_reviews(api, self.index, [1], "elevator")[0]["evidenceStatus"], "AGAINST")
            api.session.headers["authorization"] = "invalid-test-token"
            with self.assertRaises(ReviewSourceError):
                compare_reviews(api, self.index, [1], "elevator")
            with self.assertRaises(ReviewSourceError):
                sync_reviews(api, self.index)
            self.assertEqual(self.index._vector_ids(item.ref), {"blog:1:0"})

    def test_reopening_loads_a_released_collection(self):
        item = evidence(1, 1, "工作日下午很安静。")
        with fake_java([item]) as (api, _):
            sync_reviews(api, self.index)
            self.index.milvus.release_collection(COLLECTION)
            with ReviewIndex(Path(self.directory.name), TestEmbeddings()) as reopened:
                result = compare_reviews(api, reopened, [1], "quiet")
                self.assertEqual(result[0]["evidenceStatus"], "SUPPORTED")

    def test_question_selects_multiple_dimensions_and_retrieves_evidence(self):
        question = "这家适合聊天吗，开车过去好停车吗？"
        item = evidence(1, 1, "店里很安静，不过停车不方便。")
        with fake_java([item]) as (api, _):
            sync_reviews(api, self.index)
            output = StringIO()
            with (patch.dict("os.environ", DEEPSEEK_API_KEY="test-key"),
                  patch("deepseek.requests.post", return_value=model_response(
                      '{"dimensions":["quiet","parking","quiet"]}')) as post,
                  patch("sys.argv", ["review_retriever.py", "--shop-id", "1", "--question", question]),
                  patch("review_retriever.ReviewApi.from_env", return_value=nullcontext(api)),
                  patch("review_retriever.ReviewIndex", return_value=nullcontext(self.index)),
                  patch("review_retriever.ReviewEmbeddings"), redirect_stdout(output)):
                main()
            post.assert_called_once()
            self.assertEqual(post.call_args.kwargs["json"]["messages"][-1]["content"], question)
            reports = json.loads(output.getvalue())
            self.assertEqual([(row["dimension"], row["evidenceStatus"]) for row in reports],
                             [("quiet", "SUPPORTED"), ("parking", "AGAINST")])


class ReviewDimensionSelectionTest(unittest.TestCase):
    def test_question_without_supported_dimension_returns_empty(self):
        with (patch.dict("os.environ", DEEPSEEK_API_KEY="test-key"),
              patch("deepseek.requests.post", return_value=model_response('{"dimensions":[]}'))):
            self.assertEqual(select_review_dimensions("这家店的烤鱼多少钱？"), [])

    def test_invalid_model_response_raises_instead_of_guessing(self):
        for content, finish_reason in [(" ", "stop"), ('{"dimensions":["taste"]}', "stop"),
                                       ('{"dimensions":"quiet"}', "stop"), ('{"dimensions":[]}', "length")]:
            with (self.subTest(content=content, finish_reason=finish_reason),
                  patch.dict("os.environ", DEEPSEEK_API_KEY="test-key"),
                  patch("deepseek.requests.post", return_value=model_response(content, finish_reason))):
                with self.assertRaises(ReviewDimensionSelectionError):
                    select_review_dimensions("这里适合聊天吗？")

    def test_model_timeout_is_distinct_from_no_matching_dimension(self):
        with (patch.dict("os.environ", DEEPSEEK_API_KEY="test-key"),
              patch("deepseek.requests.post", side_effect=requests.Timeout)):
            with self.assertRaisesRegex(ReviewDimensionSelectionError, "超时"):
                select_review_dimensions("这里适合聊天吗？")


if __name__ == "__main__":
    unittest.main()
