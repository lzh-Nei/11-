# -*- coding: utf-8 -*-
"""生成 AIES v2 接口测试用例：Markdown 清单 + Postman Collection（可导入 Apifox）。

用法：python gen_testcases.py
"""
import json
import os
import re

OUT_DIR = os.path.dirname(os.path.abspath(__file__))

# ---------- 用例定义 ----------
# expect_code: 期望业务码；None 表示只校验 HTTP 状态
# asserts: 追加的 pm.expect 断言（字符串），空表示只校验 code
CASES = [
    # ===== 00 准备：登录取 token =====
    dict(id="TC-PREP-01", group="00-准备", name="admin 登录并写入 adminToken",
         method="POST", path="/api/auth/login", auth=False, pre="先 GET /api/auth/captcha 拿 captchaId，再从 Redis 读明文",
         body={"username": "admin", "password": "Aies@123456", "captchaId": "{{captchaId}}", "captchaCode": "{{captchaCode}}"},
         expect_code=0, asserts=["pm.expect(j.data.accessToken).to.be.a('string')",
                                 "pm.expect(j.data.accessToken.length).to.be.above(0)",
                                 "pm.expect(j.data.role).to.eql('ADMIN')"],
         save=[("adminToken", "data.accessToken"), ("adminRefreshToken", "data.refreshToken")],
         note="管理员，后续管理端用例依赖此 token"),
    dict(id="TC-PREP-02", group="00-准备", name="teacher 登录并写入 teacherToken",
         method="POST", path="/api/auth/login", auth=False, pre="同 TC-PREP-01",
         body={"username": "teacher", "password": "Aies@123456", "captchaId": "{{captchaId}}", "captchaCode": "{{captchaCode}}"},
         expect_code=0, asserts=["pm.expect(j.data.role).to.eql('TEACHER')"],
         save=[("teacherToken", "data.accessToken")],
         note="教师，任务/复核/报表用例依赖此 token"),
    dict(id="TC-PREP-03", group="00-准备", name="student 登录并写入 studentToken",
         method="POST", path="/api/auth/login", auth=False, pre="同 TC-PREP-01",
         body={"username": "student", "password": "Aies@123456", "captchaId": "{{captchaId}}", "captchaCode": "{{captchaCode}}"},
         expect_code=0, asserts=["pm.expect(j.data.role).to.eql('STUDENT')"],
         save=[("studentToken", "data.accessToken")],
         note="学生，提交/我的列表/权限用例依赖此 token"),

    dict(id="TC-PREP-00", group="00-准备", name="取图形验证码（所有登录的前置）",
         method="GET", path="/api/auth/captcha", auth=False, pre="必须是第一条执行",
         expect_code=0, asserts=["pm.expect(j.data.captchaId).to.be.a('string')",
                                 "pm.expect(j.data.captchaId.length).to.be.above(0)",
                                 "pm.expect(j.data.image).to.match(/^data:image/)",
                                 "pm.expect(j.data.expireSeconds).to.be.above(0)"],
         save=[("captchaId", "data.captchaId")],
         note="明文只在 Redis：redis-cli -a pass4Redis -n 0 GET auth:captcha:{captchaId}，手工填进 captchaCode；一次性，登录失败或换角色都要重取"),

    # ===== 01 认证 =====
    dict(id="TC-AUTH-02", group="01-认证", name="登录-密码错误",
         method="POST", path="/api/auth/login", auth=False, pre="TC-AUTH-01 取码",
         body={"username": "admin", "password": "wrong-pass-123", "captchaId": "{{captchaId}}", "captchaCode": "{{captchaCode}}"},
         expect_http=401, expect_code=40101, note="实测：HTTP 401 + code 40101「账号或密码错误」；验证码一次性，失败后需重新取码"),
    dict(id="TC-AUTH-03", group="01-认证", name="登录-验证码错误",
         method="POST", path="/api/auth/login", auth=False, pre="TC-AUTH-01 取码",
         body={"username": "admin", "password": "Aies@123456", "captchaId": "{{captchaId}}", "captchaCode": "ZZZZ"},
         expect_http=None, expect_code=None, note="验证码不匹配，期望业务码非 0"),
    dict(id="TC-AUTH-04", group="01-认证", name="登录-缺少必填参数",
         method="POST", path="/api/auth/login", auth=False, pre="无",
         body={"username": "admin"},
         expect_http=None, expect_code=None, note="触发参数校验，期望 HTTP 400 或业务码非 0"),
    dict(id="TC-AUTH-05", group="01-认证", name="刷新令牌（RT 旋转）",
         method="POST", path="/api/auth/refresh", auth=False, pre="TC-PREP-01 已拿到 adminRefreshToken",
         body={"refreshToken": "{{adminRefreshToken}}"},
         expect_code=0, asserts=["pm.expect(j.data.accessToken).to.be.a('string')",
                                 "pm.expect(j.data.accessToken.length).to.be.above(0)"],
         save=[("adminToken", "data.accessToken"), ("adminRefreshToken", "data.refreshToken")],
         note="旧 RT 用后即废，再刷一次应失败"),
    dict(id="TC-AUTH-06", group="01-认证", name="刷新令牌-无效 RT",
         method="POST", path="/api/auth/refresh", auth=False, pre="无",
         body={"refreshToken": "invalid.refresh.token"},
         expect_code=40101, note="无效 RT 返回 40101"),
    dict(id="TC-AUTH-07", group="01-认证", name="当前登录用户信息",
         method="GET", path="/api/auth/me", auth=True, token="adminToken", pre="admin 已登录",
         expect_code=0, asserts=["pm.expect(j.data.username).to.eql('admin')",
                                 "pm.expect(j.data.roles).to.be.an('array')",
                                 "pm.expect(j.data.roles.length).to.be.above(0)"],
         note="返回角色与权限点列表"),
    # 退出登录会拉黑 admin 的 AT，必须放在所有 admin 用例之后 → 已移至 11-其他（TC-MISC-04）
    dict(id="TC-AUTH-09", group="01-认证", name="注册-弱密码",
         method="POST", path="/api/auth/register", auth=False, pre="取码",
         body={"username": "test2026001", "password": "123", "realName": "测试生",
               "email": "test2026001@qq.com", "classCode": "CS2401",
               "emailCode": "000000", "captchaId": "{{captchaId}}", "captchaCode": "{{captchaCode}}"},
         expect_code=30013, note="密码强度不足返回 30013"),
    dict(id="TC-AUTH-10", group="01-认证", name="忘记密码-统一文案（防枚举）",
         method="POST", path="/api/auth/password/forgot", auth=False, pre="取码",
         body={"username": "admin", "email": "13800000000@test.com",
               "captchaId": "{{captchaId}}", "captchaCode": "{{captchaCode}}"},
         expect_code=0, asserts=["pm.expect(j.message).to.be.a('string')",
                                 "pm.expect(j.message.length).to.be.above(0)"],
         note="无论账号/邮箱是否存在，返回同一段文案，用于防账号枚举"),

    # ===== 02 任务 =====
    dict(id="TC-TASK-01", group="02-任务", name="创建任务-成功（指标和=100）",
         method="POST", path="/api/tasks", auth=True, token="teacherToken", pre="teacher 已登录",
         body={"title": "用例-期末大作业", "description": "接口测试创建",
               "classId": 1, "deadline": "2027-01-31T23:59:59",
               "metrics": [{"metricName": "功能完整性", "weight": 60},
                           {"metricName": "代码规范", "weight": 40}]},
         expect_code=0, asserts=["pm.expect(j.data.id).to.be.above(0)",
                                 "pm.expect(j.data.status).to.eql('DRAFT')"],
         save=[("taskId", "data.id")],
         note="新建任务为草稿态，指标权重之和必须等于 100"),
    dict(id="TC-TASK-02", group="02-任务", name="创建任务-指标和≠100",
         method="POST", path="/api/tasks", auth=True, token="teacherToken", pre="teacher 已登录",
         body={"title": "用例-权重错误", "description": "权重和=90",
               "classId": 1, "deadline": "2027-01-31T23:59:59",
               "metrics": [{"metricName": "功能", "weight": 50},
                           {"metricName": "规范", "weight": 40}]},
         expect_code=40001, note="Σ权重≠100 返回 40001"),
    dict(id="TC-TASK-03", group="02-任务", name="创建任务-截止时间非法",
         method="POST", path="/api/tasks", auth=True, token="teacherToken", pre="teacher 已登录",
         body={"title": "用例-时间非法", "description": "过去时间",
               "classId": 1, "deadline": "2020-01-01T00:00:00",
               "metrics": [{"metricName": "功能", "weight": 100}]},
         expect_code=30006, note="deadline 早于当前返回 30006"),
    dict(id="TC-TASK-04", group="02-任务", name="任务列表-教师视角",
         method="GET", path="/api/tasks", auth=True, token="teacherToken", pre="teacher 已登录",
         query={"page": "1", "size": "10"},
         expect_code=0, asserts=["pm.expect(j.data.records).to.be.an('array')"],
         note="教师只看本人创建的任务"),
    dict(id="TC-TASK-05", group="02-任务", name="任务列表-学生视角（仅本班已发布）",
         method="GET", path="/api/tasks", auth=True, token="studentToken", pre="student 已登录",
         query={"page": "1", "size": "10"},
         expect_code=0, note="学生只能看到本班 PUBLISHED 状态任务，越界数据不应出现"),
    dict(id="TC-TASK-06", group="02-任务", name="任务详情",
         method="GET", path="/api/tasks/{id}", auth=True, token="teacherToken", pre="TC-TASK-01 已建任务",
         path_vars={"id": "{{taskId}}"},
         expect_code=0, asserts=["pm.expect(j.data.id).to.eql(Number(pm.variables.get('taskId')))"],
         note="按角色视角裁剪字段"),
    dict(id="TC-TASK-07", group="02-任务", name="发布任务 DRAFT→PUBLISHED",
         method="POST", path="/api/tasks/{id}/publish", auth=True, token="teacherToken", pre="TC-TASK-01 已建任务",
         path_vars={"id": "{{taskId}}"},
         expect_code=0, asserts=["pm.expect(j.data.status).to.eql('PUBLISHED')"],
         note="发布后指标集锁定，不可再改"),
    dict(id="TC-TASK-08", group="02-任务", name="编辑已发布任务（应被拒）",
         method="PUT", path="/api/tasks/{id}", auth=True, token="teacherToken", pre="TC-TASK-07 已发布",
         path_vars={"id": "{{taskId}}"},
         body={"title": "试图修改已发布任务", "description": "x", "classId": 1,
               "deadline": "2027-02-28T23:59:59",
               "metrics": [{"metricName": "功能", "weight": 100}]},
         expect_http=None, expect_code=None, note="状态机拒绝，期望业务码非 0（具体码以实际为准）"),

    # ===== 03 提交 =====
    dict(id="TC-SUB-01", group="03-提交", name="提交作业-成功（异步入队）",
         method="POST", path="/api/submissions", auth=True, token="studentToken", pre="TC-TASK-07 任务已发布且未截止",
         query={"taskId": "{{taskId}}"}, form=[("taskId", "{{taskId}}"), ("file", "@test.docx")],
         expect_code=0, asserts=["pm.expect(j.data.id).to.be.above(0)"],
         save=[("submissionId", "data.id")],
         note="返回成功仅代表入队；解析/评测由 Kafka 异步完成"),
    dict(id="TC-SUB-02", group="03-提交", name="提交后轮询状态直至完成",
         method="GET", path="/api/submissions/{id}", auth=True, token="studentToken", pre="TC-SUB-01 已提交",
         path_vars={"id": "{{submissionId}}"},
         expect_code=0, asserts=["pm.expect(j.data.parseStatus).to.be.a('string')"],
         note="需循环调用：PENDING→解析中→SUCCESS；异步链路核心验证点。本地模式因签名URL缺陷当前返回 500（BUG-07）"),
    dict(id="TC-SUB-03", group="03-提交", name="提交-任务已截止",
         method="POST", path="/api/submissions", auth=True, token="studentToken", pre="找一个 deadline 已过且已发布的任务",
         query={"taskId": "{{expiredTaskId}}"}, form=[("taskId", "{{expiredTaskId}}"), ("file", "@test.docx")],
         expect_code=40002, note="超过截止时间返回 40002"),
    dict(id="TC-SUB-04", group="03-提交", name="提交-文件格式不支持",
         method="POST", path="/api/submissions", auth=True, token="studentToken", pre="任务未截止",
         query={"taskId": "{{taskId}}"}, form=[("taskId", "{{taskId}}"), ("file", "@test.exe")],
         expect_code=30001, note="非 doc/docx/pdf 返回 30001"),
    dict(id="TC-SUB-05", group="03-提交", name="我的提交列表",
         method="GET", path="/api/submissions/mine", auth=True, token="studentToken", pre="student 已登录",
         query={"page": "1", "size": "10"},
         expect_code=0, asserts=["pm.expect(j.data.records).to.be.an('array')"],
         note="服务端按本人过滤，不应出现他人提交"),
    dict(id="TC-SUB-06", group="03-提交", name="提交详情-越权访问他人（同形 40400）",
         method="GET", path="/api/submissions/{id}", auth=True, token="studentToken", pre="用他人 submissionId",
         path_vars={"id": "999999"},
         expect_http=404, expect_code=40400,
         note="实测 HTTP 404 + code 40400「请求的资源不存在」；越权与不存在同形，避免 ID 枚举。手工验越权时把 id 换成 otherSubmissionId"),
    dict(id="TC-SUB-07", group="03-提交", name="取消提交",
         method="POST", path="/api/submissions/{id}/cancel", auth=True, token="studentToken", pre="TC-SUB-01 已提交且未完成评价",
         path_vars={"id": "{{submissionId}}"},
         expect_code=0, note="仅学生本人、且评价未完成时可取消"),
    dict(id="TC-SUB-08", group="03-提交", name="下载提交文件（流式）",
         method="GET", path="/api/submissions/{id}/download/stream", auth=True, token="studentToken", pre="TC-SUB-01 已提交",
         path_vars={"id": "{{submissionId}}"},
         expect_http=200, expect_code=None, raw_response=True, note="返回二进制流，只断言状态码，Content-Type 人工核对"),

    # ===== 04 评测 =====
    dict(id="TC-EVAL-01", group="04-评测", name="评价详情-学生看本人",
         method="GET", path="/api/evaluations/{id}", auth=True, token="studentToken", pre="评测已完成",
         path_vars={"id": "{{evaluationId}}"},
         expect_code=0, asserts=["pm.expect(j.data.totalScore).to.be.at.least(0)"],
         note="学生仅限本人，越权走 40400 同形"),
    dict(id="TC-EVAL-02", group="04-评测", name="评价历史版本分页（教师视角）",
         method="GET", path="/api/evaluations/{id}/history", auth=True, token="teacherToken", pre="teacher 有 evaluation:history:view 权限",
         path_vars={"id": "{{evaluationId}}"}, query={"limit": "10"},
         expect_code=0, asserts=["pm.expect(j.data.list).to.be.an('array')",
                                 "pm.expect(j.data).to.have.property('nextCursor')"],
         note="倒序 + 游标分页，参数是 limit 不是 size；返回 list/nextCursor/hasMore"),
    dict(id="TC-EVAL-07", group="04-评测", name="学生查本人评价历史（权限缺口）",
         method="GET", path="/api/evaluations/{id}/history", auth=True, token="studentToken", pre="用本人的 evaluationId",
         path_vars={"id": "{{evaluationId}}"}, query={"limit": "10"},
         expect_http=403, expect_code=40301,
         note="实测 403：STUDENT 角色没有 evaluation:history:view 权限点，与控制器注释「STUDENT限本人」矛盾，登记 BUG-08"),
    dict(id="TC-EVAL-03", group="04-评测", name="教师复核改分",
         method="PUT", path="/api/evaluations/{id}/review", auth=True, token="teacherToken", pre="评测状态为 AI_DONE",
         path_vars={"id": "{{evaluationId}}"},
         body={"totalScore": 85, "metricScores": [{"metricName": "功能完整性", "score": 85}],
               "reviewComment": "接口测试复核"},
         expect_code=0, note="AI_DONE→REVIEWED，写入新版本"),
    dict(id="TC-EVAL-04", group="04-评测", name="触发重评",
         method="POST", path="/api/evaluations/{id}/re-evaluate", auth=True, token="teacherToken", pre="状态为 REVIEWED 或 FAILED",
         path_vars={"id": "{{evaluationId}}"},
         expect_code=0, note="重新投递评测命令到 Kafka"),
    dict(id="TC-EVAL-05", group="04-评测", name="学生发起申诉",
         method="POST", path="/api/evaluations/{id}/appeal", auth=True, token="studentToken", pre="评价已复核",
         path_vars={"id": "{{evaluationId}}"},
         body={"reason": "接口测试：认为评分偏低，申请复评"},
         expect_code=0, note="申诉随机改派其他教师"),
    dict(id="TC-EVAL-06", group="04-评测", name="学生撤回申诉",
         method="POST", path="/api/evaluations/appeals/{id}/withdraw", auth=True, token="studentToken", pre="申诉状态为 PENDING",
         path_vars={"id": "{{appealId}}"},
         expect_code=0, note="仅 PENDING 可撤回"),

    # ===== 05 搜索 =====
    dict(id="TC-SEARCH-01", group="05-搜索", name="全文检索-关键词命中",
         method="GET", path="/api/search", auth=True, token="adminToken", pre="ES 已启动且索引已建",
         query={"q": "任务", "type": "all", "size": "10"},
         expect_code=0, asserts=["pm.expect(j.data).to.have.property('records')",
                                 "pm.expect(j.data.records).to.be.an('array')",
                                 "pm.expect(j.data.total).to.be.above(0)"],
         note="实测返回 records/total/nextCursor/tookMs，没有 hits 字段，单条是 id/type/title/snippet/url/score。BUG-09 修复后此条实测 total=5、首条「任务1」"),
    dict(id="TC-SEARCH-02", group="05-搜索", name="全文检索-空结果",
         method="GET", path="/api/search", auth=True, token="adminToken", pre="无",
         query={"q": "ktqwe", "size": "10"},
         expect_code=0, asserts=["pm.expect(j.data.records.length).to.eql(0)"],
         note="用无意义拉丁串测空结果（实测 0 条），空结果也应是 code=0 而非报错。别用中文无意义串：ngram 2-3 分会切出「存在」这类片段误命中"),
    dict(id="TC-SEARCH-03", group="05-搜索", name="全文检索-学生看不到他人数据",
         method="GET", path="/api/search", auth=True, token="studentToken", pre="库中存在他人提交",
         query={"q": "测试", "type": "all", "size": "20"},
         expect_code=0, note="返回结果不应包含非本人提交/评价"),
    dict(id="TC-SEARCH-04", group="05-搜索", name="全文检索-中文与特殊字符",
         method="GET", path="/api/search", auth=True, token="adminToken", pre="无",
         query={"q": "C2任务 & 测试\"", "size": "10"},
         expect_code=0, note="特殊字符（空格、&、引号）不应导致 500，实测正常返回"),
    dict(id="TC-SEARCH-05", group="05-搜索", name="全文检索-分页游标",
         method="GET", path="/api/search", auth=True, token="adminToken", pre="TC-SEARCH-01 有命中",
         query={"q": "任务", "size": "1"},
         expect_code=0, note="nextCursor 非空时带 cursor 再请求，结果不重复"),

    # ===== 06 权限 =====
    dict(id="TC-RBAC-01", group="06-权限", name="未携带 token 访问受保护接口",
         method="GET", path="/api/auth/me", auth=False, pre="无",
         expect_http=401, expect_code=40101, note="实测：HTTP 401 + code 40101「未登录或登录已过期」，data 为空串"),
    dict(id="TC-RBAC-02", group="06-权限", name="无效 token",
         method="GET", path="/api/auth/me", auth="raw", token="Bearer invalid.token.here", pre="无",
         expect_http=401, expect_code=None, note="签名不合法应 401 且业务码非 0"),
    dict(id="TC-RBAC-03", group="06-权限", name="学生调用教师接口",
         method="POST", path="/api/tasks", auth=True, token="studentToken", pre="student 已登录",
         body={"title": "越权建任务", "description": "x", "classId": 1,
               "deadline": "2027-01-31T23:59:59",
               "metrics": [{"metricName": "功能", "weight": 60},
                           {"metricName": "规范", "weight": 40}]},
         expect_http=403, expect_code=40301,
         note="实测 403+40301。必须传合法 body（≥2 指标且和=100），否则参数校验会先返回 30000 而测不到权限"),
    dict(id="TC-RBAC-04", group="06-权限", name="教师调用管理员接口",
         method="GET", path="/api/admin/users", auth=True, token="teacherToken", pre="teacher 已登录",
         query={"page": "1", "size": "10"},
         expect_http=403, expect_code=40301, note="实测：HTTP 403 + code 40301「无操作权限」"),
    dict(id="TC-RBAC-05", group="06-权限", name="学生访问管理员 Kafka 接口",
         method="GET", path="/api/admin/kafka/status", auth=True, token="studentToken", pre="student 已登录",
         expect_http=403, expect_code=40301, note="实测 403+40301，演示接口仅管理员可见"),
    dict(id="TC-RBAC-06", group="06-权限", name="修改他人个人资料",
         method="PUT", path="/api/profile", auth=True, token="studentToken", pre="student 已登录",
         body={"realName": "改名测试", "phone": "13900000000"},
         expect_code=0, note="只能改自己；服务端以 token 主体为准，不接受传他人 id"),
    dict(id="TC-RBAC-07", group="06-权限", name="管理员用户列表",
         method="GET", path="/api/admin/users", auth=True, token="adminToken", pre="admin 已登录",
         query={"page": "1", "size": "10"},
         expect_code=0, asserts=["pm.expect(j.data.records).to.be.an('array')"],
         note="管理员正常访问，作为 403 用例的对照"),

    # ===== 07 通知 =====
    dict(id="TC-NOTI-01", group="07-通知", name="通知列表",
         method="GET", path="/api/notifications", auth=True, token="studentToken", pre="无",
         query={"size": "30"}, expect_code=0,
         asserts=["pm.expect(j.data).to.be.an('array')"],
         note="实测 data 直接是数组（不是分页对象），铃铛下拉用的简单列表"),
    dict(id="TC-NOTI-02", group="07-通知", name="通知分页-按类型筛选",
         method="GET", path="/api/notifications/page", auth=True, token="studentToken", pre="无",
         query={"page": "1", "size": "20", "unread": "true"},
         expect_code=0, note="unread=true 只看未读"),
    dict(id="TC-NOTI-03", group="07-通知", name="标记单条已读",
         method="POST", path="/api/notifications/{id}/read", auth=True, token="studentToken", pre="存在未读通知",
         path_vars={"id": "{{notificationId}}"},
         expect_code=0, note="只能标自己的通知"),
    dict(id="TC-NOTI-04", group="07-通知", name="未读数统计",
         method="GET", path="/api/notifications/unread-count", auth=True, token="studentToken", pre="无",
         expect_code=0, asserts=["pm.expect(j.data.unread).to.be.a('number')"],
         note="返回 {unread: N}，应与列表未读条数一致"),

    # ===== 08 报表 =====
    dict(id="TC-REPORT-01", group="08-报表", name="教师四图概览",
         method="GET", path="/api/reports/overview", auth=True, token="teacherToken", pre="teacher 已登录",
         expect_code=0, note="按任教任务聚合"),
    dict(id="TC-REPORT-02", group="08-报表", name="学生个人四图",
         method="GET", path="/api/reports/overview/me", auth=True, token="studentToken", pre="student 已登录",
         expect_code=0, note="仅统计本人提交"),
    dict(id="TC-REPORT-03", group="08-报表", name="创建异步导出任务",
         method="POST", path="/api/reports/exports", auth=True, token="teacherToken", pre="有可导出数据",
         body={"scope": "teacher", "format": "xlsx"},
         expect_code=0, asserts=["pm.expect(j.data.status).to.be.oneOf(['QUEUED','GENERATING','DONE'])"],
         save=[("exportId", "data.id")],
         note="QUEUED→GENERATING→DONE/FAILED，异步任务"),

    # ===== 09 Kafka =====
    dict(id="TC-KAFKA-01", group="09-Kafka", name="事件总线状态",
         method="GET", path="/api/admin/kafka/status", auth=True, token="adminToken", pre="admin 已登录",
         expect_code=0, note="返回拓扑与 Redis 账本统计，答辩演示入口"),
    dict(id="TC-KAFKA-02", group="09-Kafka", name="最近消费事件列表",
         method="GET", path="/api/admin/kafka/events", auth=True, token="adminToken", pre="无",
         expect_code=0, note="来自 Redis List，最多 20 条"),
    dict(id="TC-KAFKA-03", group="09-Kafka", name="手动发布演示事件",
         method="POST", path="/api/admin/kafka/events", auth=True, token="adminToken", pre="Kafka 9092 在运行",
         body={"type": "DEMO", "payload": {"msg": "接口测试演示事件"}},
         expect_code=0, note="发布后应能在 events 列表里查到该条"),
    dict(id="TC-KAFKA-04", group="09-Kafka", name="重放解析消息",
         method="POST", path="/api/admin/mq/submissions/{id}/replay-parse", auth=True, token="adminToken", pre="存在失败提交",
         path_vars={"id": "{{submissionId}}"},
         expect_code=0, note="重投 aies.parse.commands，验证死信补偿"),
    dict(id="TC-KAFKA-05", group="09-Kafka", name="重放评测消息",
         method="POST", path="/api/admin/mq/submissions/{id}/replay-evaluation", auth=True, token="adminToken", pre="存在失败评测",
         path_vars={"id": "{{submissionId}}"},
         expect_code=0, note="重投 aies.eval.commands"),

    # ===== 10 文件 =====
    dict(id="TC-FILE-01", group="10-文件", name="初始化分片上传",
         method="POST", path="/api/upload/init", auth=True, token="teacherToken", pre="teacher 已登录",
         body={"fileName": "test-large.pdf", "fileSize": 10485760, "chunkSize": 2097152},
         expect_code=0, asserts=["pm.expect(j.data.uploadId).to.be.a('string')"],
         save=[("uploadId", "data.uploadId")],
         note="返回 uploadId 与已有分片列表，支持断点续传"),
    dict(id="TC-FILE-02", group="10-文件", name="上传单个分片",
         method="POST", path="/api/upload/chunk", auth=True, token="teacherToken", pre="TC-FILE-01 已 init",
         form=[("uploadId", "{{uploadId}}"), ("index", "0"), ("file", "@chunk0.bin")],
         expect_code=0, note="服务端边收边算 MD5"),
    dict(id="TC-FILE-03", group="10-文件", name="合并分片（完整）",
         method="POST", path="/api/upload/complete", auth=True, token="teacherToken", pre="全部分片已上传",
         body={"uploadId": "{{uploadId}}"},
         expect_code=0, note="存在坏块时返回 badChunks 通知定向重传"),
    dict(id="TC-FILE-04", group="10-文件", name="损坏分片后合并（异常）",
         method="POST", path="/api/upload/corrupt-chunk", auth=True, token="teacherToken", pre="已有分片",
         body={"uploadId": "{{uploadId}}", "index": 0},
         expect_code=None, note="演示用：破坏分片后 complete 应识别坏块"),

    # ===== 11 其他 =====
    dict(id="TC-MISC-01", group="11-其他", name="健康检查",
         method="GET", path="/api/health", auth=False, pre="无",
         expect_code=0, asserts=["pm.expect(j.data).to.eql('ok')"], note="部署自检入口"),
    dict(id="TC-MISC-02", group="11-其他", name="修改个人资料",
         method="PUT", path="/api/profile", auth=True, token="studentToken", pre="student 已登录",
         body={"realName": "周同学", "phone": "13900001111"},
         expect_code=0, note="只能改本人"),
    dict(id="TC-MISC-03", group="11-其他", name="行为埋点批量上报",
         method="POST", path="/api/behavior/batch", auth=True, token="studentToken", pre="无",
         body={"events": [{"clientEventId": "evt-001", "eventType": "CLICK",
                          "scene": "task_list", "occurTime": "2026-12-14T10:00:00"}]},
         expect_code=0, note="返回 accepted/duplicated/dropped/throttled 计数"),
    dict(id="TC-MISC-04", group="11-其他", name="退出登录（必须最后执行）",
         method="POST", path="/api/auth/logout", auth=True, token="adminToken", pre="所有 admin 用例已跑完",
         expect_http=204, expect_code=None, raw_response=True,
         note="实测 204 空体，只校验状态码不解析 JSON。AT 进 Redis 黑名单后 adminToken 立即失效，所以排在最后"),
]


