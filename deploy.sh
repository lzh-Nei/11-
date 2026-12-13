#!/usr/bin/env bash
# =====================================================================
# AIES 云服务器初始化 + 部署脚本（Ubuntu 22.04 / 2核4G）
# 用法：
#   1) 把仓库上传到 /opt/aies（含 backend/target/*.jar、frontend/dist、compose-*.yml、.env）
#   2) cd /opt/aies && sudo bash deploy.sh
# 说明：脚本只做系统初始化与启动校验，不改代码、不动数据卷。
#       云控制台的防火墙需手工只放行 22/80/443（脚本内不动 ufw，避免把自己挡在外面）。
# =====================================================================
set -euo pipefail

APP_DIR="${APP_DIR:-/opt/aies}"
SWAP_SIZE="${SWAP_SIZE:-2G}"
COMPOSE=(-f compose-dev.yml -f compose-prod.yml)

log()  { printf '\n\033[1;32m==> %s\033[0m\n' "$*"; }
warn() { printf '\033[1;33m[注意] %s\033[0m\n' "$*"; }
die()  { printf '\033[1;31m[失败] %s\033[0m\n' "$*" >&2; exit 1; }

# ---------------------------------------------------------------- 前置检查
[ "$(id -u)" -eq 0 ] || die "请用 root 执行：sudo bash deploy.sh"
cd "$APP_DIR" 2>/dev/null || die "目录不存在：$APP_DIR（请先把工程上传到该目录）"

# ---------------------------------------------------------------- Docker
if ! command -v docker >/dev/null 2>&1; then
  log "安装 Docker Engine"
  curl -fsSL https://get.docker.com | sh
fi
docker compose version >/dev/null 2>&1 || die "缺少 docker compose 插件"
COMPOSE_VER="$(docker compose version --short 2>/dev/null || echo 0)"
log "Docker Compose 版本：$COMPOSE_VER"
# !reset / !override 需要 2.24+
awk -v v="$COMPOSE_VER" 'BEGIN{split(v,a,"."); if (a[1]<2 || (a[1]==2 && a[2]<24)) exit 1}' \
  || die "Compose 版本过低（需 >= 2.24，才能解析 compose-prod.yml 的 !reset/!override）"

# ---------------------------------------------------------------- 内核参数（ES 必需）
if ! grep -q '^vm.max_map_count' /etc/sysctl.conf; then
  echo 'vm.max_map_count=262144' >> /etc/sysctl.conf
fi
sysctl -w vm.max_map_count=262144 >/dev/null
log "vm.max_map_count=$(sysctl -n vm.max_map_count)"

# ---------------------------------------------------------------- swap（4G 机器兜 OOM）
if ! swapon --show | grep -q .; then
  log "创建 ${SWAP_SIZE} swap"
  fallocate -l "$SWAP_SIZE" /swapfile
  chmod 600 /swapfile
  mkswap /swapfile >/dev/null
  swapon /swapfile
  grep -q '^/swapfile' /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
  # 降低 swap 倾向，优先用内存
  sysctl -w vm.swappiness=10 >/dev/null
else
  warn "已存在 swap，跳过"
fi

# ---------------------------------------------------------------- 时区
timedatectl set-timezone Asia/Shanghai 2>/dev/null || warn "时区设置失败，请手工检查"

# ---------------------------------------------------------------- 产物与配置校验
[ -f .env ] || die "缺少 .env（cp .env.prod.example .env 后填写）"
[ -f backend/target/aies-server-1.0.0.jar ] || die "缺少 backend/target/aies-server-1.0.0.jar（本地 mvn package 后上传）"
[ -d frontend/dist ] || die "缺少 frontend/dist（本地 npm run build 后上传）"
[ -f docker/nginx/nginx.conf ] || die "缺少 docker/nginx/nginx.conf"

log "校验 compose 合并结果"
docker compose "${COMPOSE[@]}" config >/dev/null || die "compose 合并失败，请检查 .env 与 compose-prod.yml"

# ---------------------------------------------------------------- 启动
log "拉取镜像（5M 带宽首次较慢，可中断后重跑本脚本）"
docker compose "${COMPOSE[@]}" pull --ignore-buildable

log "启动服务"
docker compose "${COMPOSE[@]}" up -d

# ---------------------------------------------------------------- 健康等待
log "等待 /api/health（最多 10 分钟；含 Flyway 迁移与 ES 首轮重建）"
for i in $(seq 1 60); do
  if curl -fsS http://127.0.0.1/api/health >/dev/null 2>&1; then
    log "服务已就绪"
    break
  fi
  sleep 10
  [ "$i" -eq 60 ] && die "健康检查超时，请执行：docker compose ${COMPOSE[*]} logs -f app"
done

# ---------------------------------------------------------------- 结果输出
docker compose "${COMPOSE[@]}" ps
log "下一步："
cat <<'EOF'
  1) 云控制台防火墙只放行 22 / 80 / 443 / 9000（MinIO 签名 URL 需要）
  2) 浏览器访问 http://公网IP ，用 admin / teacher / student 登录
  3) 管理端「AI 配置」填 Provider=DeepSeek、Base URL=https://api.deepseek.com、Model=deepseek-chat、API Key
  4) 冒烟：上传作业 → 解析状态流转 → AI 评价 → 双端 WebSocket 消息 → 下载报告
EOF
