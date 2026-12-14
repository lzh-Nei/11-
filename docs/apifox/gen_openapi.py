# -*- coding: utf-8 -*-
"""从 AIES 后端源码生成 OpenAPI 3.0 文档，供 Apifox 导入。

用法：python gen_openapi.py
输出：同目录 AIES-openapi.json
代码更新后重跑即可同步接口。
"""
import re
import os
import json
import glob

ROOT = r'D:\code\java_code\11-\backend\src\main\java\com\aies'
OUT_DIR = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(OUT_DIR, 'AIES-openapi.json')

# 控制器 -> 分组（沿用原用例集的 01/03 编号风格）
TAG_MAP = {
    'AuthController': '01-认证',
    'TaskController': '02-任务',
    'SubmissionController': '03-提交',
    'EvaluationController': '04-评测',
    'ReportController': '05-报表',
    'NotificationController': '06-通知',
    'ChatController': '07-聊天',
    'RecommendController': '08-推荐',
    'BehaviorController': '09-行为',
    'UploadController': '10-文件上传',
    'DownloadController': '10-文件下载',
    'FileController': '10-文件管理',
    'AdminController': '11-管理员',
    'TeacherWorkflowController': '12-教师工作流',
    'SearchController': '13-搜索',
    'KafkaEventController': '14-Kafka',
    'HealthController': '15-系统',
    'ProfileController': '16-个人中心',
}

# 免登录白名单（与 SecurityConfig permitAll 对齐）
PUBLIC_PATHS = {
    '/api/auth/captcha', '/api/auth/login', '/api/auth/refresh',
    '/api/auth/email-code', '/api/auth/login/email', '/api/auth/register',
    '/api/auth/password/forgot', '/api/auth/password/reset', '/api/health',
}

JAVA_TYPE_MAP = {
    'String': 'string', 'int': 'integer', 'Integer': 'integer',
    'long': 'integer', 'Long': 'integer', 'boolean': 'boolean',
    'Boolean': 'boolean', 'double': 'number', 'Double': 'number',
    'BigDecimal': 'number', 'float': 'number', 'Float': 'number',
}


def read_file(path):
    with open(path, 'r', encoding='utf-8') as f:
        return f.read()


def java_type_to_openapi(t):
    t = t.strip()
    if t in JAVA_TYPE_MAP:
        return {'type': JAVA_TYPE_MAP[t]}
    if t.startswith('List<') or t.startswith('Set<'):
        inner = t[t.index('<') + 1:-1]
        return {'type': 'array', 'items': java_type_to_openapi(inner)}
    if t.startswith('Map<'):
        return {'type': 'object'}
    if t in ('MultipartFile',):
        return {'type': 'string', 'format': 'binary'}
    return {'type': 'object', 'x-java-type': t}


def parse_dtos():
    """解析 dto 包里的 class 字段，生成 schema。"""
    schemas = {}
    for path in glob.glob(os.path.join(ROOT, 'dto', '*.java')):
        name = os.path.splitext(os.path.basename(path))[0]
        content = read_file(path)
        props = {}
        # 普通字段：private Type name;
        for m in re.finditer(r'private\s+(?!static|final)([\w<>,\[\]\s]+?)\s+(\w+)\s*;', content):
            ftype, fname = m.group(1).strip(), m.group(2)
            if ftype in ('class', 'interface'):
                continue
            props[fname] = java_type_to_openapi(ftype)
        # record 组件：record X(Type a, Type b)
        rec = re.search(r'record\s+' + re.escape(name) + r'\s*\(([^)]*)\)', content)
        if rec:
            for part in rec.group(1).split(','):
                part = part.strip()
                if not part:
                    continue
                seg = part.split()
                if len(seg) >= 2:
                    ftype, fname = ' '.join(seg[:-1]), seg[-1]
                    if ftype.startswith('@'):
                        ftype = seg[1] if len(seg) > 2 else 'String'
                        fname = seg[-1]
                    props[fname] = java_type_to_openapi(ftype)
        if props:
            schemas[name] = {
                'type': 'object',
                'properties': props,
                'x-java-class': name,
            }
    return schemas


