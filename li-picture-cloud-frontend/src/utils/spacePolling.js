import { nextRecallPoll, RECALL_POLL_MS } from './recallStatus.js'

/** 图片与文档沿用 bug017 的同一轮截止时间。手动刷新或离开列表才重开计时。 */
export function createSpacePolling(read, expired) {
  let timer
  let deadline = 0

  function stop() {
    clearTimeout(timer)
    deadline = 0
  }

  function update(rows) {
    clearTimeout(timer)
    deadline = nextRecallPoll(rows, deadline)
    if (!deadline) return
    if (deadline < 0) return expired()
    timer = setTimeout(() => {
      if (Date.now() >= deadline) expired()
      else read()
    }, RECALL_POLL_MS)
  }

  return { update, stop }
}
