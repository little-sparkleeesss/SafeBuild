#!/usr/bin/env python3
"""只读联调冒烟脚本：验证登录鉴权、角色权限、点位/设备/看板/遥测/视频接口与模拟器状态。

用法：
  python3 deploy/scripts/verify_demo.py
环境变量：
  API_BASE_URL (默认 http://127.0.0.1:8080/api/v1)
  ADMIN_USERNAME / ADMIN_PASSWORD
  OPERATOR_USERNAME / OPERATOR_PASSWORD
  CONTROL_URL (默认 http://127.0.0.1:4100，可设为空跳过模拟器检查)
  GATEWAY_ROOT (默认由 API_BASE_URL 去掉 /api/v1 得到，用于检查 /internal 不对外)
"""
import json
import os
import sys
import urllib.error
import urllib.request
from typing import Any

API_BASE = os.environ.get("API_BASE_URL", "http://127.0.0.1:8080/api/v1").rstrip("/")
GATEWAY_ROOT = os.environ.get("GATEWAY_ROOT", API_BASE.removesuffix("/api/v1")).rstrip("/")
CONTROL_URL = os.environ.get("CONTROL_URL", "http://127.0.0.1:4100").rstrip("/")
ADMIN_USER = os.environ.get("ADMIN_USERNAME", "admin")
ADMIN_PASS = os.environ.get("ADMIN_PASSWORD", "")
OPERATOR_USER = os.environ.get("OPERATOR_USERNAME", "safety")
OPERATOR_PASS = os.environ.get("OPERATOR_PASSWORD", "")

passed = 0
failed = 0


def check(name, cond, detail=""):
    global passed, failed
    if cond:
        passed += 1
        print(f"[PASS] {name}" + (f" ({detail})" if detail else ""))
    else:
        failed += 1
        print(f"[FAIL] {name}" + (f" ({detail})" if detail else ""))


