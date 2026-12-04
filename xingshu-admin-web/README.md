# mcp-gateway-admin-web

MCP Gateway 管理平台前端。Vite 5 + Vue 3.4 + TypeScript + Element Plus 2.x + Pinia + Vue Router 4 + ECharts 5 + Monaco Editor + axios + sass。

## 启动

```bash
pnpm install
pnpm dev        # http://localhost:5173，/api 反代到 http://localhost:8081（admin-service）
```

构建：

```bash
pnpm build      # vue-tsc 类型检查 + vite build
pnpm build:only # 跳过类型检查快速构建
```

## 联调

- 后端 `admin-service` 启动在 `http://localhost:8081`，代理已在 `vite.config.ts` 配置；修改地址请同步调整。
- 登录走企业 SSO：无 token 时自动跳 `{ssoUrl}/oauth2.0/authorize`，回调路径 `/sso/callback`。
- 本地开发绕过 SSO：在浏览器控制台手动写入 token 即可跳过跳转：
  ```js
  sessionStorage.setItem('mcp_admin_token', 'dev-token')
  ```
- 环境徽章（TEST/PROD）取自 `/api/v1/health` 或 `/api/v1/auth/sso-config` 的 `envTag`，取不到默认 TEST。

## 设计规范

全部 UI token 在 `src/styles/tokens.css`（oklch 色板，`:root` 亮色 + `html.dark` 预留暗色），
Element Plus 只通过 `src/styles/element.scss` 做 `--el-*` 变量映射，不改组件源码。

Geist/Geist Mono 字体文件暂不内置：下载自 https://vercel.com/font（SIL OFL），
放置到 `src/assets/fonts/` 后取消 `src/styles/global.scss` 中的 `@font-face` 注释。

## 目录

```
src/
  api/          统一响应包封装 + 按模块封装的 API
  utils/        template-lint.ts 前端预检 + format/chart/monaco 工具
  views/        login / service / tool / yapi / debug / monitor / system
  components/   SchemaTableEditor / TemplateEditor / JsonPreview / DiffViewer / StatusBadge / EmptyState
  stores/       auth（UserInfo/roles/Token）+ app（实例缓存/侧栏）
```
