import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'

import 'element-plus/dist/index.css'
import '@/styles/tokens.css'
import '@/styles/element.scss'
import '@/styles/global.scss'
import '@/styles/console.scss'

import App from './App.vue'
import { router } from './router'
import { setupDirectives } from './directives/permission'
import { setupTip } from './directives/tip'
import { setupMonaco, defineConsoleTheme } from './utils/monaco'
import { initTheme } from './composables/theme'

// 主题在挂载前生效：登录页与主框架共用同一套规则（index.html 已先打类，这里对齐内存状态）
initTheme()

const app = createApp(App)

app.use(createPinia())
app.use(router)
app.use(ElementPlus, { locale: zhCn })
setupDirectives(app)
setupTip(app)

setupMonaco()
defineConsoleTheme()

app.mount('#app')
