import { createApp } from 'vue'
import App from './App.vue'
import { store, openModal, closeModal } from './store'
import { setMode, setPalette, quickToggleDayNight } from './theme/themes'

window.__APP_STORE__ = store
window.__VUE_STORE__ = store
window.openModal = openModal
window.closeModal = closeModal
window.__TOOLBOX_THEMES__ = { setMode, setPalette, quickToggleDayNight }
createApp(App).mount('#app')

// 车机自带键盘会盖住屏幕下半部分：任何输入框一获得焦点，就把它滚到可见区域最上方，
// 保证输密码/输里程时输入框始终露在键盘上面。
document.addEventListener('focusin', (ev) => {
  const el = ev.target
  if (!el || !el.tagName) return
  const tag = el.tagName
  if (tag !== 'INPUT' && tag !== 'TEXTAREA') return
  setTimeout(() => {
    try { el.scrollIntoView({ block: 'start', behavior: 'smooth' }) } catch (e) {}
  }, 280)
})
