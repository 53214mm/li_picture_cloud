import request from './request'

export function uploadDocument(file, spaceId, onUploadProgress) {
  const form = new FormData()
  form.append('file', file)
  form.append('spaceId', spaceId)
  return request.post('/document/upload', form, { timeout: 120000, onUploadProgress })
}
export const listDocuments = (spaceId, current = 1, pageSize = 20) =>
  request.post('/document/list/page', { spaceId, current, pageSize })
export const getDocument = (id) => request.get('/document/get/vo', { params: { id } })
export const deleteDocument = (id) => request.post('/document/delete', { id })
export const retryDocumentRecall = (id) => request.post(`/recall/documents/${id}/retry`)
export const documentFileUrl = (id) => `/api/document/${id}/file`
export const getDocumentContent = (id) => request.get(`/document/${id}/content`)