def _clean_javadoc_text(text):
    t = text.replace('/**', '').replace('*/', '')
    for raw in t.split('\n'):
        line = raw.strip().lstrip('*').strip()
        if line and not line.startswith('@'):
            return line
    return ''


def find_javadoc(lines, idx):
    """从 idx 向上越过注解/空行，取紧邻的 Javadoc 首行描述。"""
    i = idx - 1
    while i >= 0:
        s = lines[i].strip()
        if s == '' or s.startswith('@'):
            i -= 1
            continue
        break
    if i < 0:
        return ''
    s = lines[i].strip()
    if not s.endswith('*/'):
        return ''
    # 单行 Javadoc：/** xxx */
    if s.startswith('/**'):
        return _clean_javadoc_text(s)
    # 多行 Javadoc：向上收集到以 /** 开头的那一行为止
    block = [lines[i]]
    i -= 1
    while i >= 0:
        block.insert(0, lines[i])
        if '/**' in lines[i]:
            break
        i -= 1
    return _clean_javadoc_text('\n'.join(block))


def parse_params(signature):
    params = []
    body = None
    # 去掉 public/泛型干扰，按逗号切（简化：参数里不会有嵌套逗号泛型）
    inner = signature[signature.index('(') + 1:signature.rindex(')')]
    depth = 0
    buf = ''
    parts = []
    for ch in inner:
        if ch == '<':
            depth += 1
        elif ch == '>':
            depth -= 1
        if ch == ',' and depth == 0:
            parts.append(buf)
            buf = ''
        else:
            buf += ch
    if buf.strip():
        parts.append(buf)

    for p in parts:
        p = p.strip()
        if not p:
            continue
        m_body = re.search(r'@RequestBody\s+(?:@Valid\s+)?([\w<>]+)\s+(\w+)', p)
        if m_body:
            body = m_body.group(1)
            continue
        m_req = re.search(r'@RequestParam(?:\(([^)]*)\))?\s+(?:@\w+\s+)*([\w<>]+)\s+(\w+)', p)
        if m_req:
            args, ptype, pname = m_req.group(1) or '', m_req.group(2), m_req.group(3)
            name = re.search(r'"([^"]+)"', args)
            required = r'required\s*=\s*false' not in args
            params.append({
                'name': name.group(1) if name else pname,
                'in': 'query',
                'required': required,
                'schema': java_type_to_openapi(ptype),
            })
            continue
        m_path = re.search(r'@PathVariable(?:\(([^)]*)\))?\s+(?:@\w+\s+)*([\w<>]+)\s+(\w+)', p)
        if m_path:
            args, ptype, pname = m_path.group(1) or '', m_path.group(2), m_path.group(3)
            name = re.search(r'"([^"]+)"', args)
            params.append({
                'name': name.group(1) if name else pname,
                'in': 'path',
                'required': True,
                'schema': java_type_to_openapi(ptype),
            })
            continue
    return params, body


def squash(path):
    path = re.sub(r'/+', '/', path)
    if len(path) > 1 and path.endswith('/'):
        path = path[:-1]
    return path or '/'


