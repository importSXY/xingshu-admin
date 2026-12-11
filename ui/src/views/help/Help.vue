<script setup lang="ts">
/**
 * 操作手册（帮助区）
 *  - 按「我要做什么」组织，不按菜单组织：新人带任务来，不研究导航
 *  - 左目录 sticky + 滚动高亮；支持 /help#tool 直达章节，供页内引导与外部文档引用
 *  - 文案只引用平台真实存在的按钮与字段，避免手册与实现漂移
 */
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'

const route = useRoute()

const chapters = [
  { id: 'quickstart', title: '5 分钟跑通' },
  { id: 'service', title: '新建服务' },
  { id: 'tool', title: '配置工具' },
  { id: 'import', title: '批量导入接口' },
  { id: 'release', title: '发布与上线' },
  { id: 'access', title: '客户端接入与密钥' },
  { id: 'debug', title: '在线调试' },
  { id: 'observe', title: '观测与排障' },
  { id: 'roles', title: '角色与权限' }
]

const activeId = ref(chapters[0].id)
let observer: IntersectionObserver | null = null

function go(id: string) {
  const el = document.getElementById(id)
  if (!el) return
  el.scrollIntoView({ behavior: 'smooth', block: 'start' })
  activeId.value = id
  history.replaceState(null, '', `#${id}`)
}

onMounted(() => {
  const root = document.querySelector('.content') as HTMLElement | null
  observer = new IntersectionObserver(
    (entries) => {
      const hit = entries
        .filter((e) => e.isIntersecting)
        .sort((a, b) => a.boundingClientRect.top - b.boundingClientRect.top)[0]
      if (hit) activeId.value = hit.target.id
    },
    { root, rootMargin: '0px 0px -75% 0px', threshold: 0 }
  )
  chapters.forEach((c) => {
    const el = document.getElementById(c.id)
    if (el) observer?.observe(el)
  })

  const hash = route.hash.replace('#', '')
  if (hash && chapters.some((c) => c.id === hash)) {
    document.getElementById(hash)?.scrollIntoView({ block: 'start' })
    activeId.value = hash
  }
})

onBeforeUnmount(() => observer?.disconnect())
</script>

