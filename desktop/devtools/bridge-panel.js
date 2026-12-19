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
      section { width:min(336px,80vw);max-height:85vh;overflow:auto;padding:16px;border:1px solid #cbd3de;border-radius:14px;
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
      <label>托盘找截图 <input id="recall-focus" type="text" autocomplete="off"></label>
      <label>消息类型<select><option>hello</option></select></label>
      <label>参数 JSON<textarea rows="3" spellcheck="false">{}</textarea></label>
      <button id="send">发送</button>
      <button id="pair">绑定这台电脑</button>
      <button id="pick">选择文件夹</button>
      <p id="estimate" style="overflow-wrap:anywhere"></p>
      <label><input type="checkbox" id="auto">登录 Windows 后自动启动</label>
      <button id="enable" disabled>确认开启</button>
      <div>
        <button data-action="pause">暂停</button>
        <button data-action="resume">恢复</button>
        <button data-action="status">查看状态</button>
        <button data-action="retryFailed">重试失败项</button>
        <button data-action="removeSource">移除文件夹</button>
      </div>
      <p id="counts" aria-live="polite"></p>
      <label>素材编号（逗号分隔）<input id="asset-ids" autocomplete="off"></label>
      <button id="preview">预览</button>
      <div id="images" aria-live="polite"></div>
      <pre aria-live="polite">等待发送</pre>
    </section>`
  const get = s => root.querySelector(s)
  const show = text => { get('pre').textContent = text }
  const urls = new Set()
  let batch
  const clearImages = () => {
    batch?.abort()
    get('#images').replaceChildren()
    urls.forEach(url => URL.revokeObjectURL(url))
    urls.clear()
  }
  const preview = async (asset, kind, signal) => {
    const box = document.createElement('div')
    const label = document.createElement('div')
    const title = asset + (kind === 'thumb' ? ' 缩略图' : ' 原图')
    label.textContent = title + ' 加载中'
    box.append(label)
    get('#images').append(box)
    try {
      const response = await fetch('https://device.lipicturecloud.local/' + kind + '/' + asset,
        { mode: 'cors', credentials: 'omit', cache: 'no-store', signal })
      const type = response.headers.get('Content-Type') || ''
      label.textContent = title + ' ' + response.status + ' ' + type
      if (!response.ok || !type.startsWith('image/')) return
      const body = await response.blob()
      if (signal.aborted) return
      const image = new Image()
      image.crossOrigin = 'anonymous'
      image.style.cssText = 'max-width:100%;height:auto;cursor:zoom-in'
      image.alt = title
      image.onclick = () => {
        image.style.maxWidth = image.style.maxWidth === '100%' ? 'none' : '100%'
      }
      image.src = URL.createObjectURL(body)
      urls.add(image.src)
      await image.decode()
      if (signal.aborted) return
      label.textContent += ' ' + image.naturalWidth + ' × ' + image.naturalHeight
      box.append(image)
    } catch {
      if (!signal.aborted) label.textContent = title + ' 加载失败'
    }
  }
  get('#preview').onclick = () => {
    clearImages()
    const ids = get('#asset-ids').value.split(/[,，]/).map(s => s.trim())
    if (ids.length > 8 || ids.some(id => !/^[1-9][0-9]{0,18}$/.test(id))) return show('请输入 1 至 8 个素材编号')
    batch = new AbortController()
    for (const asset of ids) {
      preview(asset, 'thumb', batch.signal)
      preview(asset, 'original', batch.signal)
    }
  }
  window.addEventListener('pagehide', clearImages)
  let challenge
  let pairId, requestId, pickId, selected
  const clearSelection = () => {
    pickId = selected = null
    get('#enable').disabled = true
    get('#estimate').textContent = ''
  }
  const receive = async e => {
    try {
      const message = typeof e.data === 'string' ? JSON.parse(e.data) : e.data
      if (message.type === 'recallChallenge') {
        challenge = message.payload.challenge
        web.postMessage({ type: 'recallReady', payload: { challenge } })
        return
      }
      if (message.type === 'focusRecall') {
        get('#recall-focus').focus()
        show('收到 focusRecall')
        return
      }
      if (['sessionChanged', 'deviceRevoked', 'previewsInvalidated', 'paired'].includes(message.type)) {
        clearImages()
        get('#asset-ids').value = ''
      }
      if (message.type === 'previewsInvalidated') return
      if (message.type === 'sessionChanged') {
        get('#counts').textContent = ''
        clearSelection()
        requestId = pairId = null
        return show('登录状态已变化，请重新查询')
      }
      if (message.type === 'statusChanged') {
        const s = message.payload
        get('#counts').textContent = s.sourceStatus
          ? [s.sourceStatus, '已整理 ' + s.ready, '待处理 ' + s.pending, '失败 ' + s.failed,
            s.scanning && '扫描中', s.error, s.quotaPausedUntil].filter(Boolean).join(' · ')
          : '未开启'
        return
      }
      if (pickId && message.id === pickId) {
        pickId = null
        if (!message.ok || message.data.cancelled) return show(message.error || '已取消')
        selected = message.data
        const { path, imageCount, capped, estSeconds, estCost } = selected
        get('#estimate').textContent = path + '，' + (capped ? '至少 ' : '') + imageCount +
          ' 张，预计 ' + estSeconds + ' 秒，约 ¥' + estCost.toFixed(2) +
          '。开启后将向平台发送缩小图和识别文字进行整理。'
        get('#enable').disabled = false
        return show('等待确认，尚未开启')
      }
      if (message.id && message.id !== pairId && message.id !== requestId) return
      if (pairId && message.id === pairId) {
        pairId = null
        if (!message.ok) return show(message.error)
        const { userCode, deviceName, alreadyPaired } = message.data
        if (alreadyPaired) return show('已绑定 ' + deviceName)
        show('正在批准 ' + deviceName)
        try {
          const result = await fetch('/api/device/pairings/' + encodeURIComponent(userCode) + '/approve',
            { method: 'POST', credentials: 'include' })
          if (!result.ok || (await result.json()).code !== 0) show('批准失败')
        } catch { show('批准请求失败') }
        return
      }
      if (message.data?.userCode) return
      show(JSON.stringify(message, null, 2))
    } catch { show('无法解析回复') }
  }
  web.addEventListener('message', receive)
  web.postMessage({ type: 'recallSubscribe', payload: {} })
  root.querySelectorAll('[data-action]').forEach(button => {
    button.onclick = () => {
      if (button.dataset.action === 'removeSource' && !confirm('移除文件夹并清除其整理记录？本机原文件会保留。')) return
      requestId = crypto.randomUUID()
      web.postMessage({ id: requestId, type: button.dataset.action, payload: {} })
    }
  })
  get('#pick').onclick = () => {
    clearSelection()
    pickId = crypto.randomUUID()
    web.postMessage({ id: pickId, type: 'pickFolder', payload: {} })
  }
  get('#enable').onclick = () => {
    if (!selected) return
    requestId = crypto.randomUUID()
    web.postMessage({ id: requestId, type: 'enableSource',
      payload: { path: selected.path, autostart: get('#auto').checked } })
    clearSelection()
  }
  get('#pair').onclick = () => {
    if (pairId) return
    pairId = crypto.randomUUID()
    show('正在发起绑定…')
    web.postMessage({ id: pairId, type: 'pair', payload: {} })
  }
  get('#close').onclick = () => {
    if (challenge) web.postMessage({ type: 'recallUnsubscribe', payload: { challenge } })
    clearImages()
    window.removeEventListener('pagehide', clearImages)
    web.removeEventListener('message', receive)
    host.remove()
  }
  get('#send').onclick = () => {
    let payload
    try { payload = JSON.parse(get('textarea').value) }
    catch { show('请检查 JSON 格式'); return }
    show('等待回复…')
    requestId = crypto.randomUUID()
    web.postMessage({ id: requestId, type: get('select').value, payload })
  }
  document.body.append(host)
})()
