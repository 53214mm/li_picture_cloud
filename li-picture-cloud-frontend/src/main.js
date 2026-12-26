import { createApp } from 'vue'
import { createPinia } from 'pinia'
import router from './router'
import App from './App.vue'
import { startDesktop } from '@/integrations/desktop'
import './style.css'

const app = createApp(App)
app.use(createPinia())
app.use(router)
startDesktop({ router })
app.mount('#app')