<template>
  <div class="console help-page">
    <!-- 手册是参考资料，头部不放业务动作按钮：新建/调试的入口在各章节步骤里，
         放这里会让页面看起来像「可以直接操作的工作台」，也与手册的中立定位冲突 -->
    <div class="head">
      <div>
        <h1>操作手册</h1>
        <div class="sub">把一个 HTTP 服务变成 Agent 可调用的 MCP 服务，按顺序走一遍即可</div>
      </div>
    </div>

    <div class="help-body">
      <aside class="card toc">
        <p class="toc-t">目录</p>
        <a
          v-for="c in chapters"
          :key="c.id"
          :href="`#${c.id}`"
          :class="{ on: activeId === c.id }"
          @click.prevent="go(c.id)"
        >{{ c.title }}</a>
      </aside>

      <div class="doc">
        <section id="quickstart" class="card">
          <div class="ch pad"><h2>5 分钟跑通</h2><span class="hint">缺一项前置，后面都会卡住</span></div>
          <div class="body">
            <p class="lead">前置检查</p>
            <ul class="check">
              <li><b>网关实例已登记</b>：系统 → 网关实例（仅 Admin）。接入地址由实例 baseUrl 拼出，未登记时服务列表会提示「未登记启用的网关实例，客户端无可用地址」。</li>
              <li><b>实例在线</b>：侧栏左下「网关健康」不是「暂无实例」，或仪表盘「实例在线」为 N / N。</li>
              <li><b>有可用的 API Key</b>：网关开启鉴权时，需 Admin 在「租户与密钥」签发并授权到对应分组。</li>
            </ul>

            <p class="lead">六步走完</p>
            <ol class="steps">
              <li><span class="dot">1</span><div><b>新建服务</b><p>服务管理 → <router-link to="/service/create">新建服务</router-link>：基本信息 → 端点绑定 → 确认提交。服务名创建后不可改，会成为工具运行名前缀。</p></div></li>
              <li><span class="dot">2</span><div><b>绑定后端端点</b><p>选 <code>REF · Nacos 命名服务</code>，搜已有服务；没有就直接输入新名，提交时自动创建并注册实例（持久实例，不依赖心跳）。</p></div></li>
              <li><span class="dot">3</span><div><b>加一个工具</b><p>服务详情 → 创建工具。最少填「工具名」「做什么」「URL 模版」，先 <code>保存草稿</code> 再 <code>发布</code>。</p></div></li>
              <li><span class="dot">4</span><div><b>发布并上线</b><p><code>发布新版本</code> 写入 Nacos，<code>上线服务</code> 才让 Agent 可见。只做前者客户端看不到任何工具。</p></div></li>
              <li><span class="dot">5</span><div><b>签发密钥</b><p><router-link to="/system/tenant">租户与密钥</router-link> → 签发密钥。授权分组要覆盖服务的网关分组，否则调用 401。明文只展示一次。</p></div></li>
              <li><span class="dot">6</span><div><b>接入或先自测</b><p>服务列表「客户端接入」可 <code>复制配置</code>；也可先去 <router-link to="/debug">在线调试</router-link> 跑一次 <code>tools/call</code> 确认链路。</p></div></li>
            </ol>
          </div>
        </section>

        <section id="service" class="card">
          <div class="ch pad"><h2>新建服务</h2><span class="hint">基本信息 → 端点绑定 → 确认提交</span></div>
          <div class="body">
            <div class="tw">
              <table class="tb">
                <thead><tr><th>字段</th><th>填什么</th><th>注意</th></tr></thead>
                <tbody>
                  <tr><td>服务名称</td><td>如 <code>order-mcp</code></td><td>仅字母/数字/下划线/中划线；<b>创建后不可改</b></td></tr>
                  <tr><td>描述</td><td>一句话用途</td><td>必填，同步进 Nacos 服务声明</td></tr>
                  <tr><td>协议类型</td><td><code>Streamable</code> / <code>SSE</code></td><td>对外协议；Stdio 为本地进程模式，本网关不适用</td></tr>
                  <tr><td>版本号</td><td><code>1.0.0</code></td><td>只填数字与点，Nacos 自动加 v</td></tr>
                  <tr><td>网关分组</td><td>留空 / <code>default</code> / 自定义</td><td>决定客户端端点，见下表</td></tr>
                  <tr><td>负责人 / 业务说明 / 标签</td><td>选填</td><td>用于列表检索</td></tr>
                </tbody>
              </table>
            </div>

            <p class="lead">分组决定客户端端点</p>
            <div class="kv"><span>留空 / default</span><b>/mcp</b></div>
            <div class="kv"><span>finance</span><b>/mcp/finance</b></div>
            <div class="note-box">分组名同时是 Agent 侧虚拟 Server 名与 API Key 的授权单位。改分组等于换接入地址，调用方需重配 Key。</div>

            <p class="lead">端点绑定</p>
            <div class="tw">
              <table class="tb">
                <thead><tr><th>字段</th><th>说明</th></tr></thead>
                <tbody>
                  <tr><td>传输协议</td><td>后端服务的 <code>http</code> / <code>https</code>；本网关固定按 HTTP→MCP 转换，无独立开关</td></tr>
                  <tr><td>绑定方式</td><td><code>REF</code> 生产用 / <code>DIRECT</code> 仅调试</td></tr>
                  <tr><td>命名服务</td><td>可搜索，也可直接输入新名；新名提交时自动创建并注册实例</td></tr>
                  <tr><td>namespace / group</td><td>默认 <code>public</code> / <code>DEFAULT_GROUP</code></td></tr>
                  <tr><td>后端实例</td><td>IP + 端口 + 权重；新建命名服务至少一个实例</td></tr>
                  <tr><td>导出路径</td><td>仅编辑存量 MCP 代理服务时出现；HTTP 转 MCP 留空</td></tr>
                </tbody>
              </table>
            </div>
            <div class="alert"><span class="d"></span><b>DIRECT 只用于调试</b><em>不进生产流量，正式接入请用 REF</em></div>
          </div>
        </section>

        <section id="tool" class="card">
          <div class="ch pad"><h2>配置工具</h2><span class="hint">一个工具 = 一个后端接口的 MCP 包装</span></div>
          <div class="body">
            <div class="tw">
              <table class="tb">
                <thead><tr><th>区块</th><th>填什么</th></tr></thead>
                <tbody>
                  <tr><td>基本信息</td><td>工具名（必填）、做什么（必填，≤100 字）、何时用、返回什么、注意事项</td></tr>
                  <tr><td>入参 Schema</td><td>参数名/类型/必填/描述/示例，生成对外 <code>inputSchema</code></td></tr>
                  <tr><td>请求构造</td><td>Method、URL 模版、Headers、Body 模式与模版</td></tr>
                  <tr><td>参数位置</td><td>query / path / header / cookie / body</td></tr>
                  <tr><td>响应改写</td><td>透传 / body 替换 / 前置+后置拼接</td></tr>
                </tbody>
              </table>
            </div>

            <p class="lead">命名与模版</p>
            <ul class="check">
              <li>工具名仅字母/数字/下划线/中划线，<b>不能含 <code>_tools_</code></b>；对外运行名自动为 <code>{服务名}_tools_{工具名}</code>。</li>
              <li>Body 模式五选一：无 / JSON 透传 / Form / Query 透传 / 自定义，互斥。</li>
            </ul>
            <pre class="code" v-pre>URL      /order/{{ .args.orderId }}
