"""通过黑马点评的 HTTP 接口查询 Java 业务数据。"""

import os
from dataclasses import dataclass
from typing import NotRequired, TypedDict
from urllib.parse import urlsplit

import requests


class ShopSearchRequest(TypedDict):
    """找店请求，字段名与 Java 的 ShopSearchRequest 一致。"""

    typeId: int
    x: float
    y: float
    radiusMeters: int
    arrivalTime: str  # ISO 8601 时间，包含时区偏移。
    current: NotRequired[int]
    people: NotRequired[int]
    budgetPerPersonCents: NotRequired[int]
    foodKeyword: NotRequired[str]


@dataclass(frozen=True)
class ShopSearchResult:
    """当前页的商家和 Java 筛选后的总数。"""

    shops: list[dict]
    total: int


class ShopVerifyRequest(TypedDict):
    """选中的商家和带时区的预计到店时间。"""

    shopIds: list[int]
    arrivalTime: str


class ShopSnapshot(TypedDict):
    """Java 核验得到的营业、套餐和券信息。"""

    shopId: int
    shopName: NotRequired[str]
    publishedHours: NotRequired[str]
    arrivalTime: str
    checkedAt: str
    openingStatus: str
    openingSource: str
    merchantEvidence: NotRequired[dict]
    offers: list[dict]
    coupons: list[dict]


class QuoteRequest(TypedDict):
    """要试算的套餐 ID 和购买数量。"""

    offer_id: int
    quantity: int


class QuoteResult(TypedDict):
    """Java 生成的报价快照，金额字段以分为单位。"""

    quote_id: str
    offer_id: int | str
    quantity: int
    expires_at: str
    original_amount_cents: int
    order_payable_cents: int
    purchase_cost_cents: int
    total_cash_outlay_cents: int
    optimality: str
    coupon_breakdown: list[dict]


class ClaimItemResult(TypedDict):
    """一张券的领取结果，成功时可有券包 ID，失败时可有原因代码。"""

    claim_item_id: int | str
    coupon_id: int | str
    status: str
    user_coupon_id: NotRequired[int | str]
    failure_code: NotRequired[str]


class ClaimBatchResult(TypedDict):
    """批次整体状态及每张券的领取结果。"""

    batch_id: int | str
    status: str
    items: list[ClaimItemResult]


class JavaClientError(RuntimeError):
    """Java 请求失败或响应格式无效。"""


class JavaBusinessError(JavaClientError):
    """Java 返回 success=false，业务层拒绝了这次请求。"""


class JavaTimeoutError(JavaClientError):
    """连接 Java 或等待 Java 响应超时。"""


