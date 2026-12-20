// Only the intercepted Playwright test page mounts this slot provider.
import { createApp, h } from 'vue'
import { createPinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import AppLayout from '../../src/layouts/AppLayout.vue'
import { useUserStore } from '../../src/stores/user.js'
import { shellMeta } from '../../src/constants/shell.js'
import '../../src/style.css'

const router = createRouter({
  history: createMemoryHistory(),
  routes: [{ path: '/space/my', name: 'my-space', meta: shellMeta['my-space'], component: { render: () => null } },
    { path: '/:pathMatch(.*)*', component: { render: () => null } }]
})
const app = createApp({
  render: () => h(AppLayout, null, {
    default: () => h('h1', '我的空间'),
    'lingye-task': ({ label, accessibleLabel }) =>
      h('button', { type: 'button', 'aria-label': accessibleLabel }, label)
  })
})
app.use(createPinia())
useUserStore().currentUser = { id: '51', userName: '示例用户', userRole: 'user' }
await router.push('/space/my')
app.use(router)
app.mount('#app')
