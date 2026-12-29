import { shallowReactive, watch } from 'vue'
import { messageFor, uncertain } from '../messages.js'

// One ticket per login, even if the folder page is unmounted and reopened.
// Only the computer name is exposed to the component, never the approval code.
export function createPairing(link, approve) {
  let ticket
  let expiry
  let deadline
  let generation = 0
  let show = false
  const state = shallowReactive({ name: '', busy: false, waiting: false, open, cancel, confirm, dispose })
  const stop = watch(() => [link.identity, link.ready, link.pairingVersion], reset, { flush: 'sync' })
  const allowed = () => link.ready && !link.paired && !state.busy && !state.waiting

  function reset() {
    generation++
    clearTimeout(expiry)
    ticket = null
    show = false
    state.name = ''
    state.busy = false
    state.waiting = false
  }

  function cancel() {
    show = false
    state.name = ''
  }

  function expire() {
    reset()
    link.notice = messageFor('PAIRING_EXPIRED')
  }

  async function open() {
    if (!allowed()) return
    link.notice = ''
    show = true
    if (ticket) {
      if (Date.now() >= deadline) return expire()
      state.name = ticket.deviceName
      return
    }
    const current = ++generation
    deadline = Date.now() + 600000
    state.busy = true
    try {
      const result = await link.request('pair')
      if (generation !== current) return
      if (result?.alreadyPaired) return await link.refresh()
      if (!result?.userCode || !result.deviceName) throw Error()
      if (Date.now() >= deadline) return expire()
      ticket = result
      if (show) state.name = ticket.deviceName
      // The native flow expires in at most 10 minutes and may push pairFailed sooner.
      expiry = setTimeout(expire, deadline - Date.now())
    } catch (error) {
      if (current === generation) link.notice = messageFor(error.code)
    } finally {
      if (current === generation) state.busy = false
    }
  }

  async function confirm() {
    if (!allowed() || !ticket || !state.name) return
    // The dialog might have been in a suspended WebView when the timer was due.
    if (Date.now() >= deadline) return expire()
    const current = generation
    state.busy = true
    state.waiting = true
    try {
      await approve(ticket.userCode)
    } catch (error) {
      if (generation !== current) return
      if (uncertain(error)) {
        link.notice = '绑定结果暂时无法确认，正在核实。'
        await link.refresh()
      } else {
        reset()
        link.notice = messageFor(error.status === 404 ? 'PAIRING_EXPIRED' : 'PAIRING_FAILED')
      }
    } finally {
      if (generation === current) {
        ticket = null
        state.busy = false
        cancel()
      }
    }
  }

  function dispose() {
    stop()
    reset()
  }

  return state
}
