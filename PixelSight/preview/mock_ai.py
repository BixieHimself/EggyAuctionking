#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""本地视觉测试 AI 服务：127.0.0.1:8080

接口（OpenAI 兼容）：
  GET  /v1/models
  POST /v1/chat/completions
  GET  /v1/last_request   （观测端点：上一次请求实际带了哪些字段）
密钥固定 123456，模型任意。
任意消息都会固定返回 reasoning_content="测试"，
然后按顺序逐个调用一批工具，再随机批量调用工具，最后给出结束回答。
工具调用走主流客户端的 OpenAI 兼容 function calling：message.tool_calls。
"""
from __future__ import annotations

import json
import random
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = 8080
BIND = "127.0.0.1"
KEY = "123456"

SEQ_TOOLS = [
    ("snapshot", {}),
    ("read", {"name": "轮次大字"}),
    ("click", {"name": "历史出价"}),
    ("open_bid_history", {}),
    ("view_intel_history", {}),
    ("bid_price", {"price": 8500}),
    ("inspect_cell", {"y": 3, "x": 4}),
    ("read_grid_count", {}),
]

RANDOM_POOL = [
    "snapshot", "read", "click", "input_text", "bid_price", "confirm_bid",
    "give_up_bid", "view_intel_history", "info_decide", "open_bid_history",
    "inspect_cell", "read_grid_count", "grid_cells", "web_search",
]

RANDOM_ROUNDS = 3
RANDOM_PER_ROUND = 4
LAST_BODY = {}


def random_args(name):
    if name == "read":
        return {"name": random.choice(["轮次大字", "历史出价", "剩余资金", "当前出价", "情报卡文字"])}
    if name == "click":
        return {"name": random.choice(["历史出价", "确认出价", "放弃本轮", "情报卡1刷新", "情报卡2确定"])}
    if name == "input_text":
        return {"name": "出价输入框", "text": str(random.choice([8500, 9200, 10500]))}
    if name == "bid_price":
        return {"price": random.choice([8500, 9200, 10500, 12000])}
    if name == "info_decide":
        return {"card": random.randint(1, 3), "decision": random.choice(["refresh", "confirm"])}
    if name == "inspect_cell":
        return {"y": random.randint(1, 8), "x": random.randint(1, 10)}
    if name == "web_search":
        return {"query": "EggyAuctionking 测试搜索"}
    return {}


def tool_call(idx, name, args):
    return {
        "id": f"call_mock_{idx}_{int(time.time() * 1000) % 100000}",
        "type": "function",
        "function": {"name": name, "arguments": json.dumps(args, ensure_ascii=False)},
    }


def build_reply(body):
    msgs = body.get("messages") or []
    last_user = -1
    for i, m in enumerate(msgs):
        if isinstance(m, dict) and m.get("role") == "user":
            last_user = i
    tool_count = 0
    for m in msgs[last_user + 1:]:
        if isinstance(m, dict) and m.get("role") == "tool":
            tool_count += 1

    if tool_count < len(SEQ_TOOLS):
        name, args = SEQ_TOOLS[tool_count]
        calls = [tool_call(tool_count + 1, name, args)]
        return "", calls
    consumed = tool_count - len(SEQ_TOOLS)
    if consumed < RANDOM_ROUNDS * RANDOM_PER_ROUND:
        calls = []
        for j in range(RANDOM_PER_ROUND):
            name = random.choice(RANDOM_POOL)
            calls.append(tool_call(len(SEQ_TOOLS) + consumed + j + 1, name, random_args(name)))
        return "", calls
    return "测试完成：已按顺序和随机方式调用工具。", []


def last_request_view():
    msgs = LAST_BODY.get("messages") or []
    roles = {}
    for m in msgs:
        if isinstance(m, dict):
            r = m.get("role", "?")
            roles[r] = roles.get(r, 0) + 1
    return {
        "keys": sorted(LAST_BODY.keys()),
        "has_tools": "tools" in LAST_BODY,
        "tool_count": len(LAST_BODY.get("tools") or []),
        "has_tool_choice": "tool_choice" in LAST_BODY,
        "tool_choice": LAST_BODY.get("tool_choice"),
        "message_count": len(msgs),
        "roles": roles,
        "has_assistant_tool_calls": any(
            isinstance(m, dict) and m.get("role") == "assistant" and m.get("tool_calls") for m in msgs),
        "has_tool_call_id": any(
            isinstance(m, dict) and m.get("role") == "tool" and m.get("tool_call_id") for m in msgs),
    }


class Handler(BaseHTTPRequestHandler):
    server_version = "MockAI/1.0"

    def log_message(self, fmt, *args):
        sys.stderr.write("[mock-ai] " + (fmt % args) + "\n")

    def _send(self, obj, code=200):
        data = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        try:
            self.wfile.write(data)
        except Exception:
            pass

    def _auth_ok(self):
        h = self.headers.get("Authorization", "")
        if not h.startswith("Bearer "):
            return False
        return h[7:].strip() == KEY

    def _json_body(self):
        try:
            n = int(self.headers.get("Content-Length", "0") or "0")
        except Exception:
            n = 0
        if n <= 0:
            return {}
        try:
            raw = self.rfile.read(min(n, 8 * 1024 * 1024))
            return json.loads(raw.decode("utf-8"))
        except Exception:
            return {}

    def do_GET(self):
        path = self.path.split("?", 1)[0].rstrip("/")
        if path in ("/v1/models", "/models"):
            if not self._auth_ok():
                self._send({"error": {"message": "密钥错误，测试服务密钥为 123456"}}, 401)
                return
            self._send({"object": "list", "data": [
                {"id": "mock-visual", "object": "model", "owned_by": "mock"},
                {"id": "mock-visual-pro", "object": "model", "owned_by": "mock"},
            ]})
        elif path in ("/v1/last_request", "/last_request"):
            self._send(last_request_view())
        elif path in ("", "/health"):
            self._send({"ok": True, "service": "mock-ai", "model": "mock-visual", "key": "123456"})
        else:
            self._send({"error": {"message": "not found"}}, 404)

    def do_POST(self):
        path = self.path.split("?", 1)[0].rstrip("/")
        if path not in ("/v1/chat/completions", "/chat/completions"):
            self._send({"error": {"message": "not found"}}, 404)
            return
        if not self._auth_ok():
            self._send({"error": {"message": "密钥错误，测试服务密钥为 123456"}}, 401)
            return
        body = self._json_body()
        LAST_BODY.clear(); LAST_BODY.update(body)
        model = body.get("model") or "mock-visual"
        content, calls = build_reply(body)
        msg = {"role": "assistant", "content": content, "reasoning_content": "测试"}
        if calls:
            msg["tool_calls"] = calls
        self._send({
            "id": "chatcmpl-mock-" + str(int(time.time() * 1000)),
            "object": "chat.completion",
            "created": int(time.time()),
            "model": model,
            "choices": [{
                "index": 0,
                "message": msg,
                "finish_reason": "tool_calls" if calls else "stop",
            }],
            "usage": {"prompt_tokens": 0, "completion_tokens": 0, "total_tokens": 0},
        })


def main():
    srv = ThreadingHTTPServer((BIND, PORT), Handler)
    print(f"Mock AI server: http://{BIND}:{PORT}/v1  key={KEY}  model=mock-visual", flush=True)
    srv.serve_forever()


if __name__ == "__main__":
    main()
