from typing import NotRequired, TypedDict

from java_client import ShopSearchRequest


class AssistantState(TypedDict):
    search_request: NotRequired[ShopSearchRequest]
    candidate_shop_ids: NotRequired[list[int]]
    candidate_shops: NotRequired[list[dict]]


def resolve_shop_id(state: AssistantState, shop_position: int) -> int | None:
    """按上一轮的展示顺序，把从 1 开始的序号转成商家 ID。"""
    candidate_shop_ids = state.get("candidate_shop_ids", [])
    if not 1 <= shop_position <= len(candidate_shop_ids):
        return None
    return candidate_shop_ids[shop_position - 1]