Header   X-Tenant: {{ .extendedData.tenantId }}
Body     {"orderId": "{{ .args.orderId }}"}

允许三种引用：{{ .args.x }} / {{ .extendedData }} / {{ ${dataId/group}.key }}
</pre>
            <div class="note-box">引用未在 Schema 定义的参数、或双花括号未闭合会判为错误并定位到对应区块；仅存在警告时可「仍然保存」。</div>
            <div class="alert"><span class="d"></span><b>保存草稿 ≠ 对外生效</b><em>草稿只落配置，点「发布」后才等待网关生效</em></div>
          </div>
        </section>

        <section id="import" class="card">
          <div class="ch pad"><h2>批量导入接口</h2><span class="hint">有 OpenAPI / YApi 文档时别手工建工具</span></div>
          <div class="body">
            <p class="txt">先在「接口导入」维护来源：YApi 项目，或 Swagger 2.0 / OpenAPI 3.x 的 JSON、YAML（Knife4j、springdoc、Apifox 均可）。OpenAPI 来源可填目标服务地址与鉴权头，添加前先 <code>测试连接</code>。</p>
            <div class="kv"><span>1 选择来源</span><b class="v">点击来源行开始导入</b></div>
            <div class="kv"><span>2 勾选接口</span><b class="v">按分组筛选，支持全选与路径过滤</b></div>
            <div class="kv"><span>3 草稿预览</span><b class="v">工具名与描述可行内改</b></div>
            <div class="kv"><span>4 发布</span><b class="v">选目标服务 + 冲突策略，点 <code>发布到服务</code></b></div>
            <div class="note-box">
              冲突策略：<code>跳过同名工具</code>（默认，只写新增）/ <code>覆盖同名工具</code>（替换，手工调整会丢失）。<br />
              导入<b>只写目标服务的工具，不新建服务</b>；发布后立即出现在工具清单，无需再发布服务版本，但服务本身仍需「已上线」。
            </div>
          </div>
        </section>

        <section id="release" class="card">
          <div class="ch pad"><h2>发布与上线</h2><span class="hint">最容易搞混的一对动作</span></div>
          <div class="body">
            <div class="tw">
              <table class="tb">
                <thead><tr><th>动作</th><th>做了什么</th><th>何时用</th></tr></thead>
                <tbody>
                  <tr><td><code>发布新版本</code></td><td>把配置写成 Nacos 新版本（需填版本号）</td><td>改了服务信息或工具</td></tr>
                  <tr><td><code>上线服务</code></td><td>让 Agent 在对应端点看见服务与工具</td><td>首次接入、维护后恢复</td></tr>
                  <tr><td><code>下线服务</code></td><td>Agent 不再可见，进行中的调用不受影响</td><td>临时停用、回退</td></tr>
                </tbody>
              </table>
            </div>
            <p class="txt">发布 / 上线 / 工具发布后会自动轮询各在线实例（最多 15 次）。超时提示「等待生效超时」时去「网关实例」看最近错误，通常是实例不可达或版本未同步。</p>
            <div class="alert"><span class="d"></span><b>服务未上线时网关没有接入端点</b><em>客户端调 /mcp 拿不到任何工具，不是配置丢失</em></div>
          </div>
        </section>

        <section id="access" class="card">
          <div class="ch pad"><h2>客户端接入与密钥</h2><span class="hint">地址、鉴权、分组三件事</span></div>
          <div class="body">
            <pre class="code" v-pre>{
  "mcpServers": {
    "xingshu": {
      "type": "streamable-http",
      "url": "http://gateway:8080/mcp/finance",
      "headers": { "Authorization": "Bearer $API_KEY" }
    }
  }
}
</pre>
            <div class="note-box"><code>/mcp/finance</code> 由服务的网关分组决定；<code>Authorization</code> 填签发的 API Key（前缀 <code>xs_live_</code>），与登录 JWT 不同；网关未开鉴权时可不填。</div>
            <p class="lead">签发密钥（仅 Admin）</p>
            <div class="kv"><span>租户 / 名称</span><b class="v">识别调用方，如 fin-report-job</b></div>
            <div class="kv"><span>每分钟额度 rpm</span><b class="v">单 Key 限流，分组级额度由同组 Key 共享</b></div>
            <div class="kv"><span>有效期（天）</span><b class="v">留空为长期有效</b></div>
            <div class="kv"><span>授权分组</span><b class="v">覆盖式授权，空 = 全部拒绝</b></div>
            <ul class="check">
              <li><b>明文只出现一次</b>：关闭弹窗后只剩前缀，服务端只存 SHA-256 指纹。</li>
              <li><b>轮换有 24 小时宽限</b>：旧 Key 进入「轮换宽限期」后失效。</li>
              <li><b>吊销立即生效</b>：已吊销与不存在的 Key 统一 401，避免被枚举。</li>
            </ul>
          </div>
        </section>

        <section id="debug" class="card">
          <div class="ch pad"><h2>在线调试</h2><span class="hint">走网关全链路，结果自动入审计</span></div>
          <div class="body">
            <ol class="steps">
              <li><span class="dot">1</span><div><b>选实例</b><p>顶部选择网关实例，停用实例置灰。</p></div></li>
              <li><span class="dot">2</span><div><b>选工具</b><p>左侧按服务分组折叠，可过滤工具名与描述。</p></div></li>
              <li><span class="dot">3</span><div><b>填参数</b><p>按 inputSchema 生成控件；object / array 用 JSON 文本框，非法时提示「参数 X 的 JSON 不合法」。</p></div></li>
              <li><span class="dot">4</span><div><b>运行</b><p>点 <code>运行</code> 或 <code>Ctrl / ⌘ + Enter</code>；无入参工具可直接跑。</p></div></li>
            </ol>
            <p class="lead">结果区</p>
            <ul class="check">
              <li><code>结果</code> 为解析后的内容块，<code>原始报文</code> 为完整 JSON-RPC 2.0 响应，格式问题看后者。</li>
              <li><code>isError</code> 为 true 表示工具返回业务错误，而非网关错误。</li>
              <li>要给调用方示例时点 <code>生成 curl</code>，复制完整 <code>tools/call</code> 报文。</li>
            </ul>
            <div class="note-box">调试记录仅本机保留 20 条，全量落「调用日志」；复现失败按 requestId 去日志找原始记录。</div>
          </div>
        </section>

        <section id="observe" class="card">
          <div class="ch pad"><h2>观测与排障</h2><span class="hint">先看指标定位，再用调试台复现</span></div>
          <div class="body">
            <div class="tw">
              <table class="tb">
                <thead><tr><th>指标</th><th>口径</th></tr></thead>
                <tbody>
                  <tr><td>实例在线</td><td>N / M，全部在线为正常</td></tr>
                  <tr><td>成功率</td><td>近 1h，健康线 99%，低于此计入「需处理」</td></tr>
                  <tr><td>1h 调用量</td><td>含失败次数与失败率</td></tr>
                  <tr><td>峰值耗时</td><td>全工具最慢一条，附最慢工具名</td></tr>
                  <tr><td>服务健康度</td><td>按成功率分桶：健康 / 告警 / 异常</td></tr>
                  <tr><td>最近错误</td><td>按失败数排序，显示最近错误原文</td></tr>
                </tbody>
              </table>
            </div>
            <div class="note-box">调用日志的时间范围（15 分钟 ~ 7 天）同时作用于指标卡、明细与慢调用 Top 5；慢调用在短窗口为空是真实结果。</div>

            <p class="lead">常见问题</p>
            <div class="tw">
              <table class="tb">
                <thead><tr><th>现象</th><th>先查</th></tr></thead>
                <tbody>
                  <tr><td>连上了但工具列表为空</td><td>服务是否「已上线」；工具是否已发布；分组端点是否一致</td></tr>
                  <tr><td>404 / not found</td><td>客户端 URL 的 <code>/mcp/&#123;分组&#125;</code> 是否与服务分组一致；实例 baseUrl 是否登记</td></tr>
                  <tr><td>401</td><td>Key 是否过期/吊销；是否用 <code>Bearer</code>；授权分组是否覆盖服务分组</td></tr>
                  <tr><td>上线后仍无端点</td><td>生效检测是否超时；网关实例页看最近错误</td></tr>
                  <tr><td>调用成功但结果异常</td><td>在线调试跑一次看原始报文；调用日志按 requestId 追链路</td></tr>
                </tbody>
              </table>
            </div>
          </div>
        </section>

        <section id="roles" class="card">
          <div class="ch pad"><h2>角色与权限</h2><span class="hint">菜单按角色过滤，无权页面直接拦截</span></div>
          <div class="body">
            <div class="tw">
              <table class="tb">
                <thead><tr><th>角色</th><th>可见范围</th><th>能做什么</th></tr></thead>
                <tbody>
                  <tr><td><code>admin</code></td><td>全部菜单</td><td>租户与密钥、用户、审计、网关实例；以及全部服务/工具操作</td></tr>
                  <tr><td><code>developer</code></td><td>观测 + 配置 + 在线调试</td><td>新建/编辑服务、工具、导入接口、调试；不能管密钥与用户</td></tr>
                  <tr><td><code>viewer</code></td><td>观测</td><td>只看仪表盘与调用日志</td></tr>
                </tbody>
              </table>
            </div>
            <div class="note-box">需要新角色或无权限提示「如需开通请联系管理员」，说明账号角色未覆盖该菜单，找 Admin 在用户管理里调整。</div>
          </div>
        </section>
      </div>
    </div>
  </div>
