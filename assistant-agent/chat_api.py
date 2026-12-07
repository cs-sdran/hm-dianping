"""T30 的内部 FastAPI 对话入口，由 Java 校验登录后调用。"""

import logging
import os
import re
from concurrent.futures import ThreadPoolExecutor
from contextlib import asynccontextmanager
from functools import partial
from pathlib import Path
from secrets import compare_digest
from threading import Lock
from time import perf_counter
from typing import Annotated
from uuid import uuid4

from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import JSONResponse
from langgraph.checkpoint.sqlite import SqliteSaver
from pydantic import BaseModel, ConfigDict, Field, StringConstraints

from extract_intent import run_assistant_turn
from graph import AssistantContext, build_assistant_graph
from java_client import JavaClient
from review_index import DEFAULT_INDEX_DIR
from review_retriever import DIMENSIONS, create_review_lookup
from review_source import ReviewSourceError
from session import build_thread_id


CHAT_PATH = "/internal/assistant/chat"
REVIEW_PATH = "/internal/assistant/reviews/compare"
REQUEST_ID_HEADER = "X-Request-ID"
INTERNAL_TOKEN_HEADER = "X-Assistant-Internal-Token"
DEFAULT_DB = Path(__file__).resolve().parent / ".assistant-state" / "sessions.sqlite"
_REQUEST_ID = re.compile(r"[A-Za-z0-9_-]{1,64}")
logger = logging.getLogger("uvicorn.error")


class SearchContextBody(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)

    typeId: int | None = Field(default=None, gt=0, le=2**31 - 1)
    x: float | None = Field(default=None, ge=-180, le=180)
    y: float | None = Field(default=None, ge=-90, le=90)
    radiusMeters: int | None = Field(default=None, gt=0, le=2**31 - 1)
    arrivalTime: str | None = Field(default=None, max_length=64)
    people: int | None = Field(default=None, gt=0, le=2**31 - 1)
    budgetPerPersonCents: int | None = Field(default=None, ge=0, le=2**63 - 1)
    foodKeyword: str | None = Field(default=None, max_length=32)


class InternalChatRequest(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)

    user_id: int = Field(gt=0, le=2**63 - 1)
    conversation_id: str = Field(pattern=r"^[A-Za-z0-9_-]{1,128}$")
    message: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=2000)]
    search_context: SearchContextBody | None = None


class ReviewQuery(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)

    shop_ids: list[Annotated[int, Field(gt=0, le=2**63 - 1)]] = Field(min_length=1, max_length=2)
    dimension: str
    question: Annotated[str, StringConstraints(strip_whitespace=True, max_length=200)] | None = None


@asynccontextmanager
async def lifespan(app: FastAPI):
    """每个 Python 进程打开一个 SQLite 检查点，服务退出时关闭。"""
    internal_token = os.getenv("HMDP_ASSISTANT_INTERNAL_TOKEN", "").strip()
    if not internal_token:
        raise RuntimeError("请配置 HMDP_ASSISTANT_INTERNAL_TOKEN")
    database = Path(os.getenv("HMDP_ASSISTANT_DB", str(DEFAULT_DB)))
    database.parent.mkdir(parents=True, exist_ok=True)
    app.state.internal_token = internal_token.encode("utf-8")
    app.state.java_base_url = os.getenv("HMDP_BASE_URL", "http://127.0.0.1:8081")
    app.state.review_lookup = create_review_lookup(Path(os.getenv("HMDP_REVIEW_INDEX_DIR", str(DEFAULT_INDEX_DIR))))
    app.state.turn_locks = tuple(Lock() for _ in range(64))
    with SqliteSaver.from_conn_string(str(database)) as checkpointer:
        app.state.graph = build_assistant_graph(checkpointer)
        yield


app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)


@app.middleware("http")
async def authenticate_and_trace(request: Request, call_next):
    if request.url.path not in (CHAT_PATH, REVIEW_PATH):
        return await call_next(request)

    request_id = request.headers.get(REQUEST_ID_HEADER, "")
    if not _REQUEST_ID.fullmatch(request_id):
        request_id = str(uuid4())
    request.state.request_id = request_id
    started = perf_counter()
    supplied_token = request.headers.get(INTERNAL_TOKEN_HEADER, "").encode("utf-8")
    if not compare_digest(supplied_token, request.app.state.internal_token):
        response = JSONResponse({"detail": "需要 Java 服务认证"}, status_code=401)
    else:
        try:
            response = await call_next(request)
        except Exception as cause:
            logger.error("assistant_chat_failed request_id=%s error_type=%s", request_id, type(cause).__name__)
            response = JSONResponse({"detail": "助手服务内部错误"}, status_code=500)
    response.headers[REQUEST_ID_HEADER] = request_id
    logger.info("assistant_chat request_id=%s status=%s duration_ms=%.0f",
                request_id, response.status_code, (perf_counter() - started) * 1000)
    return response


@app.post(CHAT_PATH)
def chat(payload: InternalChatRequest, request: Request) -> dict:
    login_token = request.headers.get("authorization", "").strip()
    if not login_token:
        raise HTTPException(status_code=401, detail="需要用户登录凭据")
    config = request.app.state
    search_context = payload.search_context.model_dump(exclude_none=True) if payload.search_context else None
    with JavaClient(config.java_base_url, login_token) as client:
        context = AssistantContext(java=client,
                                   review_lookup=partial(config.review_lookup, config.java_base_url, login_token))
        # 一个会话的读取、执行与写回按顺序完成，防止并发覆盖候选列表。
        thread_id = build_thread_id(payload.user_id, payload.conversation_id)
        with config.turn_locks[hash(thread_id) % len(config.turn_locks)]:
            output = run_assistant_turn(config.graph, context, user_id=payload.user_id,
                                        conversation_id=payload.conversation_id, message=payload.message,
                                        search_context=search_context)
            checkpoint = config.graph.get_state({"configurable": {"thread_id": thread_id}})
            search_conditions = checkpoint.values.get("search_request")
    return {"request_id": request.state.request_id, "conversation_id": payload.conversation_id,
            "search_conditions": search_conditions, **output}


@app.post(REVIEW_PATH)
def review_comparison(payload: ReviewQuery, request: Request) -> dict:
    """详情页使用明确的商家和维度，重新检索并复核原文。"""
    token = request.headers.get("authorization", "").strip()
    if not token:
        raise HTTPException(status_code=401, detail="需要用户登录凭据")
    if payload.dimension not in DIMENSIONS or len(set(payload.shop_ids)) != len(payload.shop_ids):
        raise HTTPException(status_code=422, detail="请传入支持的评价维度和不同的商家")
    config = request.app.state

    def lookup(shop_id: int) -> dict:
        try:
            return config.review_lookup(config.java_base_url, token, shop_id, payload.dimension, payload.question)
        except ReviewSourceError:
            return {"shopId": shop_id, "dimension": payload.dimension, "evidenceStatus": "UNAVAILABLE",
                    "supporting": [], "conflicts": []}

    with ThreadPoolExecutor(max_workers=len(payload.shop_ids)) as workers:
        reports = list(workers.map(lookup, payload.shop_ids))
    return {"request_id": request.state.request_id, "reviews": reports}
