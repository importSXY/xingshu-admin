# syntax=docker/dockerfile:1
#
# 星枢 MCP 管理平台 · 后端服务镜像
#
# 需要 BuildKit（Docker 23+ 默认开启；旧版本先 export DOCKER_BUILDKIT=1）
#
# 构建（构建上下文为本目录）：
#   docker build -t xingshu/admin-service:1.0.0 .
#
# 运行：
#   docker run -d --name admin-service -p 8081:8081 \
#     -e MYSQL_HOST=192.168.1.10 -e MYSQL_PASSWORD=secret \
#     -e JWT_SECRET=$(openssl rand -base64 32) \
#     -e NACOS_SERVER_ADDR=http://192.168.1.10:8848 \
#     -e GATEWAY_INTERNAL_TOKEN=change-me \
#     xingshu/admin-service:1.0.0
#
# 提示：首次启动前需先初始化数据库（schema.sql + data.sql），
#       该 SQL 位于仓库的 sql/ 目录，不在本构建上下文中。

ARG MAVEN_IMAGE=maven:3.9-eclipse-temurin-17
ARG JRE_IMAGE=eclipse-temurin:17-jre-jammy

# ---------- 构建阶段 ----------
FROM ${MAVEN_IMAGE} AS build

WORKDIR /build

# 依赖统一走阿里云镜像（docker/maven-settings.xml）。
# 注意必须放在 /root/.m2 之外：下面的 cache mount 会把该目录整个盖住，放里面等于没生效。
COPY docker/maven-settings.xml /root/maven-settings.xml

# 先只拷 pom 预热依赖，让依赖层在源码变更时仍能命中缓存。
# 个别插件依赖偶尔解析失败，此时不中断构建，交给下面的 package 补齐。
COPY pom.xml ./
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q -s /root/maven-settings.xml -DskipTests dependency:go-offline || true

COPY src ./src
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -s /root/maven-settings.xml -DskipTests package \
 && find target -maxdepth 1 -name '*.jar' ! -name '*.original' -exec mv {} /build/app.jar \;

# ---------- 运行阶段 ----------
FROM ${JRE_IMAGE}

ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    SERVER_PORT=8081 \
    JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC -Dfile.encoding=UTF-8"

RUN apt-get update \
 && apt-get install -y --no-install-recommends curl tzdata \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --gid 10001 app \
 && useradd --uid 10001 --gid app --create-home --home-dir /app --shell /usr/sbin/nologin app

WORKDIR /app

COPY --from=build --chown=app:app /build/app.jar /app/app.jar

USER app

EXPOSE 8081

# /api/v1/health 在白名单内，无需登录即可探测
HEALTHCHECK --interval=30s --timeout=5s --start-period=40s --retries=3 \
    CMD curl -fsS "http://127.0.0.1:${SERVER_PORT}/api/v1/health" || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