def build_test_script(case):
    """生成 Apifox / Postman 兼容的测试脚本行。"""
    lines = []
    http = case.get("expect_http", 200)
    if http is not None:
        lines.append('pm.test("HTTP %d", function () { pm.response.to.have.status(%d); });' % (http, http))
    if case.get("raw_response"):
        return lines
    lines.append('var j = pm.response.json();')
    code = case.get("expect_code")
    if code is not None:
        lines.append('pm.test("业务码 %d", function () { pm.expect(j.code).to.eql(%d); });' % (code, code))
    else:
        lines.append('pm.test("业务码为拒绝态", function () { pm.expect(j.code).to.not.eql(0); });')
    for a in case.get("asserts", []):
        lines.append('pm.test("字段断言", function () { ' + a + '; });')
    for var, path in case.get("save", []):
        lines.append('pm.environment.set("%s", j.%s);' % (var, path))
    return lines


def build_url(case):
    path = case["path"]
    for k, v in case.get("path_vars", {}).items():
        path = path.replace("{" + k + "}", v)
    raw = "{{baseUrl}}" + path
    query = case.get("query", {})
    if query:
        raw += "?" + "&".join("%s=%s" % (k, v) for k, v in query.items())
    return {
        "raw": raw,
        "host": ["{{baseUrl}}"],
        "path": [p for p in path.split("/") if p],
        "query": [{"key": k, "value": str(v)} for k, v in query.items()],
    }


