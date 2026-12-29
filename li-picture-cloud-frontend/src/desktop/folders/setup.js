import { onScopeDispose, reactive, watch } from 'vue'
import { messageFor, uncertain } from '../messages.js'

export function folderStage(link, device, estimate) {
  if (link.revoking) return 'checking'
  if (!link.paired) return 'bind'
  if (link.status) return 'progress'
  if (!device || device.source !== null) return 'checking'
  return estimate ? 'confirm' : 'choose'
}

export function estimates({ imageCount, estSeconds, estCost, capped }) {
  const known = value => Number.isSafeInteger(value) && value >= 0
  const prefix = capped ? '至少 ' : '约 '
  const mins = (capped ? Math.floor : Math.ceil)(estSeconds / 60)
  const hours = Math.floor(mins / 60)
  const time = hours ? hours + ' 小时' + (mins % 60 ? ' ' + mins % 60 + ' 分' : '') : mins + ' 分钟'
  const priced = Number.isFinite(estCost) && estCost >= 0
  return {
    count: capped ? '至少 20 万张' : known(imageCount) ? imageCount.toLocaleString('zh-CN') + ' 张' : '待统计',
    duration: known(estSeconds) ? prefix + time : '待估算',
    cost: !priced ? '待估算' : imageCount > 0 && estCost === 0 ? '预计不足 ¥0.01' : prefix + '¥' + estCost.toFixed(2),
    complete: known(imageCount) && known(estSeconds) && priced
  }
}

export function useFolderSetup(link, listDevices) {
  let version = 0
  let disposed = false
  const form = reactive({
    device: null, estimate: null, autostart: true, busy: false, problem: '',
    get stage() { return folderStage(link, this.device, this.estimate) },
    pick, enable, cancel, recheck
  })

  const active = () => !disposed && link.ready && link.paired
  function reset() {
    version++
    form.estimate = null
    form.device = null
    form.problem = ''
    form.busy = false
  }

  async function lookup() {
    if (!active() || link.status) return
    const current = ++version
    form.busy = true
    form.problem = ''
    try {
      const all = await listDevices()
      if (current !== version) return
      form.device = all.find(d => d.id === link.deviceId && d.status === 'ACTIVE')
      if (!form.device) form.problem = '未能核对这台电脑的绑定状态。'
    } catch (error) {
      if (current === version) form.problem = error.status === 404 ? '设备功能暂未开放' : '暂时无法读取设备信息。'
    } finally {
      if (current === version) form.busy = false
    }
  }

  async function recheck() {
    if (!link.ready || (!link.revoking && !active()) || disposed || form.busy) return
    const current = version
    form.busy = true
    try { await link.request('recheck') } catch { /* Also verify by reading both sides. */ }
    if (current !== version) return
    await link.refresh()
    if (current !== version) return
    form.busy = false
    await lookup()
  }

  function cancel() {
    if (!form.busy) form.estimate = null
  }

  async function pick() {
    if (!active() || form.busy || !['choose', 'confirm'].includes(form.stage)) return
    const current = version
    form.busy = true
    link.notice = ''
    try {
      const result = await link.request('pickFolder')
      if (current !== version) return
      form.estimate = !result?.cancelled && result?.path ? result : null
      form.autostart = true
    } catch (error) {
      if (current !== version) return
      form.estimate = null
      link.notice = messageFor(error.code)
    } finally {
      if (current === version) form.busy = false
    }
  }

  async function enable() {
    if (!active() || form.busy || form.stage !== 'confirm' || !estimates(form.estimate).complete) return
    const identity = link.identity
    const { path } = form.estimate
    form.busy = true
    let verify = false
    let started = false
    try {
      const result = await link.request('enableSource', { path, autostart: form.autostart })
      started = !!result?.sourceId
      verify = !started
    } catch (error) {
      if (disposed || identity !== link.identity) return
      started = error.code === 'AUTOSTART_FAILED'
      verify = uncertain(error) || error.code === 'SOURCE_EXISTS'
      link.notice = messageFor(error.code)
    }
    if (disposed || identity !== link.identity) return
    // Native EnableAsync consumes the choice. No outcome allows resubmitting that choice.
    reset()
    // A successful write is newer than the last list read. Wait for the host's source
    // snapshot or a user-initiated recheck instead of immediately offering a second grant.
    if (started) return
    if (verify) {
      link.notice = ''
      await recheck()
      if (!disposed && identity === link.identity && !link.status && form.stage === 'choose')
        link.notice = '未收到开启结果，核对时尚无授权文件夹。请重新选择后再确认。'
    } else {
      await lookup()
    }
  }

  watch([() => link.identity, () => link.ready, () => link.paired, () => !!link.status], () => {
    reset()
    if (link.status && link.notice !== messageFor('AUTOSTART_FAILED')) link.notice = ''
    lookup()
  }, { immediate: true, flush: 'sync' })
  onScopeDispose(() => {
    disposed = true
    reset()
  })
  return form
}
