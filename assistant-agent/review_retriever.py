"""按店和维度召回评价，只展示通过 Java 复核的证据。"""

import argparse
import json
import re
import sqlite3
from collections.abc import Callable
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from functools import partial
from pathlib import Path
from threading import Lock

from pymilvus.exceptions import MilvusException

from deepseek import DeepSeekError, request_json
from review_index import DEFAULT_INDEX_DIR, ReviewEmbeddings, ReviewIndex
from review_source import ReviewApi, ReviewSourceError


@dataclass(frozen=True)
class ReviewDimension:
    question: str
    supporting: tuple[str, ...]
    opposing: tuple[str, ...]


DIMENSIONS = {
    "quiet": ReviewDimension("这家店安静吗，适合聊天吗？",
                             ("很安静", "挺安静", "比较安静", "环境安静", "非常安静", "适合聊天", "不用提高音量", "人少清静"),
                             ("不安静", "不太安静", "没有那么安静", "不是很安静", "不适合聊天", "吵闹", "很吵", "太吵", "嘈杂", "得提高音量")),
    "elevator": ReviewDimension("这家店有电梯吗？",
                                ("有电梯", "电梯直达", "可以坐电梯"), ("没有电梯", "无电梯", "电梯坏了", "只能走楼梯")),
    "parking": ReviewDimension("这家店停车方便吗？",
                                ("停车方便", "车位充足", "很好停车"), ("停车不方便", "停车难", "不好停车", "没有车位", "车位很少")),
    "service": ReviewDimension("这家店的服务好吗？",
                                ("服务热情", "服务周到", "服务很好", "服务不错"), ("服务不好", "服务很差", "态度差", "服务冷淡")),
    "queue": ReviewDimension("这家店能很快入座吗？",
                              ("不用排队", "无需排队", "很快入座", "直接入座"), ("排队很久", "等位很久", "排了很久", "排队一小时")),
}
GENERAL_REVIEW = "general"
GENERAL_REVIEW_QUESTION = "这家店的评价怎么样？顾客提到哪些到店体验？"


class ReviewDimensionSelectionError(RuntimeError):
    """表示模型调用失败，或者模型没有返回合法的评价维度。"""


def select_review_dimensions(question: str) -> list[str]:
    """请 DeepSeek 从已有维度中多选，再校验并去重。"""
    question = question.strip()
    if not question:
        raise ValueError("自动选择评价维度时，请提供非空的 --question")
    options = "\n".join(f"{name}：{rule.question}" for name, rule in DIMENSIONS.items())
    prompt = (
        "从下面已有的评价维度中，选出用户实际想了解的所有维度。\n"
        f"{options}\n"
        '只输出 JSON，例如 {"dimensions":["quiet","parking"]}。\n'
        '没有匹配项时输出 {"dimensions":[]}。只选与原问题有关的维度，不回答问题。\n'
        "正向和负向问法都使用同一个维度，例如「这里很吵吗」也选 quiet。"
    )
    try:
        payload = request_json(prompt, question, max_tokens=128)
    except DeepSeekError as cause:
        raise ReviewDimensionSelectionError(str(cause)) from cause
    dimensions = payload.get("dimensions") if isinstance(payload, dict) else None
    if not isinstance(dimensions, list) or any(
        not isinstance(name, str) or name not in DIMENSIONS for name in dimensions
    ):
        raise ReviewDimensionSelectionError("DeepSeek 返回了无效的评价维度，只能从 DIMENSIONS 中选择")
    return list(dict.fromkeys(dimensions))


def reciprocal_rank(*rankings: list[str]) -> list[str]:
    """根据片段在各份候选名单中的排名累加分数，合成一份排序。"""
    scores = {}
    for ranking in rankings:
        for rank, chunk_id in enumerate(dict.fromkeys(ranking), start=1):
            scores[chunk_id] = scores.get(chunk_id, 0.0) + 1 / (60 + rank)
    return sorted(scores, key=lambda chunk_id: (-scores[chunk_id], chunk_id))


def _validate_shop_selection(shop_ids: list[int], limit: int) -> None:
    """检查商家和条数，避免无效输入触发模型或索引查询。"""
    if not shop_ids or any(shop_id <= 0 for shop_id in shop_ids) or not 1 <= limit <= 20:
        raise ValueError("请提供有效商家 ID，且每类证据条数在 1 到 20 之间")


