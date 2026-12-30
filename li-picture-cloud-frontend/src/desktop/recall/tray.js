import { nextTick, watch } from 'vue'

// This signal belongs to the current document, even while hello is outstanding.
export function trayReceiver(host, router, session) {
  let challenge
  let pending
  let stopped = false

  function clear() {
    pending?.observer?.disconnect()
    pending?.wake?.()
    pending?.unwatch?.()
    pending = null
  }

  async function focus() {
    if (pending || stopped) return
    const intent = { login: session.sessionKey }
    pending = intent
    try {
      await router.isReady()
      if (pending !== intent || (intent.login && intent.login !== session.sessionKey)) return
      const route = router.currentRoute.value
      const doc = globalThis.document
      // Never dismiss another feature's modal or discard an unfinished consent form.
      const blocker = () => doc.querySelector('[data-recall-wait], dialog[open]:not([data-recall-cancel]), [aria-modal="true"]:not([data-recall-cancel])') ||
        doc.querySelector('dialog[open][data-recall-cancel]')
      intent.unwatch = watch([() => session.sessionKey, () => router.currentRoute.value], clear, { flush: 'sync' })
      await nextTick()
      while (pending === intent && blocker()) {
        const modal = blocker()
        if (modal.hasAttribute('data-recall-cancel')) {
          modal.dispatchEvent(new Event('cancel', { cancelable: true }))
          await nextTick()
          if (pending !== intent || blocker() !== modal) continue
        }
        await new Promise(resolve => {
          intent.wake = resolve
          intent.observer = new globalThis.MutationObserver(() => {
            intent.observer.disconnect()
            resolve()
          })
          intent.observer.observe(doc.body, { childList: true, subtree: true, attributes: true,
            attributeFilter: ['open', 'aria-modal', 'data-recall-wait', 'data-recall-cancel'] })
        })
      }
      if (pending !== intent) return
      intent.unwatch()
      const login = session.sessionKey
      if (route.name !== 'recall') await router.push({ name: 'recall' })
      await nextTick()
      if (pending === intent && login === session.sessionKey && router.currentRoute.value.name === 'recall' && !blocker())
        doc.querySelector('#recall-query')?.focus()
    } finally {
      if (pending === intent) clear()
    }
  }

  return {
    clear,
    notice(type, payload) {
      if (stopped) return
      if (type === 'recallChallenge' && typeof payload?.challenge === 'string' && payload.challenge) {
        challenge = payload.challenge
        host.notify('recallReady', { challenge })
      }
      if (type === 'focusRecall') focus().catch(() => { /* Navigation can be cancelled. */ })
    },
    dispose() {
      stopped = true
      clear()
      if (challenge) host.notify('recallUnsubscribe', { challenge })
    }
  }
}