def build_request(case):
    headers = []
    auth = case.get("auth")
    if auth is True:
        headers.append({"key": "Authorization", "value": "Bearer {{" + case.get("token", "adminToken") + "}}"})
    elif auth == "raw":
        headers.append({"key": "Authorization", "value": case.get("token", "")})

    req = {
        "method": case["method"],
        "header": headers,
        "url": build_url(case),
    }

    if case.get("form"):
        boundary = []
        for k, v in case["form"]:
            if v.startswith("@"):
                boundary.append({"key": k, "type": "file", "src": v[1:]})
            else:
                boundary.append({"key": k, "value": v, "type": "text"})
        req["body"] = {"mode": "formdata", "formdata": boundary}
    elif case.get("body"):
        req["body"] = {
            "mode": "raw",
            "raw": json.dumps(case["body"], ensure_ascii=False, indent=2),
            "options": {"raw": {"language": "json"}},
        }
        headers.append({"key": "Content-Type", "value": "application/json"})

    req["event"] = [{
        "listen": "test",
        "script": {"type": "text/javascript", "exec": build_test_script(case)},
    }]
    return req


def to_postman(cases):
    groups = {}
    order = []
    for c in cases:
        g = c["group"]
        if g not in groups:
            groups[g] = []
            order.append(g)
        groups[g].append({
            "name": "%s %s" % (c["id"], c["name"]),
            "request": build_request(c),
            "response": [],
        })
    return {
        "info": {
            "name": "AIES 接口测试 v2（Kafka + ES 版）",
            "description": "由 gen_testcases.py 生成，共 %d 条。先跑 00-准备 分组取 token，再按分组执行。" % len(cases),
            "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json",
        },
        "variable": [
            {"key": "baseUrl", "value": "http://localhost:8080"},
            {"key": "captchaId", "value": ""},
            {"key": "captchaCode", "value": ""},
            {"key": "adminToken", "value": ""},
            {"key": "teacherToken", "value": ""},
            {"key": "studentToken", "value": ""},
            {"key": "adminRefreshToken", "value": ""},
            {"key": "taskId", "value": ""},
            {"key": "submissionId", "value": ""},
            {"key": "evaluationId", "value": ""},
            {"key": "appealId", "value": ""},
            {"key": "notificationId", "value": ""},
            {"key": "exportId", "value": ""},
            {"key": "uploadId", "value": ""},
            {"key": "expiredTaskId", "value": ""},
            {"key": "otherSubmissionId", "value": ""},
        ],
        "item": [{"name": g, "item": groups[g]} for g in order],
    }


