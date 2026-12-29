const messages = new Map([
  ['ACCOUNT_CHANGED', '账号已变化，请重新核对。'],
  ['NOT_LOGGED_IN', '请先登录，再核对这台电脑。'],
  ['NOT_PAIRED', '请先绑定这台电脑。'],
  ['PAIRING_IN_PROGRESS', '已有绑定请求正在核对，请等它结束后再试。'],
  ['PAIRING_FAILED', '暂时未能完成绑定，请重新核对。'],
  ['PAIRING_EXPIRED', '绑定请求已过期，请重新核对。'],
  ['PAIRED_BY_OTHER_USER', '批准绑定的账号不一致，请重新核对。'],
  ['FOLDER_NOT_ALLOWED', '无法使用这个文件夹。请选择可读取的本机文件夹，避开磁盘根目录和程序数据目录。'],
  ['PICK_IN_PROGRESS', '请先完成已打开的文件夹选择。'],
  ['SOURCE_EXISTS', '这台电脑已有授权文件夹，请重新检查。'],
  ['AUTOSTART_FAILED', '已开启整理，但没能设置自动启动，可在托盘菜单里重试。'],
  ['UNAVAILABLE', '请在 LiPictureCloud 桌面端操作。'],
  ['TIMEOUT', '响应超时，请重新检查。']
])

export const messageFor = code => messages.get(code) ?? '这次操作未能完成，请稍后再试。'

export const uncertain = error => ['TIMEOUT', 'INTERNAL', 'REQUEST_FAILED', 'INVALID_RESPONSE', 'RETRY_LATER']
  .includes(error?.code)
