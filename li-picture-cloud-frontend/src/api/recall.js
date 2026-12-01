import request from './request'

export function retryPictureRecall(pictureId) {
  return request.post(`/recall/pictures/${pictureId}/retry`)
}