def request(method: str, url: str, token=None, body=None, headers=None, raw: bool = False) -> tuple[int, Any]:
    hdrs = dict(headers or {})
    data = None
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        hdrs.setdefault("Content-Type", "application/json")
    if token:
        hdrs["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            payload = resp.read()
            status = resp.status
    except urllib.error.HTTPError as e:
        payload = e.read()
        status = e.code
    if raw:
        return status, payload
    try:
        return status, json.loads(payload.decode("utf-8"))
    except Exception:
        return status, {"raw": payload.decode("utf-8", "replace")}


def api(method: str, path: str, token=None, body=None, headers=None) -> tuple[int, Any]:
    return request(method, API_BASE + path, token=token, body=body, headers=headers)


def login(username: str, password: str) -> tuple[int, Any]:
    return api("POST", "/auth/login", body={"username": username, "password": password})


def main():
    if not ADMIN_PASS or not OPERATOR_PASS:
        print("缺少 ADMIN_PASSWORD / OPERATOR_PASSWORD 环境变量", file=sys.stderr)
        return 2

    # 1. 鉴权基础
    st, js = api("GET", "/auth/me")
    check("未带令牌访问受保护接口返回 401", st == 401 and js.get("code") == 401, f"http={st}")
    st, js = login(ADMIN_USER, "definitely-wrong-password")
    check("错误密码登录返回 401", st == 401 and js.get("code") == 401, f"http={st}")
    st, js = login(ADMIN_USER, ADMIN_PASS)
    check("管理员登录成功", st == 200 and js.get("code") == 0 and js["data"].get("token"), f"http={st}")
    admin_token = js["data"]["token"]
    st, js = api("GET", "/auth/me", token=admin_token)
    check("管理员 /auth/me 角色为 ADMIN", st == 200 and js["data"].get("role") == "ADMIN")
    st, js = api("GET", "/auth/me", token=admin_token[:-2] + "xx")
    check("伪造令牌返回 401", st == 401, f"http={st}")

    st, js = login(OPERATOR_USER, OPERATOR_PASS)
    check("安全员登录成功", st == 200 and js.get("code") == 0 and js["data"].get("token"), f"http={st}")
    operator_token = js["data"]["token"]
    st, js = api("GET", "/auth/me", token=operator_token)
    check("安全员角色为 SAFETY_OPERATOR", st == 200 and js["data"].get("role") == "SAFETY_OPERATOR")

    # 2. 基础数据
    st, js = api("GET", "/monitoring-points?page=1&size=100", token=admin_token)
    points = js.get("data", {}).get("items", [])
    check("监测点列表可读取", st == 200 and js.get("code") == 0 and len(points) >= 3, f"count={len(points)}")

    st, js = api("GET", "/devices?page=1&size=100", token=admin_token)
    devices = js.get("data", {}).get("items", [])
    types = {d.get("type") for d in devices}
    check("设备列表可读取", st == 200 and js.get("code") == 0 and len(devices) >= 7, f"count={len(devices)}")
    check("设备类型齐全", {"ENV_SENSOR", "SPRINKLER", "CAMERA"} <= types, f"types={sorted(types)}")

    # 3. 权限：安全员只读，写接口 403
    if points:
        pid = points[0]["id"]
        st, js = api("PATCH", f"/monitoring-points/{pid}", token=operator_token, body={"description": "deny-test"})
        check("安全员修改监测点返回 403", st == 403 and js.get("code") == 403, f"http={st}")
        st, js = api("POST", "/monitoring-points", token=operator_token,
                     body={"name": "deny-test-point", "x": 0, "y": 0, "z": 0})
        check("安全员创建监测点返回 403", st == 403, f"http={st}")
    if devices:
        did = devices[0]["id"]
        st, js = api("PATCH", f"/devices/{did}", token=operator_token, body={"name": "deny-test"})
        check("安全员修改设备返回 403", st == 403, f"http={st}")
        st, js = api("POST", f"/devices/{did}/credentials/reset", token=operator_token)
        check("安全员重置设备凭据返回 403", st == 403, f"http={st}")

    # 4. 看板、遥测、视频
    st, js = api("GET", "/dashboard/overview", token=operator_token)
    data = js.get("data", {})
    check("安全员可读取看板概览", st == 200 and js.get("code") == 0 and len(data.get("points", [])) >= 3)
    check("看板包含喷淋器状态", isinstance(data.get("sprinklers"), list) and len(data["sprinklers"]) >= 3)

    st, js = api("GET", "/telemetry/latest", token=operator_token)
    items = js.get("data", {}).get("items", [])
    check("最新遥测可从 Redis/MySQL 读取", st == 200 and js.get("code") == 0 and len(items) >= 3, f"points={len(items)}")

    sensors = [d for d in devices if d.get("type") == "ENV_SENSOR"]
    if sensors:
        st, js = api("GET", f"/devices/{sensors[0]['id']}/telemetry?metric=pm10&interval=raw", token=operator_token)
        pts = js.get("data", {}).get("points", [])
        check("遥测历史查询可用", st == 200 and js.get("code") == 0 and len(pts) > 0, f"points={len(pts)}")

    cameras = [d for d in devices if d.get("type") == "CAMERA"]
    if cameras:
        st, js = api("GET", f"/cameras/{cameras[0]['id']}/stream", token=operator_token)
        sdata = js.get("data", {})
        check("摄像头播放信息可用", st == 200 and sdata.get("hlsUrl") == f"/hls/{cameras[0]['id']}.m3u8",
              f"online={sdata.get('online')}")

    st, js = api("GET", "/alarms?page=1&size=20", token=operator_token)
    check("报警列表可读取", st == 200 and js.get("code") == 0 and "items" in js.get("data", {}))

    # 5. 内部接口不经网关暴露（仅当网关根地址不是直连后端时判定 404）
    st, _ = request("GET", GATEWAY_ROOT + "/internal/v1/cameras")
    check("网关不暴露 /internal 路径", st in (401, 403, 404), f"http={st}")

    # 6. 模拟器状态（可选）
    if CONTROL_URL:
        try:
            st, js = request("GET", CONTROL_URL + "/control/status")
            auth_devs = [d for d in js.get("devices", []) if d.get("authenticated")]
            pushing = [c for c in js.get("cameras", []) if c.get("pushing")]
            check("模拟器控制接口可读取", st == 200 and len(js.get("devices", [])) >= 6)
            check("模拟器设备均已认证连接", len(auth_devs) >= 6, f"authenticated={len(auth_devs)}")
            check("模拟器摄像头正在推流", len(pushing) >= 1, f"pushing={len(pushing)}")
        except Exception as e:  # noqa: BLE001
            check("模拟器控制接口可读取", False, str(e))

    print(f"\n结果: {passed} 通过, {failed} 失败")
    return 0 if failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