class JavaClient:
    def __init__(self, base_url: str, token: str) -> None:
        """创建绑定当前登录用户的 HTTP 会话。"""
        if not token:
            raise JavaClientError("请将黑马点评登录 Token 配置到 HMDP_TOKEN")
        self.base_url = base_url.rstrip("/")
        self.session = requests.Session()
        self.session.headers["authorization"] = token
        if urlsplit(base_url).hostname in {"127.0.0.1", "localhost", "::1"}:
            self.session.trust_env = False

    @classmethod
    def from_env(cls) -> "JavaClient":
        """读取本地联调用的 HMDP_BASE_URL 和 HMDP_TOKEN。"""
        return cls(os.getenv("HMDP_BASE_URL", "http://127.0.0.1:8081"), os.getenv("HMDP_TOKEN", ""))

    def __enter__(self) -> "JavaClient":
        return self

    def __exit__(self, *exc_info) -> None:
        self.session.close()

    def search_shops(self, request: ShopSearchRequest) -> ShopSearchResult:
        """按指定条件找店，保留 Java 排好的顺序及分页总数。"""
        result = self._request("POST", "/internal/assistant/shops/search",
                               require_food_filter=bool(request.get("foodKeyword")), json=request)
        shops = result.get("data")
        total = result.get("total")
        if not isinstance(shops, list) or type(total) is not int or total < 0:
            raise JavaClientError("Java 找店接口没有返回有效的商家列表和总数")
        for shop in shops:
            if not isinstance(shop, dict) or type(shop.get("id")) is not int or shop["id"] <= 0:
                raise JavaClientError("Java 找店接口返回了无效的商家 ID")
        return ShopSearchResult(shops=shops, total=total)

    def verify_shops(self, request: ShopVerifyRequest) -> list[ShopSnapshot]:
        """按商家批量核验，到店时间和状态来源以 Java 返回的快照为准。"""
        result = self._request("POST", "/internal/assistant/shops/verify", json=request)
        snapshots = result.get("data")
        if not isinstance(snapshots, list):
            raise JavaClientError("Java 商家核验接口没有返回有效的快照列表")
        for snapshot in snapshots:
            if (not isinstance(snapshot, dict)
                    or type(snapshot.get("shopId")) is not int
                    or not all(isinstance(snapshot.get(key), str)
                               for key in ("arrivalTime", "checkedAt", "openingStatus", "openingSource"))
                    or not isinstance(snapshot.get("offers"), list)
                    or not isinstance(snapshot.get("coupons"), list)):
                raise JavaClientError("Java 商家核验接口返回了无效的商家快照")
        # Java 为每个去重后的请求 ID 返回一条快照，找不到时也会返回 NOT_FOUND。
        if [row["shopId"] for row in snapshots] != list(dict.fromkeys(request["shopIds"])):
            raise JavaClientError("Java 返回的商家快照与请求的商家不一致")
        return snapshots

    def create_quote(self, request: QuoteRequest) -> QuoteResult:
        """发起套餐试算，返回 Java 生成的快照及逐券明细。"""
        result = self._request("POST", "/checkout/quotes", json=request)
        quote = result.get("data")
        amount_fields = ("original_amount_cents", "order_payable_cents", "purchase_cost_cents",
                         "total_cash_outlay_cents")
        if (not isinstance(quote, dict)
                or not all(isinstance(quote.get(key), str) and quote[key]
                           for key in ("quote_id", "expires_at", "optimality"))
                or str(quote.get("offer_id")) != str(request["offer_id"])
                or quote.get("quantity") != request["quantity"]
                or not all(type(quote.get(key)) is int and quote[key] >= 0 for key in amount_fields)
                or not isinstance(quote.get("coupon_breakdown"), list)):
            raise JavaClientError("Java 试算接口返回了无效的报价快照")
        return quote

    def get_claim_batch(self, batch_id: int) -> ClaimBatchResult:
        """查询当前登录用户已有的领券批次及单券明细。"""
        if type(batch_id) is not int or batch_id <= 0:
            raise ValueError("领券批次 ID 必须是正整数")
        result = self._request("GET", f"/coupon-claim-batches/{batch_id}")
        batch = result.get("data")
        if (not isinstance(batch, dict)
                or str(batch.get("batch_id")) != str(batch_id)
                or not isinstance(batch.get("status"), str)
                or not isinstance(batch.get("items"), list)):
            raise JavaClientError("Java 批次查询接口返回了无效的领券批次")
        return batch

    def _request(self, method: str, path: str, *, require_food_filter: bool = False, **kwargs) -> dict:
        """检查 HTTP 请求和 Result 业务响应，再把成功结果交给调用方。"""
        try:
            response = self.session.request(
                method, self.base_url + path, timeout=(5, 20), allow_redirects=False, **kwargs
            )
        except requests.Timeout as cause:
            raise JavaTimeoutError("Java 业务接口请求超时") from cause
        except requests.RequestException as cause:
            raise JavaClientError("无法连接 Java 业务接口") from cause

        status = response.status_code
        # 找店请求格式有问题时，Java 会用 HTTP 400 返回同样的 Result。
        if not 200 <= status < 300 and status != 400:
            raise JavaClientError(f"Java 业务接口返回 HTTP {status}")
        try:
            result = response.json()
        except ValueError as cause:
            raise JavaClientError(f"Java 业务接口未返回有效 JSON（HTTP {status}）") from cause

        if isinstance(result, dict) and result.get("success") is False:
            raise JavaBusinessError(result.get("errorMsg") or "Java 业务校验失败")
        if not isinstance(result, dict) or result.get("success") is not True or status == 400:
            raise JavaClientError(f"Java 业务响应格式无效（HTTP {status}）")
        if require_food_filter and response.headers.get("X-Hmdp-Food-Filter") != "applied":
            raise JavaBusinessError("当前 Java 服务还未加载菜品筛选，请重启 Java 后重试。")
        return result
