"""评价原文只由 Java 的可见性规则判定。"""

import os
from dataclasses import dataclass
from itertools import islice
from urllib.parse import urlsplit

import requests


PAGE_SIZE = 100


class ReviewSourceError(RuntimeError):
    """Java 原文接口调用失败或返回了无法识别的数据。"""


@dataclass(frozen=True)
class ReviewRef:
    source_type: str
    source_id: int
    shop_id: int

    def __post_init__(self) -> None:
        """对象创建后校验评价来源类型、原文 ID 和商家 ID。"""
        if self.source_type not in {"BLOG", "COMMENT"} or not all(
                isinstance(value, int) and value > 0 for value in (self.source_id, self.shop_id)):
            raise ValueError("评价来源必须包含有效的类型、商家 ID 和原文 ID")

    @property
    def key(self) -> str:
        """生成索引使用的原文标识，例如 blog:5。"""
        return f"{self.source_type.lower()}:{self.source_id}"

    @classmethod
    def from_key(cls, key: str, shop_id: int) -> "ReviewRef":
        """用索引里的原文标识和商家 ID 还原评价引用。"""
        source_type, source_id = key.split(":", maxsplit=1)
        return cls(source_type.upper(), int(source_id), shop_id)

    @classmethod
    def from_api(cls, row: dict) -> "ReviewRef":
        """从 Java 返回的 JSON 字典中提取评价的三个身份字段。"""
        return cls(row["sourceType"], row["sourceId"], row["shopId"])

    def to_api(self) -> dict:
        """把评价引用转成符合 Java 接口字段名的请求字典。"""
        return {"sourceType": self.source_type, "sourceId": self.source_id, "shopId": self.shop_id}


@dataclass(frozen=True)
class ReviewEvidence:
    ref: ReviewRef
    revision: str
    blog_id: int
    text: str
    created_at: str
    verified_redeemed: bool
    title: str | None = None

    @classmethod
    def from_api(cls, row: dict) -> "ReviewEvidence":
        """把 Java 返回的引用、正文、版本和核销信息装成评价证据对象。"""
        return cls(ReviewRef.from_api(row), row["revision"], row["blogId"], row["text"],
                   row["createdAt"], row["verifiedRedeemed"], row.get("title"))


class ReviewApi:
    def __init__(self, base_url: str, token: str) -> None:
        """拼接 Java 评价接口地址，并创建带登录 Token 的 HTTP 会话。"""
        if not token:
            raise ReviewSourceError("请将黑马点评登录 Token 配置到 HMDP_TOKEN")
        self.url = base_url.rstrip("/") + "/internal/assistant/reviews"
        self.session = requests.Session()
        self.session.headers["authorization"] = token
        if urlsplit(base_url).hostname in {"127.0.0.1", "localhost", "::1"}:
            self.session.trust_env = False

    @classmethod
    def from_env(cls) -> "ReviewApi":
        """从环境变量读取 Java 地址和登录 Token，创建评价客户端。"""
        return cls(os.getenv("HMDP_BASE_URL", "http://127.0.0.1:8081"), os.getenv("HMDP_TOKEN", ""))

    def __enter__(self) -> "ReviewApi":
        """进入 with 代码块时，把当前客户端交给 as 后面的变量。"""
        return self

    def __exit__(self, *exc_info) -> None:
        """退出 with 代码块时关闭 HTTP 会话。"""
        self.session.close()

    def manifest(self, shop_id: int | None = None) -> dict[ReviewRef, str]:
        """从 Java 分页获取可见评价，返回每条引用对应的当前版本。"""
        params = {"limit": PAGE_SIZE}
        if shop_id is not None:
            params["shopId"] = shop_id
        manifest = {}
        previous_cursor = ("", 0)
        while True:
            page = self._request("GET", "/manifest", params=params)
            try:
                for row in page:
                    reference = ReviewRef.from_api(row)
                    cursor = (reference.source_type, reference.source_id)
                    if cursor <= previous_cursor or (shop_id is not None and reference.shop_id != shop_id):
                        raise ReviewSourceError("Java 返回的评价游标或商家归属异常")
                    previous_cursor = cursor
                    manifest[reference] = row["revision"]
            except (KeyError, TypeError, ValueError) as cause:
                raise ReviewSourceError("Java 返回的评价清单格式错误") from cause
            if len(page) < PAGE_SIZE:
                return manifest
            params["afterType"], params["afterId"] = previous_cursor

    def verify(self, references) -> dict[ReviewRef, ReviewEvidence]:
        """将评价引用去重后分批交给 Java 复核，返回仍可见的原文。"""
        verified = {}
        remaining = iter(dict.fromkeys(references))
        while batch := list(islice(remaining, PAGE_SIZE)):
            rows = self._request("POST", "/verify", json=[ref.to_api() for ref in batch])
            requested = set(batch)
            try:
                for row in rows:
                    evidence = ReviewEvidence.from_api(row)
                    if evidence.ref not in requested:
                        raise ReviewSourceError("Java 复核返回了请求范围以外的评价")
                    verified[evidence.ref] = evidence
            except (KeyError, TypeError, ValueError) as cause:
                raise ReviewSourceError("Java 返回的评价原文格式错误") from cause
        return verified

    def _request(self, method: str, path: str, **kwargs) -> list:
        """发送 HTTP 请求，检查状态码和 Java 的业务响应，再取出 data 列表。"""
        try:
            response = self.session.request(method, self.url + path, timeout=(5, 20), **kwargs)
            response.raise_for_status()
            result = response.json()
        except (requests.RequestException, ValueError) as cause:
            raise ReviewSourceError(f"Java 评价接口调用失败：{cause}") from cause
        if not isinstance(result, dict) or result.get("success") is not True or not isinstance(result.get("data"), list):
            raise ReviewSourceError("Java 评价接口没有返回有效的评价列表")
        return result["data"]
