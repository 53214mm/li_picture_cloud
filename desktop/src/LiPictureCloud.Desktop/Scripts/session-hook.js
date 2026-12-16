(() => {
  if (window !== window.top || location.origin !== __LP_ORIGIN__) return
  const notify = url => {
    let target
    try { target = new URL(url, location.href) } catch { return }
    const match = target.pathname.match(/^\/api\/user\/(login|logout|register)\/?$/)
    if (target.origin === location.origin && match)
      window.chrome?.webview?.postMessage({ type: 'sessionChanged', payload: { reason: match[1] } })
  }
  const open = XMLHttpRequest.prototype.open
  XMLHttpRequest.prototype.open = function(method, url, ...rest) {
    this.addEventListener('loadend', () => notify(url), { once: true })
    return open.call(this, method, url, ...rest)
  }
  const original = window.fetch
  window.fetch = (...args) => original(...args).then(response => {
    notify(args[0]?.url ?? args[0])
    return response
  })
})()
