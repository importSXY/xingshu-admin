# syntax=docker/dockerfile:1
#
# 星枢 MCP 管理平台 · 前端镜像（Nginx 托管静态产物 + /api 同源反代）
#
# 需要 BuildKit（Docker 23+ 默认开启；旧版本先 export DOCKER_BUILDKIT=1）
#
# 构建（构建上下文为本目录）：
#   docker build -t xingshu/admin-web:1.0.0 .
#
# 运行（NGINX_BACKEND_UPSTREAM 指向后端服务，默认 admin-service:8081）：
#   docker run -d --name admin-web -p 8080:80 \
#     -e NGINX_BACKEND_UPSTREAM=admin-service:8081 \
#     xingshu/admin-web:1.0.0
#
# 部署在子路径（如 /mcp-admin/）时构建需加：
#   --build-arg VITE_BASE=/mcp-admin/

ARG NODE_IMAGE=node:20-alpine
ARG NGINX_IMAGE=nginx:1.27-alpine

# ---------- 构建阶段 ----------
FROM ${NODE_IMAGE} AS build

# npm / pnpm 统一走国内镜像：容器内直连 registry.npmjs.org 会大量 ETIMEDOUT。
# lockfile 为 v9 且不含 registry 地址，换源不影响 --frozen-lockfile 的校验。
# 海外网络可覆盖：--build-arg NPM_REGISTRY=https://registry.npmjs.org
ARG NPM_REGISTRY=https://registry.npmmirror.com
ENV NPM_CONFIG_REGISTRY=${NPM_REGISTRY} \
    NPM_CONFIG_FETCH_RETRIES=5 \
    NPM_CONFIG_FETCH_TIMEOUT=120000

# 项目 lockfile 为 9.0，对应 pnpm 9
RUN npm i -g pnpm@9.15.9 --no-fund --no-audit

WORKDIR /build

# 先只拷依赖清单，源码变更时 install 层仍可复用
COPY package.json pnpm-lock.yaml pnpm-workspace.yaml .npmrc ./
RUN --mount=type=cache,target=/root/.local/share/pnpm/store \
    pnpm install --frozen-lockfile

COPY . .

# 构建期注入配置；生产默认走同源 /api
ARG VITE_API_BASE=/api/v1
ARG VITE_BASE=/
ENV VITE_API_BASE=${VITE_API_BASE} \
    VITE_BASE=${VITE_BASE}

# build:only 跳过 vue-tsc，类型检查建议在 CI 的 pnpm build 阶段完成
RUN pnpm build:only

# ---------- 运行阶段 ----------
FROM ${NGINX_IMAGE}

ENV TZ=Asia/Shanghai \
    NGINX_BACKEND_UPSTREAM=admin-service:8081

# nginx 官方镜像会在启动时对 /etc/nginx/templates/*.template 做 envsubst
COPY nginx.conf.template /etc/nginx/templates/default.conf.template
COPY --from=build /build/dist /usr/share/nginx/html

EXPOSE 80

HEALTHCHECK --interval=30s --timeout=3s --start-period=10s --retries=3 \
    CMD wget -q -O /dev/null http://127.0.0.1/ || exit 1

# 保留官方镜像的 entrypoint（含模板替换与信号转发）