def main():
    paths = {}
    tag_counts = {}
    files = sorted(glob.glob(os.path.join(ROOT, '**', '*Controller.java'), recursive=True))
    for path in files:
        cls = os.path.splitext(os.path.basename(path))[0]
        tag = TAG_MAP.get(cls, cls)
        content = read_file(path)
        lines = content.split('\n')

        prefix_m = re.search(r'@RequestMapping\("([^"]*)"\)', content)
        prefix = prefix_m.group(1) if prefix_m else ''

        for i, line in enumerate(lines):
            m = re.match(r'\s*@(Get|Post|Put|Delete|Patch)Mapping\b', line)
            if not m:
                continue
            method = m.group(1).upper()

            # 收集注解块（处理跨行括号）
            ann_lines = [line]
            j = i
            balance = line.count('(') - line.count(')')
            while balance > 0 and j + 1 < len(lines):
                j += 1
                ann_lines.append(lines[j])
                balance += lines[j].count('(') - lines[j].count(')')
            ann_text = ' '.join(ann_lines)
            sub_m = re.search(r'"([^"]*)"', ann_text)
            sub = sub_m.group(1) if sub_m else ''

            # 收集方法签名
            sig_lines = []
            k = j + 1
            while k < len(lines) and k < j + 14:
                s = lines[k].strip()
                if s.startswith('@') or s == '':
                    k += 1
                    continue
                sig_lines.append(lines[k])
                if '{' in lines[k] or ';' in lines[k]:
                    break
                k += 1
            signature = ' '.join(sig_lines)
            if '(' not in signature:
                continue

            full = squash(prefix + '/' + sub) if sub else squash(prefix)
            summary = find_javadoc(lines, i)
            # 权限注解可能在 mapping 之前一两行
            pre_block = ' '.join(lines[max(0, i - 3):i])
            has_pre = '@PreAuthorize' in pre_block

            params, body = parse_params(signature)
            need_auth = (full not in PUBLIC_PATHS)

            op = {
                'tags': [tag],
                'summary': summary or (cls + ' ' + method + ' ' + full),
                'operationId': method.lower() + '_' + re.sub(r'\W+', '_', full).strip('_'),
            }
            if params:
                op['parameters'] = params
            if body:
                schema_name = body.split('<')[0]
                op['requestBody'] = {
                    'required': True,
                    'content': {
                        'application/json': {
                            'schema': {'$ref': '#/components/schemas/' + schema_name}
                        }
                    },
                }
            if has_pre:
                op['security'] = [{'bearerAuth': []}]
            elif need_auth:
                op['security'] = [{'bearerAuth': []}]
            op['responses'] = {
                '200': {
                    'description': '统一响应体',
                    'content': {
                        'application/json': {
                            'schema': {
                                'type': 'object',
                                'properties': {
                                    'code': {'type': 'integer', 'example': 0},
                                    'message': {'type': 'string', 'example': 'success'},
                                    'data': {'type': 'object', 'nullable': True},
                                },
                            }
                        }
                    },
                }
            }
            paths.setdefault(full, {})[method.lower()] = op
            tag_counts[tag] = tag_counts.get(tag, 0) + 1

    schemas = parse_dtos()
    spec = {
        'openapi': '3.0.3',
        'info': {
            'title': 'AIES 教学评价系统 API',
            'version': '1.0.0',
            'description': '由后端源码自动生成；含 Kafka 异步链路与 Elasticsearch 全文检索。'
                           '鉴权方式：先调 /api/auth/captcha 取验证码，再 /api/auth/login 拿 accessToken，'
                           '在 Apifox 环境变量中配置 Bearer {{token}}。',
        },
        'servers': [
            {'url': 'http://localhost:8080', 'description': '本地后端'},
            {'url': 'http://localhost:5173', 'description': '本地前端代理'},
        ],
        'tags': [{'name': t, 'description': t} for t in sorted(tag_counts)],
        'paths': dict(sorted(paths.items())),
        'components': {
            'securitySchemes': {
                'bearerAuth': {'type': 'http', 'scheme': 'bearer', 'bearerFormat': 'JWT'}
            },
            'schemas': dict(sorted(schemas.items())),
        },
    }

    os.makedirs(OUT_DIR, exist_ok=True)
    with open(OUT, 'w', encoding='utf-8') as f:
        json.dump(spec, f, ensure_ascii=False, indent=2)

    total = sum(tag_counts.values())
    print('输出:', OUT)
    print('路径数:', len(spec['paths']), ' 接口数:', total, ' DTO schema:', len(schemas))
    for t in sorted(tag_counts):
        print('  %-16s %d' % (t, tag_counts[t]))


if __name__ == '__main__':
    main()