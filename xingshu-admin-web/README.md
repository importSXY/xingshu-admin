# xingshu-admin-web

星枢 MCP 管理平台前端。Vite 5 + Vue 3.4 + TypeScript + Element Plus + Pinia + Vue Router 4 + ECharts + Monaco Editor。

<p>
  <img alt="Vue" src="https://img.shields.io/badge/Vue-3.4-4FC08D?logo=vuedotjs&logoColor=white">
  <img alt="Vite" src="https://img.shields.io/badge/Vite-5.4-646CFF?logo=vite&logoColor=white">
  <img alt="TypeScript" src="https://img.shields.io/badge/TypeScript-5.6-3178C6?logo=typescript&logoColor=white">
  <img alt="Element Plus" src="https://img.shields.io/badge/Element%20Plus-2.x-409EFF">
</p>

---

## 目录

- [启动与构建](#启动与构建)
- [页面地图](#页面地图)
- [布局结构](#布局结构)
- [目录结构](#目录结构)
- [数据层](#数据层)
- [设计规范](#设计规范)
- [权限控制](#权限控制)
- [关键组件](#关键组件)
- [联调说明](#联调说明)
- [部署](#部署)

---

## 启动与构建

```bash
pnpm install
pnpm dev         # http://localhost:5173，/api 反代到 http://localhost:8081
```

构建：

```bash
pnpm build       # vue-tsc 类型检查 + vite build
pnpm build:only  # 跳过类型检查快速构建
pnpm preview     # 本地预览构建产物
```

**版本要求**：Node ≥ 18（推荐 20/22 LTS）、pnpm 9。项目 `pnpm-lock.yaml` 为 `lockfileVersion: 9.0`，对应 pnpm 9。

---

## 页面地图

```mermaid
flowchart TB
    LOGIN["/login<br/>本地账号登录"]
    SSO["/sso/callback<br/>SSO 回调"]
    LAYOUT["AppLayout<br/>侧栏 + 顶栏"]

    subgraph watch["观测"]
        DASH["/monitor<br/>仪表盘"]
        SM["/monitor/service/:name<br/>服务指标"]
    end

    subgraph config["配置"]
        SL["/service<br/>服务列表"]
        SE["/service/create<br/>/service/:name/edit<br/>服务编辑"]
        SD["/service/:name<br/>服务详情"]
        TL["/tool<br/>工具列表"]
        TE["/service/:name/tool/:tool<br/>工具编辑器"]
        YI["/yapi<br/>接口导入"]
    end

    subgraph tool["工具"]
        DBG["/debug<br/>在线调试"]
    end

    subgraph admin["系统"]
        USR["/system/user<br/>用户管理"]
        INST["/system/instance<br/>网关实例"]
        AUD["/system/audit<br/>审计日志"]
    end

    LOGIN --> LAYOUT
    SSO --> LAYOUT
    LAYOUT --> DASH & SL & TL & YI & DBG & USR & INST & AUD
    SL --> SE & SD
    SD --> TE
    DASH --> SM

    style watch fill:#f0fdf4
    style config fill:#eff6ff
    style admin fill:#fef3c7
```

| 路由 | 页面 | 角色限制 |
|---|---|---|
| `/login` | 登录 | 公开 |
| `/sso/callback` | SSO 回调 | 公开 |
| `/monitor` | 仪表盘（默认首页） | 登录 |
| `/monitor/service/:name` | 服务指标 | 登录 |
| `/service` | 服务列表 | 登录 |
| `/service/create` | 创建服务 | developer |
| `/service/:name/edit` | 编辑服务 | developer |
| `/service/:name` | 服务详情 | 登录 |
| `/tool` | 工具列表 | 登录 |
| `/service/:name/tool/create` | 创建工具 | developer |
| `/service/:name/tool/:tool` | 工具编辑器 | developer |
| `/yapi` | 接口导入 | developer |
| `/debug` | 在线调试 | developer |
| `/system/user` | 用户管理 | admin |
| `/system/instance` | 网关实例 | admin |
| `/system/audit` | 审计日志 | admin |

未匹配路由统一重定向到 `/monitor`。

---

## 布局结构

三区式后台布局，侧栏按功能域分组：

```
┌──────────────────────────────────────────────────────────────────────┐
│ 星枢 · MCP Console            [TEST]              admin ▾  [退出]     │
├────────────┬─────────────────────────────────────────────────────────┤
│            │  ┌─ 页面标题 ─────────────────────── [主操作按钮] ─┐    │
│  ▸ 仪表盘  │  │                                                  │    │
│            │  ├──────────────────────────────────────────────────┤    │
│ ▾ 服务     │  │  ┌────────┐ ┌────────┐ ┌────────┐ ┌────────┐     │    │
│   服务管理 │  │  │ 调用量 │ │ 成功率 │ │ 平均耗时│ │ 工具数 │     │    │
│   工具     │  │  └────────┘ └────────┘ └────────┘ └────────┘     │    │
│   接口导入 │  │                                                  │    │
│            │  │  ┌─ 趋势图 (ECharts) ─────────────────────────┐  │    │
│ ▾ 运维     │  │  │                                            │  │    │
│   在线调试 │  │  └────────────────────────────────────────────┘  │    │
│            │  │                                                  │    │
│ ▾ 系统     │  │  ┌─ 数据表（表头钉住，行多内部滚动）──────────┐  │    │
│   用户管理 │  │  │                                            │  │    │
│   网关实例 │  │  └────────────────────────────────────────────┘  │    │
│   审计日志 │  └──────────────────────────────────────────────────┘    │
└────────────┴─────────────────────────────────────────────────────────┘
```

顶栏右侧的环境徽章（`TEST` / `PROD`）取自后端 `/api/v1/auth/config` 的 `envTag`，取不到时默认 `TEST`。

---

## 目录结构

```
src/
├── api/          统一响应解包 + 按模块封装的接口（auth/debug/monitor/service/system/tool/yapi）
├── components/   SchemaTableEditor / TemplateEditor / JsonPreview / DiffViewer /
│                 StatusBadge / MetricCard / PageHeader / EmptyState /
│                 MonacoEditor / ChangePasswordDialog
├── composables/  operation.ts（操作反馈）、tableHeight.ts（表格高度自适应）
├── directives/   permission.ts（v-perm 指令）
├── layout/       AppLayout.vue（侧栏 + 顶栏 + 内容区）
├── router/       路由表 + 守卫（认证模式感知、角色双控）
├── stores/       auth（用户/角色/token/config）+ app（实例缓存/侧栏状态）
├── styles/       tokens.css（设计 token）、element.scss（EP 变量映射）、global.scss
├── types/        全局类型定义
├── utils/        template-lint.ts（模版预检）、format / chart / monaco / sso
└── views/        login / service / tool / yapi / debug / monitor / system
```

---

## 数据层

```mermaid
flowchart LR
    V["View 组件"] -->|"调用"| A["api/*.ts"]
    A -->|"axios 实例"| H["api/http.ts"]
    H -->|"解包 Result"| H
    H -->|"401"| R["跳登录 / 刷新"]
    H -->|"code != 0"| M["ElMessage 提示"]
    H -->|"成功"| L["返回 data"]
    A --> S["Pinia store"]
    S --> V
```

- **统一解包**：后端所有接口返回 `{code, message, data}`，`api/http.ts` 在拦截器里统一处理，业务代码只拿 `data`。
- **错误集中处理**：`code != 0` 弹出可展示文案；`401` 触发重新登录。
- **状态归属**：跨页面共享的状态（登录用户、角色、实例缓存、侧栏折叠）放 Pinia，页面私有状态留在组件内。

---

## 设计规范

全部视觉 token 收敛在 `src/styles/tokens.css`（oklch 色板，`:root` 亮色 + `html.dark` 预留暗色）。

```css
/* 示例：语义化命名，组件只引用 token，不写死颜色 */
:root {
  --color-bg-base: oklch(99% 0.002 250);
  --color-text-primary: oklch(25% 0.01 250);
  --color-border-subtle: oklch(92% 0.004 250);
}
```

**约定**

| 规则 | 说明 |
|---|---|
| 不改组件源码 | Element Plus 只通过 `element.scss` 做 `--el-*` 变量映射 |
| 颜色走 token | 组件内禁止出现十六进制色值 |
| 间距走 token | 统一 4px 基准栅格 |
| 暗色兼容 | 新代码避免硬编码亮色假设 |

**字体**：Geist / Geist Mono 为可选资源（SIL OFL），下载自 https://vercel.com/font 后放入 `src/assets/fonts/`，并取消 `src/styles/global.scss` 中 `@font-face` 的注释。

---

## 权限控制

路由 `meta.roles` 与 `v-perm` 指令双重校验，后端再独立做一次接口级鉴权——前端控制只影响体验，不作为安全边界。

```mermaid
flowchart TD
    A["导航到目标路由"] --> B{"meta.public?"}
    B -->|是| Z["放行"]
    B -->|否| C["确保 auth.config 已加载"]
    C --> D{"mode === 'none'?"}
    D -->|是| G["放行"]
    D -->|否| E{"有 token?"}
    E -->|否| F["按模式跳登录页 / SSO<br/>记录回跳目标"]
    E -->|是| H{"用户信息已恢复?"}
    H -->|否| I["拉取 /auth/me"]
    H -->|是| J{"meta.roles 满足?"}
    I --> J
    J -->|否| K["提示无权限 → 回仪表盘"]
    J -->|是| Z
```

按钮级权限：

```vue
<el-button v-perm="['admin']" @click="onDelete">删除</el-button>
```

---

## 关键组件

| 组件 | 用途 |
|---|---|
| `SchemaTableEditor` | 用表格编辑 JSON Schema 属性，避免手写 JSON |
| `TemplateEditor` | Monaco 编辑器 + 模版语法高亮与预检 |
| `JsonPreview` | 只读格式化展示，支持折叠 |
| `DiffViewer` | 发布前展示变更差异 |
| `StatusBadge` | 统一状态色（在线/离线、草稿/已发布） |
| `MetricCard` | 指标卡片（数值 + 环比 + 趋势火花线） |
| `PageHeader` | 页面标题 + 面包屑 + 操作区 |
| `EmptyState` | 空态引导（区分「无数据」与「未配置」） |

---

## 联调说明

- 后端 `admin-service` 默认启动在 `http://localhost:8081`，代理已在 `vite.config.ts` 配置。
- 修改后端地址：`VITE_PROXY_TARGET`，例如

  ```bash
  VITE_PROXY_TARGET=http://localhost:18085 pnpm dev
  ```

- 环境变量（复制 `.env.example` 为 `.env.local`）：

  | 变量 | 默认 | 说明 |
  |---|---|---|
  | `VITE_API_BASE` | `/api/v1` | 开发走代理，生产走 Nginx 同源反代 |
  | `VITE_BASE` | `/` | 部署在子目录时设置，如 `/mcp-admin/` |
  | `VITE_PROXY_TARGET` | `http://localhost:8081` | 开发代理目标 |

- **SSO 模式**：无 token 时自动跳 `{ssoUrl}/oauth2.0/authorize`，回调路径 `/sso/callback`。
- **本地绕过登录**（仅调试用）：

  ```js
  sessionStorage.setItem('mcp_admin_token', 'dev-token')
  ```

  仅在 `AUTH_MODE=none` 或后端放行时有效，`local` 模式下会被 401 拦截。

---

## 部署

构建产物为纯静态文件，与后端同源部署即可避免跨域：

```nginx
server {
    listen 80;
    server_name mcp-admin.example.com;

    root /opt/mcp-admin/dist;
    index index.html;

    # history 路由回退
    location / {
        try_files $uri $uri/ /index.html;
    }

    # API 同源反代
    location /api/ {
        proxy_pass http://127.0.0.1:8081;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
    }
}
```

部署在子目录时，构建前设置 `VITE_BASE=/mcp-admin/`，并同步调整 Nginx 的 `location`。

---

## 许可证

[Apache License 2.0](../LICENSE)
