#!/usr/bin/env bash
# =====================================================================
# AIES 云端增量更新脚本（在服务器执行）
# 前置：新 jar 与前端 tar 已上传到服务器 /tmp
# 用法：sudo bash /opt/aies/update.sh [/tmp/aies-server-1.0.0.jar /tmp/dist.tgz]
# 特性：旧 jar / 旧 dist 先备份 → 原子替换 → 重启 app → 健康检查
#       健康检查不通过自动回滚到备份版本
# 注意：Flyway 迁移不可回滚，改 schema 前请先 mysqldump 备份
# =====================================================================
set -euo pipefail

APP_DIR="${APP_DIR:-/opt/aies}"
COMPOSE=(-f compose-dev.yml -f compose-prod.yml)
JAR="$APP_DIR/backend/target/aies-server-1.0.0.jar"
NEW_JAR="${1:-/tmp/aies-server-1.0.0.jar}"
NEW_DIST="${2:-/tmp/dist.tgz}"
STAMP="$(date +%m%d%H%M)"
HEALTH="http://127.0.0.1/api/health"

log()  { printf '\n\033[1;32m==> %s\033[0m\n' "$*"; }
warn() { printf '\033[1;33m[注意] %s\033[0m\n' "$*"; }
die()  { printf '\033[1;31m[失败] %s\033[0m\n' "$*" >&2; exit 1; }

[ "$(id -u)" -eq 0 ] || die "请用 sudo 执行：sudo bash $0"
[ -f "$NEW_JAR" ] || die "缺少新 jar：$NEW_JAR"
[ -f "$NEW_DIST" ] || die "缺少新前端包：$NEW_DIST"
[ -d "$APP_DIR" ] || die "目录不存在：$APP_DIR"

wait_healthy() {
  for _ in $(seq 1 90); do
    if curl -fsS --max-time 3 "$HEALTH" >/dev/null 2>&1 \
       && curl -fsS --max-time 3 "http://127.0.0.1/" >/dev/null 2>&1; then
      return 0
    fi
    sleep 2
  done
  return 1
}

# 清空目录内容但保留目录本身：nginx 的 bind mount 绑的是 inode，
# 直接 rm -rf 目录会让容器继续挂在已删除的旧 inode 上，首页立刻变 403
clear_dir() {
  mkdir -p "$1"
  find "$1" -mindepth 1 -maxdepth 1 -exec rm -rf {} +
}

cd "$APP_DIR"

# ---------------------------------------------------------------- 备份
log "备份当前版本（戳 $STAMP）"
[ -f "$JAR" ] && cp -f "$JAR" "$JAR.bak.$STAMP"
if [ -d frontend/dist ]; then
  rm -rf "frontend/dist.bak.$STAMP"
  cp -r frontend/dist "frontend/dist.bak.$STAMP"
fi

# ---------------------------------------------------------------- 替换后端
# 同目录临时文件 + mv：避免容器启动瞬间读到写了一半的 jar
log "替换后端 jar"
cp -f "$NEW_JAR" "$JAR.new" && mv -f "$JAR.new" "$JAR"

# ---------------------------------------------------------------- 替换前端
# dist 是 nginx 的挂载目录，替换文件即生效，无需重启 nginx；
# 必须原地清空再解包（保留 inode），否则 bind mount 会指向被删除的旧目录 → 首页 403
log "替换前端 dist"
clear_dir frontend/dist
tar xzf "$NEW_DIST" -C frontend/dist --strip-components=1
[ -f frontend/dist/index.html ] || die "前端包结构异常：解包后缺少 dist/index.html"

# ---------------------------------------------------------------- 重启与健康检查
log "重启 app 容器"
docker compose "${COMPOSE[@]}" restart app >/dev/null

if wait_healthy; then
  log "更新完成，健康检查通过"
  curl -fsS "$HEALTH"; echo
  echo "回滚用：cp -f $JAR.bak.$STAMP $JAR && cd $APP_DIR && docker compose ${COMPOSE[*]} restart app"
  exit 0
fi

# ---------------------------------------------------------------- 自动回滚
warn "健康检查失败，开始回滚旧版本"
APP_ID="$(docker compose "${COMPOSE[@]}" ps -q app || true)"
[ -n "$APP_ID" ] && docker logs --since 5m "$APP_ID" 2>&1 | tail -30 || true

[ -f "$JAR.bak.$STAMP" ] && cp -f "$JAR.bak.$STAMP" "$JAR"
if [ -d "frontend/dist.bak.$STAMP" ]; then
  clear_dir frontend/dist
  cp -a "frontend/dist.bak.$STAMP/." frontend/dist/
fi
docker compose "${COMPOSE[@]}" restart app >/dev/null

if wait_healthy; then
  die "已回滚到旧版本（服务已恢复），请检查新版本启动日志后再发布"
else
  die "回滚后仍不健康，需人工介入：docker compose ${COMPOSE[*]} logs app"
fi