def to_markdown(cases):
    lines = []
    lines.append("# AIES 接口测试用例 v2（Kafka + ES 版）\n")
    lines.append("共 %d 条，按 113 个接口筛出的核心路径。每条的请求参数、期望结果见下表，"
                 "对应 Postman 集合 `AIES-postman-v2.json`（可直接导入 Apifox）。\n" % len(cases))
    lines.append("## 执行顺序（很重要）\n")
    lines.append("1. 先起环境：Redis(6379) → Kafka(9092) → ES(9200) → 后端(8080)，`start-aies.bat` 一键拉起。\n")
    lines.append("2. 跑 `00-准备` 组拿三个角色的 token（验证码步骤见下节）。\n")
    lines.append("3. 再按 01 → 11 顺序跑。退出登录在最后一组末尾，它会让 adminToken 立即失效。\n")
    lines.append("4. Kafka/ES 没起来时，03-提交、05-搜索、09-Kafka 三组必然失败，属环境问题，不算代码缺陷。\n")
    lines.append("\n## 验证码怎么过\n")
    lines.append("图形验证码是强校验，明文只存在 Redis，Apifox 读不到，所以登录是唯一需要手工介入的地方：\n")
    lines.append("1. 跑 `TC-PREP-00`，响应里的 `captchaId` 自动写入环境变量。\n")
    lines.append("2. PowerShell 执行 `redis-cli -a pass4Redis -n 0 GET auth:captcha:{captchaId}`，把 4 位明文填进环境变量 `captchaCode`。\n")
    lines.append("3. 跑 `TC-PREP-01/02/03`。**验证码一次性**，换角色要重复第 1-2 步。\n")
    lines.append("4. 嫌麻烦就跑 `python login_helper.py`：自动取码 + 登录三角色，token 直接写入 `AIES-env-v2.json`，导入 Apifox 环境后跳过整组 00。\n")
    lines.append("\n## 测试环境\n")
    lines.append("- 后端 `http://localhost:8080`，前端 `http://localhost:5173`\n")
    lines.append("- 测试账号：`admin` / `teacher` / `student`，密码统一 `Aies@123456`\n")
    lines.append("- 分页统一 `page` / `size`；评价历史是 `cursor` / `limit`，别混用\n")

    cur = None
    for c in cases:
        if c["group"] != cur:
            cur = c["group"]
            lines.append("\n## %s\n" % cur)
            lines.append("| 编号 | 用例 | 方法与路径 | 前置条件 | 期望 |")
            lines.append("|---|---|---|---|---|")
        method = c["method"]
        path = c["path"]
        pv = c.get("path_vars")
        if pv:
            path = path + "（" + ", ".join("%s=%s" % (k, v) for k, v in pv.items()) + "）"
        q = c.get("query")
        qs = ""
        if q:
            qs = "?" + "&".join("%s=%s" % (k, v) for k, v in q.items())
        methodpath = "%s `%s%s`" % (method, path, qs)
        pre = c.get("pre", "-")
        code = c.get("expect_code")
        http = c.get("expect_http", 200)
        http_txt = ("HTTP %d" % http) if http is not None else "HTTP 不限"
        if c.get("raw_response"):
            exp = http_txt + "（只校验状态码）"
        elif code is None:
            exp = http_txt + "，业务码非 0"
        elif http is not None and http != 200:
            exp = "%s + `code=%d`" % (http_txt, code)
        else:
            exp = "`code=%d`" % code
        note = c.get("note", "")
        name = c["name"] + ("<br><sub>%s</sub>" % note if note else "")
        lines.append("| %s | %s | %s | %s | %s |" % (c["id"], name, methodpath, pre, exp))

    lines.append("\n## 异步与性能关注点\n")
    lines.append("1. **提交是异步的**：`POST /api/submissions` 成功只代表入队，解析与评测由 Kafka 消费完成。"
                 "TC-SUB-02 必须轮询 `GET /api/submissions/{id}` 直到 `parseStatus` 稳定，不能立即断言分数。\n")
    lines.append("2. **重复提交**：同一任务连续提交两次，应按版本号递增而不是覆盖，旧版本可追溯。\n")
    lines.append("3. **消息不丢**：Kafka 重启后，未消费的消息应能继续被消费（`aies.parse.commands` 偏移量不丢）。\n")
    lines.append("4. **死信补偿**：故意投递格式错误的文件，消息应进入 `.dlt` 主题，可通过 `replay-parse` 重放。\n")
    lines.append("5. **搜索一致性**：提交完成后约 30 秒（索引轮询周期）搜索才可见，验证前需等待。\n")

    lines.append("\n## 本轮实测发现的缺陷\n")
    lines.append("**BUG-07　本地模式下提交详情接口 500（S-03）**\n")
    lines.append("- 现象：`GET /api/submissions/{id}` 查任何一条存在且可见的提交都返回 `HTTP 500`、`code=50000`、"
                 "`message=本地模式不支持签名URL`，学生查自己刚提交的记录同样复现。\n")
    lines.append("- 根因：`SubmissionService.detail()` 第 271 行无条件调用 `fileStorage.presignedGetUrl(...)`，"
                 "而 `LocalFileStorage.presignedGetUrl()` 直接抛 `BusinessException(50000)`。\n")
    lines.append("- 影响：`FILESTORE_MODE=local`（本地开发与答辩演示的默认配置）下提交详情整页报错，S-03 用例必然失败；"
                 "minio 模式不受影响。\n")
    lines.append("- 建议：本地模式让 `downloadUrl` 返回 null 或降级为已有的同源流式下载地址 "
                 "`/api/submissions/{id}/download/stream`，不要直接抛 500。\n")
    lines.append("\n**BUG-08　学生查不了本人评价历史（权限点缺失，E-04）**\n")
    lines.append("- 现象：`GET /api/evaluations/{id}/history` 学生调用返回 `403 / 40301`，即使查的是自己的评价。\n")
    lines.append("- 根因：控制器注释写「STUDENT限本人」，但 `sys_role_permission` 里 STUDENT 的权限集只有 "
                 "`auth:logout / evaluation:view / report:view / report:view:student / submission:upload / "
                 "submission:view / task:view / user:me`，没有 `evaluation:history:view`，`@PreAuthorize` 直接拦掉。\n")
    lines.append("- 影响：学生在评价详情里看不到「AI 分 vs 复核分」的历史版本对比，UC-25 对该角色不可用。\n")
    lines.append("- 建议：给 STUDENT 补 `evaluation:history:view` 权限点（服务层已按本人收敛，放开不会有越权风险）。\n")
    lines.append("\n**BUG-09　全文检索第一页恒为空结果（已修复）**\n")
    lines.append("- 现象：`GET /api/search?q=任务` 无论 `type` 传 all/task/空都返回 `total=0`，但 ES 里 `aies_search` 有 21 条文档，"
                 "直接对 ES 查 `match title=任务` 能命中 5 条。\n")
    lines.append("- 根因：`EsSearchGateway.search()` 无条件 `.searchAfter(searchAfter)`，第一页 `decodeCursor(null)` 给的是空列表，"
                 "客户端序列化成 `\"search_after\": []`，ES 报 `illegal_argument_exception: Values must contains at least one value`；"
                 "异常被 `EsSearchService` 的 catch 捕获后**静默降级为空结果**，前端只看到 0 条，连报错都没有。\n")
    lines.append("- 修法：只有游标非空时才调用 `searchAfter`。修复后实测 admin 搜「任务」`total=5`，`type=task` 收敛到 3 条，"
                 "学生视角 2 条（权限过滤生效），`size=2` 连翻两页无重复，日志零降级告警。\n")
    lines.append("\n**数据说明：提交 9 的文件不在本地 storage**\n")
    lines.append("- `GET /api/submissions/9/download/stream` 返回 `404/40400`，但同一 id 的详情能过归属校验，"
                 "说明 DB 有记录、`./storage` 下缺物理文件（组员导入的 sql 只带数据不带文件）。\n")
    lines.append("- 这不是代码缺陷。跑 TC-SUB-08 前请先用 TC-SUB-01 真上传一份文件。\n")

    lines.append("\n**观察：参数校验发生在权限校验之前**\n")
    lines.append("- 学生越权 `POST /api/tasks` 时，如果 body 只给 1 个指标，会先拿到 `400/30000「评价指标至少2项」` 而不是 `403`。\n")
    lines.append("- 这不算缺陷（Spring 参数绑定先于方法调用），但写越权用例必须传**合法 body**才能测到权限，TC-RBAC-03 已按此修正。\n")
    return re.sub(r"\n{3,}", "\n\n", "\n".join(lines))


def main():
    md = to_markdown(CASES)
    p_md = os.path.join(OUT_DIR, "AIES-测试用例-v2.md")
    with open(p_md, "w", encoding="utf-8") as f:
        f.write(md)

    collection = to_postman(CASES)
    p_json = os.path.join(OUT_DIR, "AIES-postman-v2.json")
    with open(p_json, "w", encoding="utf-8") as f:
        json.dump(collection, f, ensure_ascii=False, indent=2)

    print("用例数:", len(CASES))
    groups = {}
    for c in CASES:
        groups[c["group"]] = groups.get(c["group"], 0) + 1
    for g in sorted(groups):
        print("  %-12s %d" % (g, groups[g]))
    print("输出:", p_md)
    print("输出:", p_json)


if __name__ == "__main__":
    main()