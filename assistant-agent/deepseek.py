"""调用 DeepSeek 的 JSON 输出，供意图和评价维度提取复用。"""

import json
import os

import requests


class DeepSeekError(RuntimeError):
    """模型请求失败或输出无法解析。"""


class DeepSeekTimeout(DeepSeekError):
    """模型请求超时。"""


class DeepSeekConfigurationError(DeepSeekError):
    """Python 进程缺少调用 DeepSeek 的配置。"""


def request_json(system_prompt: str, user_content: str, *, max_tokens: int) -> object:
    api_key = os.getenv("DEEPSEEK_API_KEY", "").strip()
    if not api_key:
        raise DeepSeekConfigurationError("请设置 DEEPSEEK_API_KEY")
    try:
        response = requests.post(
            "https://api.deepseek.com/chat/completions",
            headers={"Authorization": f"Bearer {api_key}"},
            json={
                "model": "deepseek-flash",
                "messages": [{"role": "system", "content": system_prompt},
                             {"role": "user", "content": user_content}],
                "response_format": {"type": "json_object"},
                "thinking": {"type": "disabled"},
                "temperature": 0,
                "max_tokens": max_tokens,
            },
            timeout=(5, 20),
        )
    except requests.Timeout as cause:
        raise DeepSeekTimeout("DeepSeek 请求超时") from cause
    except requests.RequestException as cause:
        raise DeepSeekError("无法连接 DeepSeek") from cause
    if not response.ok:
        raise DeepSeekError(f"DeepSeek 请求失败（HTTP {response.status_code}）")

    try:
        choice = response.json()["choices"][0]
        if choice["finish_reason"] != "stop":
            raise DeepSeekError("DeepSeek 未完整返回 JSON")
        return json.loads(choice["message"]["content"])
    except (ValueError, KeyError, IndexError, TypeError) as cause:
        raise DeepSeekError("DeepSeek 返回的 JSON 格式无效") from cause
