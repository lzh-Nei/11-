# -*- coding: utf-8 -*-
"""AIES 接口测试 token 小助手（v2 Kafka 版）

图形验证码明文只存在 Redis，Apifox 读不到，所以登录无法全自动。
本脚本代劳：取码 -> 从 Redis 读明文 -> 登录三角色 -> 把 token 写进 AIES-env-v2.json。
在 Apifox 里「导入 → Postman 环境」选这个文件，就能跳过整套 00-准备 组。

用法：
    python login_helper.py                    # 默认账号密码
    python login_helper.py admin xxx          # 只登指定账号，打印其信息

依赖：后端 8080 在跑，Redis 6379 在跑（密码见 REDIS_PWD）。
"""
import json
import os
import subprocess
import sys
import urllib.request

BASE_URL = os.environ.get("AIES_BASE_URL", "http://127.0.0.1:8080")
REDIS_CLI = os.environ.get("AIES_REDIS_CLI", r"D:\ZenTao\bin\redis\redis-cli.exe")
REDIS_PWD = os.environ.get("AIES_REDIS_PWD", "pass4Redis")
REDIS_DB = os.environ.get("AIES_REDIS_DB", "0")

DEFAULT_PWD = "Aies@123456"
ACCOUNTS = [("admin", "adminToken", "adminRefreshToken"),
            ("teacher", "teacherToken", None),
            ("student", "studentToken", None)]

OUT_DIR = os.path.dirname(os.path.abspath(__file__))


def http_json(method, path, payload=None):
    url = BASE_URL + path
    data = None
    headers = {"Accept": "application/json"}
    if payload is not None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        body = e.read().decode("utf-8", "replace")
        try:
            return e.code, json.loads(body)
        except Exception:
            return e.code, {"raw": body}


def read_captcha_code(captcha_id):
    """从 Redis 直接读验证码明文。"""
    exe = REDIS_CLI if os.path.exists(REDIS_CLI) else "redis-cli"
    cmd = [exe, "-h", "127.0.0.1", "-p", "6379", "-a", REDIS_PWD,
           "-n", REDIS_DB, "--no-auth-warning", "GET", "auth:captcha:" + captcha_id]
    out = subprocess.run(cmd, capture_output=True, text=True, timeout=20)
    return (out.stdout or "").strip()


def login(username, password=DEFAULT_PWD):
    st, cap = http_json("GET", "/api/auth/captcha")
    if st != 200 or cap.get("code") != 0:
        raise RuntimeError("取验证码失败: %s %s" % (st, cap))
    cid = cap["data"]["captchaId"]
    code = read_captcha_code(cid)
    if not code:
        raise RuntimeError("Redis 里读不到验证码明文，检查 Redis 是否在跑、密码是否为 %s" % REDIS_PWD)
    st, res = http_json("POST", "/api/auth/login", {
        "username": username, "password": password,
        "captchaId": cid, "captchaCode": code,
    })
    if st != 200 or res.get("code") != 0:
        raise RuntimeError("登录失败 %s: %s" % (username, res))
    return res["data"]


def main():
    if len(sys.argv) == 2:
        d = login(sys.argv[1])
        print("accessToken:", d["accessToken"])
        print("role:", d["role"], "firstLogin:", d["firstLogin"])
        return

    values = [{"key": "baseUrl", "value": BASE_URL, "enabled": True, "type": "default"}]
    ok = 0
    for user, at_key, rt_key in ACCOUNTS:
        try:
            d = login(user)
        except Exception as e:
            print("[失败] %-8s %s" % (user, e))
            continue
        values.append({"key": at_key, "value": d["accessToken"], "enabled": True, "type": "secret"})
        if rt_key:
            values.append({"key": rt_key, "value": d["refreshToken"], "enabled": True, "type": "secret"})
        ok += 1
        print("[成功] %-8s role=%-7s token长度=%d" % (user, d["role"], len(d["accessToken"])))

    for k in ("taskId", "submissionId", "evaluationId", "appealId",
              "notificationId", "exportId", "uploadId", "otherSubmissionId",
              "expiredTaskId", "captchaId", "captchaCode"):
        if not any(v["key"] == k for v in values):
            values.append({"key": k, "value": "", "enabled": True, "type": "default"})

    env = {"name": "AIES 本地 v2", "values": values,
           "_postman_variable_scope": "environment", "_postman_exported_using": "login_helper.py"}
    p = os.path.join(OUT_DIR, "AIES-env-v2.json")
    with open(p, "w", encoding="utf-8") as f:
        json.dump(env, f, ensure_ascii=False, indent=2)
    print("\n%d/3 个角色登录成功，环境文件已写入：\n  %s" % (ok, p))
    print("Apifox：环境管理 → 导入 → 选该文件，即可跳过 00-准备 组。")


if __name__ == "__main__":
    main()