"""按已经确认的意图执行找店、查券和评价对比。"""

from collections.abc import Callable
from dataclasses import dataclass
from operator import or_
from typing import Annotated, Literal, TypedDict

from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.graph import END, START, StateGraph
from langgraph.runtime import Runtime
from langgraph.types import Overwrite, Send

from intent import AssistantIntent
from java_client import ClaimBatchResult, JavaBusinessError, JavaClient, JavaClientError, JavaTimeoutError, ShopSearchRequest, ShopSnapshot
from review_retriever import DIMENSIONS, GENERAL_REVIEW
from review_source import ReviewSourceError
from state import AssistantState, resolve_shop_id


@dataclass(frozen=True)
class AssistantContext:
    """每轮调用的客户端和评价查询能力，不写入会话数据库。"""

    java: JavaClient
    review_lookup: Callable[[int, str, str | None], dict]


class AssistantTurn(TypedDict):
    intent: AssistantIntent


class TurnResult(TypedDict, total=False):
    status: Literal["ok", "needs_clarification", "business_error", "timeout", "service_error", "partial"]
    message: str
    shops: list[dict]
    total: int
    shop: ShopSnapshot
    reviews: list[dict]
    unavailable_shop_ids: list[int]
    batch: ClaimBatchResult


class AssistantOutput(TypedDict):
    result: TurnResult


class ReviewJob(TypedDict):
    shop_id: int
    dimension: str
    question: str | None


class GraphState(AssistantState, AssistantTurn, AssistantOutput, total=False):
    last_successful_result: TurnResult
    review_jobs: list[ReviewJob]
    reviews_by_shop: Annotated[dict[int, dict | None], or_]


def route_turn(state: GraphState) -> str:
    """根据本轮意图选择唯一的业务入口。"""
    action = state["intent"]["action"]
    return {
        "search_shops": "search",
        "update_budget": "search",
        "recommend_shops": "search",
        "check_coupons": "check_coupons",
        "check_reviews": "prepare_comparison",
        "compare_reviews": "prepare_comparison",
        "check_claim_batch": "check_claim_batch",
    }.get(action, "clarify")


def clarification(message: str) -> AssistantOutput:
    return {"result": {"status": "needs_clarification", "message": message}}


def clarify_action(state: GraphState) -> AssistantOutput:
    return clarification("请确认要找店、修改预算、查某家店的券，还是对比两家评价。")


def java_failure(cause: JavaClientError) -> AssistantOutput:
    if isinstance(cause, JavaTimeoutError):
        return {"result": {"status": "timeout", "message": "Java 查询超时，请稍后重试。"}}
    if isinstance(cause, JavaBusinessError):
        return {"result": {"status": "business_error", "message": str(cause)}}
    return {"result": {"status": "service_error", "message": "Java 业务服务暂时不可用。"}}


def search(state: GraphState, runtime: Runtime[AssistantContext]) -> dict:
    """首次找店或只改预算，查询成功后才替换会话里的候选。"""
    intent = state["intent"]
    if intent["action"] == "update_budget":
        previous = state.get("search_request")
        if previous is None:
            return clarification("请先提供找店条件，再调整预算。")
        budget = intent.get("budget_per_person_cents")
        if type(budget) is not int or budget < 0:
            return clarification("请提供有效的人均预算。")
        request: ShopSearchRequest = {**previous, "budgetPerPersonCents": budget, "current": 1}
    elif intent["action"] == "recommend_shops":
        previous = intent.get("search_request") or state.get("search_request")
        if previous is None:
            return clarification("你想找哪一类店？可以在「找店设置」确认类别和位置，我再推荐。")
        request = {**previous, "current": 1}
    else:
        request = intent.get("search_request")
        if request is None:
            return clarification("请提供位置、商家类型、搜索半径和到店时间。")

    try:
        page = runtime.context.java.search_shops(request)
    except JavaClientError as cause:
        return java_failure(cause)
    result: TurnResult = {"status": "ok", "shops": page.shops, "total": page.total}
    food_keyword = request.get("foodKeyword")
    if food_keyword and page.total == 0:
        result["message"] = f"在当前范围和到店时间内，没找到和「{food_keyword}」匹配的店。可以扩大搜索范围或换个时间。"
    if intent["action"] == "recommend_shops":
        has_budget = request.get("budgetPerPersonCents") is not None
        picks = [f"第 {position} 家「{shop['name']}」" for position, shop in enumerate(page.shops, start=1)
                 if shop.get("name") and (not has_budget or shop.get("withinBudget") is True)]
        if picks:
            criteria = "人均预算和距离" if has_budget else "距离"
            topic = f"想吃「{food_keyword}」的话，" if food_keyword else ""
            result["message"] = f"{topic}按{criteria}，可以优先看看{'、'.join(picks[:3])}。"
    return {
        "search_request": request,
        "candidate_shop_ids": [shop["id"] for shop in page.shops],
        "candidate_shops": page.shops,
        "result": result,
    }


def check_coupons(state: GraphState, runtime: Runtime[AssistantContext]) -> AssistantOutput:
    """沿用上次的到店时间，仅核验用户指定的那一家店。"""
    position = state["intent"].get("shop_position")
    shop_id = resolve_shop_id(state, position) if type(position) is int else None
    if shop_id is None:
        return clarification("请从上一次展示的商家中指定一家。")
    expected = state["intent"].get("target_shop_ids")
    if expected is not None and expected != [shop_id]:
        return clarification("商家列表已更新，请重新选择要查券的商家。")
    arrival_time = state.get("search_request", {}).get("arrivalTime")
    if not arrival_time:
        return clarification("请先确认预计到店时间。")

    try:
        snapshots = runtime.context.java.verify_shops({"shopIds": [shop_id], "arrivalTime": arrival_time})
    except JavaClientError as cause:
        return java_failure(cause)
    return {"result": {"status": "ok", "shop": snapshots[0]}}


