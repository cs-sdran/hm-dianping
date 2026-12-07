from typing import NotRequired, TypedDict

from java_client import ShopSearchRequest


class AssistantIntent(TypedDict):
    """校验后可以交给业务图执行的操作和参数。"""

    action: str
    reply: NotRequired[str]
    search_request: NotRequired[ShopSearchRequest]
    shop_position: NotRequired[int]
    shop_positions: NotRequired[list[int]]
    target_shop_ids: NotRequired[list[int]]
    budget_per_person_cents: NotRequired[int]
    dimension: NotRequired[str]
    question: NotRequired[str]
    batch_id: NotRequired[int]
