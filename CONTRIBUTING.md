# 贡献指南（xingshu-admin）

星枢管理平台：`xingshu-admin-service`（Spring Boot 3.x）+ `xingshu-admin-web`（Vue 3 + TS），
负责服务注册、工具管理、清单发布、监控与调用观测。

## 本地开发

```bash
# 后端（需要 MySQL 8）
cd xingshu-admin-service
mvn test
mvn spring-boot:run        # 默认 dev profile

# 前端
cd xingshu-admin-web
pnpm install
pnpm run dev
```

一键栈：

```bash
cp .env.compose.example .env
docker compose up -d
```

> Compose 默认 `dev` profile。生产部署请替换全部 `dev-only` 值后设置 `SPRING_PROFILES_ACTIVE=prod`，
> 否则 `SecurityStartupGuard` 会拒绝启动（见 `SECURITY.md`）。

## 提交前自检

- [ ] `mvn test` 通过（`xingshu-admin-service`）
- [ ] `pnpm run build` 通过（`xingshu-admin-web`）
- [ ] 新增/修改的公共类与方法有 Javadoc
- [ ] 未提交真实凭据、内网地址、`.env`
- [ ] 新增配置项同时更新 `application.yml`、`application-dev.yml`、`application-prod.yml`、`.env.example` 与 `SECURITY.md`
- [ ] 涉及权限/数据边界的改动附带测试

## 代码约定

- 配置项统一使用环境变量占位符；**基础配置不提供密钥默认值**，dev 弱值只允许出现在 `application-dev.yml`。
- 错误码统一走 `ErrorCode`，不要直接抛裸 `RuntimeException`。
- 鉴权失败响应统一走 `AuthResponses`，不要在各过滤器里各写一份 JSON。
- 日志禁止打印令牌、密码、完整凭证；使用 `SensitiveDataMasker`。
- 数据库变更必须提供可回滚脚本，并在 `sql/` 下登记。
- 前端接口调用统一走 `api/http` 封装，不要在组件里直接 `fetch`。

## 分支与 PR

- 从 `main` 切出 `feat/xxx`、`fix/xxx`，一个 PR 只做一件事。
- PR 描述包含：变更动机、影响面、验证方式、回滚方案。
- 破坏性变更（配置键、接口契约、表结构）显式标注 `BREAKING CHANGE`。
- 提交信息建议使用 Conventional Commits（`feat:` / `fix:` / `docs:` / `refactor:` / `test:` / `chore:`）。

## 安全问题

请勿公开提交安全 Issue，流程见 `SECURITY.md`。