def check_claim_batch(state: GraphState, runtime: Runtime[AssistantContext]) -> AssistantOutput:
    batch_id = state["intent"].get("batch_id")
    if type(batch_id) is not int or batch_id <= 0:
        return clarification("请提供领券批次编号。")
    try:
        batch = runtime.context.java.get_claim_batch(batch_id)
    except JavaClientError as cause:
        return java_failure(cause)
    labels = {"processing": "正在处理", "completed": "全部成功", "partial": "部分成功", "failed": "全部失败"}
    items = batch["items"]
    succeeded = sum(item["status"] == "succeeded" for item in items)
    failed = sum(item["status"] == "failed" for item in items)
    pending = len(items) - succeeded - failed
    summary = f"批次 {batch_id} {labels.get(batch['status'], '状态待确认')}。已到账 {succeeded} 张，失败 {failed} 张，待处理 {pending} 张。"
    return {"result": {"status": "ok", "batch": batch, "message": summary}}


def prepare_comparison(state: GraphState) -> dict:
    """确认评价查询的目标来自当前候选列表，并清空上一次的检索结果。"""
    intent = state["intent"]
    positions = intent.get("shop_positions")
    count = 1 if intent["action"] == "check_reviews" else 2
    dimension = intent.get("dimension")
    if not isinstance(dimension, str) or (dimension not in DIMENSIONS and dimension != GENERAL_REVIEW):
        return {"review_jobs": [], **clarification("请选择一个已支持的评价维度。")}
    if not isinstance(positions, list) or len(positions) != count or any(type(p) is not int for p in positions):
        return {"review_jobs": [], **clarification(f"请从上一次展示的列表中指定 {count} 家店。")}
    shop_ids = [resolve_shop_id(state, position) for position in positions]
    if None in shop_ids or len(set(shop_ids)) != count:
        return {"review_jobs": [], **clarification("请选择有效且不重复的商家序号。")}
    expected = intent.get("target_shop_ids")
    if expected is not None and expected != shop_ids:
        return {"review_jobs": [], **clarification("商家列表已更新，请重新选择要查看的商家。")}

    return {
        "review_jobs": [{"shop_id": shop_id, "dimension": dimension, "question": intent.get("question")}
                        for shop_id in shop_ids],
        "reviews_by_shop": Overwrite({}),
    }


def dispatch_reviews(state: GraphState) -> list[Send] | Literal["remember_result"]:
    """为每一家店并行执行一个评价节点。"""
    jobs = state["review_jobs"]
    return [Send("review_shop", job) for job in jobs] if jobs else "remember_result"


def review_shop(job: ReviewJob, runtime: Runtime[AssistantContext]) -> dict:
    """检索单店评价。Java 无法复核时记下失败，不把它当成证据不足。"""
    shop_id = job["shop_id"]
    try:
        report = runtime.context.review_lookup(shop_id, job["dimension"], job["question"])
    except ReviewSourceError:
        return {"reviews_by_shop": {shop_id: None}}
    return {"reviews_by_shop": {shop_id: report}}


def combine_reviews(state: GraphState) -> AssistantOutput:
    """按用户指定的顺序汇总，保留可用证据和失败的商家 ID。"""
    reviews = []
    unavailable = []
    for job in state["review_jobs"]:
        shop_id = job["shop_id"]
        report = state["reviews_by_shop"][shop_id]
        if report is None:
            unavailable.append(shop_id)
        else:
            reviews.append(report)

    if unavailable:
        return {"result": {
            "status": "partial" if reviews else "service_error",
            "message": "部分商家的评价暂时无法核验。" if reviews else "评价暂时无法核验。",
            "reviews": reviews,
            "unavailable_shop_ids": unavailable,
        }}
    return {"result": {"status": "ok", "reviews": reviews}}


def remember_result(state: GraphState) -> dict:
    """给后续失败的轮次保留最近一次成功结果。"""
    result = state["result"]
    return {"last_successful_result": result} if result["status"] == "ok" else {}


def build_assistant_graph(checkpointer: BaseCheckpointSaver | None = None):
    """编译 T28 工作流，可复用 T26 的 SQLite 检查点。"""
    builder = StateGraph(GraphState, input_schema=AssistantTurn, output_schema=AssistantOutput,
                         context_schema=AssistantContext)
    builder.add_node("search", search)
    builder.add_node("check_coupons", check_coupons)
    builder.add_node("check_claim_batch", check_claim_batch)
    builder.add_node("prepare_comparison", prepare_comparison)
    builder.add_node("review_shop", review_shop)
    builder.add_node("combine_reviews", combine_reviews)
    builder.add_node("clarify", clarify_action)
    builder.add_node("remember_result", remember_result)
    builder.add_conditional_edges(START, route_turn,
                                  ["search", "check_coupons", "check_claim_batch", "prepare_comparison", "clarify"])
    builder.add_conditional_edges("prepare_comparison", dispatch_reviews, ["review_shop", "remember_result"])
    builder.add_edge("review_shop", "combine_reviews")
    for node in ("search", "check_coupons", "check_claim_batch", "combine_reviews", "clarify"):
        builder.add_edge(node, "remember_result")
    builder.add_edge("remember_result", END)
    return builder.compile(checkpointer=checkpointer)
