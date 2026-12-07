from pathlib import Path
from tempfile import TemporaryDirectory

from langgraph.checkpoint.sqlite import SqliteSaver
from langgraph.graph import END, START, StateGraph

from intent import AssistantIntent
from state import AssistantState, resolve_shop_id


def build_thread_id(user_id: int, conversation_id: str) -> str:
    """为同一账号下的一段会话生成稳定的检查点标识。"""
    return f"{user_id}:{conversation_id}"


def keep_candidates(state: AssistantState) -> AssistantState:
    """将当前商家列表原样写回，保留页面上的展示顺序。"""
    return {"candidate_shop_ids": state.get("candidate_shop_ids", [])}


def build_session_graph(checkpointer: SqliteSaver):
    """构建保存候选商家的最小流程，供演示或后续业务图使用。"""
    builder = StateGraph(AssistantState)
    builder.add_node("keep_candidates", keep_candidates)
    builder.add_edge(START, "keep_candidates")
    builder.add_edge("keep_candidates", END)
    return builder.compile(checkpointer=checkpointer)


def main() -> None:
    """用同名会话演示状态恢复和账号隔离。"""
    first_user = {"configurable": {"thread_id": build_thread_id(101, "dinner-001")}}
    second_user = {"configurable": {"thread_id": build_thread_id(202, "dinner-001")}}
    intent: AssistantIntent = {"action": "check_coupons", "shop_position": 2}

    with TemporaryDirectory() as directory:
        database = str(Path(directory) / "assistant_sessions.sqlite")
        with SqliteSaver.from_conn_string(database) as checkpointer:
            graph = build_session_graph(checkpointer)
            graph.invoke({"candidate_shop_ids": [101, 205, 308]}, config=first_user)
            graph.invoke({"candidate_shop_ids": [401, 502]}, config=second_user)

        # 关闭旧连接后，重新打开同一个 SQLite 文件并构建图。
        with SqliteSaver.from_conn_string(database) as checkpointer:
            graph = build_session_graph(checkpointer)
            for user_id, config in [(101, first_user), (202, second_user)]:
                state = graph.get_state(config).values
                shop_id = resolve_shop_id(state, intent["shop_position"])
                print(f"用户 {user_id} 恢复的商家列表：{state['candidate_shop_ids']}，第二家：{shop_id}")


if __name__ == "__main__":
    main()