def compare_reviews(source: ReviewApi, index: ReviewIndex, shop_ids: list[int], dimension: str,
                    question: str | None = None, limit: int = 3) -> list[dict]:
    """检索并复核评价。固定维度按倾向分组，开放问题提供已核验摘录。"""
    _validate_shop_selection(shop_ids, limit)
    rubric = DIMENSIONS.get(dimension)
    if rubric is None and dimension != GENERAL_REVIEW:
        raise ValueError("该评价维度尚未配置证据规则")
    question = question or (rubric.question if rubric else GENERAL_REVIEW_QUESTION)
    extra_queries = []
    if rubric:
        # 优先匹配较长的短语，例如“没有电梯”不应拆成“有电梯”。
        pattern = re.compile("|".join(re.escape(term) for term in sorted(
            rubric.supporting + rubric.opposing, key=len, reverse=True)))
        opposing = set(rubric.opposing)
        extra_queries = [" ".join(rubric.supporting), " ".join(rubric.opposing)]

    query_vector = index.embeddings.query(question)
    candidates = {}
    search_limit = max(20, limit * 5)
    for shop_id in dict.fromkeys(shop_ids):
        ranking = reciprocal_rank(index.dense_hits(shop_id, query_vector, search_limit),
                                  index.keyword_hits(shop_id, question, search_limit),
                                  *(index.keyword_hits(shop_id, text, search_limit) for text in extra_queries))
        chunks = index.chunks(ranking)
        candidates[shop_id] = [chunks[chunk_id] for chunk_id in ranking
                               if chunk_id in chunks and chunks[chunk_id].ref.shop_id == shop_id]

    # 复核失败时由调用方处理错误，避免把未复核的历史缓存当成当前证据。
    verified = source.verify(chunk.ref for chunks in candidates.values() for chunk in chunks)
    checked_at = datetime.now(timezone(timedelta(hours=8))).isoformat(timespec="seconds")
    reports = []
    for shop_id, chunks in candidates.items():
        supporting = {}
        conflicts = {}
        related = {}
        for chunk in chunks:
            evidence = verified.get(chunk.ref)
            if evidence is None or evidence.revision != chunk.revision:
                continue
            citation = {**chunk.ref.to_api(), "blogId": evidence.blog_id, "title": evidence.title,
                        "createdAt": evidence.created_at, "verifiedRedeemed": evidence.verified_redeemed,
                        "text": chunk.text}
            if rubric is None:
                related.setdefault(chunk.ref, citation)
                if len(related) >= limit:
                    break
                continue
            labels = {match.group() in opposing for match in pattern.finditer(chunk.text)}
            if False in labels and len(supporting) < limit:
                supporting.setdefault(chunk.ref, citation)
            if True in labels and len(conflicts) < limit:
                conflicts.setdefault(chunk.ref, citation)
        if related:
            evidence_status = "REVIEWED"
        elif supporting and conflicts:
            evidence_status = "CONFLICTING"
        elif supporting:
            evidence_status = "SUPPORTED"
        elif conflicts:
            evidence_status = "AGAINST"
        else:
            evidence_status = "INSUFFICIENT"
        report = {"shopId": shop_id, "dimension": dimension, "evidenceStatus": evidence_status,
                  "checkedAt": checked_at, "supporting": list(supporting.values()), "conflicts": list(conflicts.values())}
        if rubric is None:
            report["related"] = list(related.values())
        reports.append(report)
    return reports


def create_review_lookup(index_dir: Path = DEFAULT_INDEX_DIR, *, embeddings: ReviewEmbeddings | None = None
                         ) -> Callable[[str, str, int, str, str | None], dict]:
    """共享向量模型，每次按当前用户打开评价索引和 HTTP 会话。"""
    open_lock = Lock()

    def lookup(base_url: str, token: str, shop_id: int, dimension: str, question: str | None) -> dict:
        nonlocal embeddings
        try:
            with ReviewApi(base_url, token) as source:
                # 初始化需要写入 SQLite 元数据，索引和连接只在当前线程使用。
                with open_lock:
                    if embeddings is None:
                        embeddings = ReviewEmbeddings()
                    index = ReviewIndex(index_dir, embeddings)
                with index:
                    return compare_reviews(source, index, [shop_id], dimension, question)[0]
        except (MilvusException, sqlite3.Error, OSError, ValueError) as cause:
            raise ReviewSourceError("评价索引暂时不可用") from cause

    return lookup


def create_shop_review_lookup(base_url: str, token: str, index_dir: Path = DEFAULT_INDEX_DIR,
                              *, embeddings: ReviewEmbeddings | None = None) -> Callable[[int, str, str | None], dict]:
    """为一轮对话的并行检索绑定登录会话。"""
    return partial(create_review_lookup(index_dir, embeddings=embeddings), base_url, token)


def main() -> None:
    """读取商家和问题，按指定或自动选择的评价维度输出 JSON。"""
    parser = argparse.ArgumentParser(description="按商家对比评价证据")
    parser.add_argument("--shop-id", type=int, action="append", required=True)
    parser.add_argument("--dimension", choices=DIMENSIONS, help="手动指定维度，省略时根据问题自动选择")
    parser.add_argument("--question", help="用户问题，自动选择维度时必填")
    parser.add_argument("--limit", type=int, default=3)
    parser.add_argument("--index-dir", type=Path, default=DEFAULT_INDEX_DIR)
    args = parser.parse_args()
    if args.dimension is None and not (args.question or "").strip():
        parser.error("请指定 --dimension，或通过 --question 提供自动选择维度的问题")

    try:
        _validate_shop_selection(args.shop_id, args.limit)
        dimensions = [args.dimension] if args.dimension else select_review_dimensions(args.question)
        if not dimensions:
            print("[]")
            return

        # 自动模式使用每个维度自己的查询句，避免把多个主题混进一次召回。
        query = args.question if args.dimension else None
        with ReviewApi.from_env() as source, ReviewIndex(args.index_dir, ReviewEmbeddings()) as index:
            reports = []
            for dimension in dimensions:
                reports.extend(compare_reviews(source, index, args.shop_id, dimension, query, args.limit))
        print(json.dumps(reports, ensure_ascii=False, indent=2))
    except (ReviewDimensionSelectionError, ReviewSourceError, ValueError) as cause:
        parser.exit(1, f"{cause}\n")


if __name__ == "__main__":
    main()
