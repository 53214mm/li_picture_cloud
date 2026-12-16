(() => {
  const id = 'lp-bridge-panel'
  const existing = document.getElementById(id)
  if (existing) {
    existing.shadowRoot.querySelector('textarea').focus()
    return
  }
  const web = window.chrome.webview
  const host = document.createElement('aside')
  host.id = id
  host.style.cssText = 'position:fixed;right:16px;bottom:16px;z-index:2147483647'
  const root = host.attachShadow({ mode: 'open' })
  root.innerHTML = `
    <style>
      section { width:min(336px,80vw);padding:16px;border:1px solid #cbd3de;border-radius:14px;
        box-shadow:0 8px 32px #18283e26;background:#fff;color:#211e1a;font:14px/1.5 system-ui }
      header { display:flex;justify-content:space-between;align-items:center;font-weight:600 }
      button,textarea,select { font:inherit;box-sizing:border-box;border:1px solid #cbd3de;
        border-radius:7px;background:white;color:inherit;padding:6px 10px }
      select,textarea,pre { display:block;width:100%;margin:6px 0 10px }
      textarea,pre { font:13px/1.45 Consolas,monospace }
      pre { box-sizing:border-box;background:#f2f5fa;padding:10px;white-space:pre-wrap;
        overflow-wrap:anywhere;max-height:clamp(85px,calc(100vh - 325px),355px);overflow:auto;margin-bottom:0 }
      button { cursor:pointer }
      #send { background:#47618c;color:white;border:none;width:100% }
      #close { border:none;font-size:18px }
    </style>
    <section aria-label="桥接调试面板">
      <header>桥接调试面板<button id="close" aria-label="关闭">×</button></header>
      <label>消息类型<select><option>hello</option></select></label>
      <label>参数 JSON<textarea rows="3" spellcheck="false">{}</textarea></label>
      <button id="send">发送</button>
      <pre aria-live="polite">等待发送</pre>
    </section>`
  const get = s => root.querySelector(s)
  const show = text => { get('pre').textContent = text }
  const receive = e => {
    try {
      const message = typeof e.data === 'string' ? JSON.parse(e.data) : e.data
      show(JSON.stringify(message, null, 2))
    } catch { show('无法解析回复') }
  }
  web.addEventListener('message', receive)
  get('#close').onclick = () => {
    web.removeEventListener('message', receive)
    host.remove()
  }
  get('#send').onclick = () => {
    let payload
    try { payload = JSON.parse(get('textarea').value) }
    catch { show('请检查 JSON 格式'); return }
    show('等待回复…')
    web.postMessage({ id: crypto.randomUUID(), type: get('select').value, payload })
  }
  document.body.append(host)
})()