</template>

<style scoped>
.help-body {
  display: grid;
  grid-template-columns: 196px minmax(0, 1fr);
  gap: 13px;
  align-items: start;
}

/* 目录：跟随内容区滚动吸顶 */
.toc {
  position: sticky;
  top: 0;
  padding: 8px 0 10px;
}
.toc-t {
  font-size: var(--fs-2xs);
  letter-spacing: 0.1em;
  color: var(--c-dim);
  padding: 4px 14px 8px;
}
.toc a {
  display: block;
  padding: 6px 14px;
  font-size: var(--fs-xs);
  color: var(--c-muted);
  text-decoration: none;
  border-left: 2px solid transparent;
  transition: color 0.15s ease, background 0.15s ease;
}
.toc a:hover {
  background: var(--c-hover);
  color: var(--c-text);
}
.toc a.on {
  color: var(--accent-text);
  background: var(--c-selected);
  border-left-color: var(--accent);
}

.doc {
  display: flex;
  flex-direction: column;
  gap: 13px;
  min-width: 0;
}
.doc section {
  scroll-margin-top: 8px;
}
.body {
  padding: 10px 15px 15px;
}

.lead {
  margin: 14px 0 6px;
  font-size: var(--fs-xs);
  color: var(--c-dim);
  letter-spacing: 0.02em;
}
.lead:first-child {
  margin-top: 2px;
}
.txt {
  margin: 0 0 8px;
  font-size: var(--fs-xs);
  line-height: 1.75;
  color: var(--c-muted);
}

