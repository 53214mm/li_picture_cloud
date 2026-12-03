import request from './request'

export function retryPictureRecall(pictureId) {
  return request.post(`/recall/pictures/${pictureId}/retry`)
}

export function createRecallSearch(query) {
  return request.post('/recall/searches', { query }, { timeout: 20000 })
}

export function getRecallSearch(searchId, view, cursor = 0) {
  return request.get(`/recall/searches/${searchId}`, { params: { view, cursor } })
}