.check {
  margin: 0 0 4px;
  padding-left: 16px;
  font-size: var(--fs-xs);
  line-height: 1.85;
  color: var(--c-muted);
}
.check b {
  color: var(--c-text);
  font-weight: 600;
}

.steps {
  margin: 2px 0 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 11px;
}
.steps li {
  display: grid;
  grid-template-columns: 20px minmax(0, 1fr);
  gap: 9px;
  align-items: start;
}
.steps .dot {
  width: 20px;
  height: 20px;
  border-radius: 50%;
  border: 1px solid var(--c-line);
  background: var(--c-soft);
  color: var(--c-muted);
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  display: grid;
  place-items: center;
  margin-top: 1px;
}
.steps b {
  display: block;
  font-size: var(--fs-sm);
  color: var(--c-text);
  font-weight: 600;
  margin-bottom: 2px;
}
.steps p {
  margin: 0;
  font-size: var(--fs-xs);
  line-height: 1.75;
  color: var(--c-muted);
}

/* 文档内表格：只在本页使用，样式与 console 表格语言一致 */
.tw {
  overflow-x: auto;
}
.tb {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--fs-xs);
}
.tb th {
  text-align: left;
  font-weight: 500;
  color: var(--c-dim);
  padding: 6px 10px;
  border-bottom: 1px solid var(--c-line);
  white-space: nowrap;
}
.tb td {
  padding: 7px 10px;
  border-bottom: 1px solid var(--c-soft);
  color: var(--c-muted);
  line-height: 1.7;
  vertical-align: top;
}
.tb tr:last-child td {
  border-bottom: 0;
}
.tb td:first-child {
  color: var(--c-text);
  white-space: nowrap;
}

.note-box {
  margin: 10px 0 2px;
  padding: 9px 12px;
  border: 1px dashed var(--c-line);
  border-radius: 6px;
  font-size: var(--fs-xs);
  line-height: 1.8;
  color: var(--c-muted);
}
.note-box b {
  color: var(--c-text);
}

/* 说明性 kv 的值用正文字体，只有路径/端口这类才走 mono */
.kv b.v {
  font-family: var(--font-ui);
}

code {
  font-family: var(--font-mono);
  color: var(--accent-text);
}

pre.code {
  margin: 8px 0 2px;
}

@media (max-width: 1280px) {
  .help-body {
    grid-template-columns: minmax(0, 1fr);
  }
  .toc {
    position: static;
    display: flex;
    flex-wrap: wrap;
    gap: 4px;
    padding: 10px;
  }
  .toc-t {
    width: 100%;
  }
  .toc a {
    border-left: 0;
    border-radius: 4px;
    padding: 4px 9px;
  }
}
</style>
