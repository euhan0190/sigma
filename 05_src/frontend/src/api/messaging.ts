/**
 * 커뮤니케이션 API (FR-AC-070~074). OpenAPI operationId: estimateMessageSend, createMessageSend
 */
import { isReal, respond } from './client'
import * as learningReal from './learningReal'
import { db, nextId } from './mock/db'
import { memberName, rosterOf } from './lookup'
import type { MessageChannel, Notice } from './types'
import { dayjs } from '@/utils/format'

export type RecipientScope = 'ALL' | 'CLASSES' | 'UNPAID'

export interface SendRequest {
  channel: MessageChannel
  title: string
  content: string
  isAd: boolean
  scope: RecipientScope
  classGroupIds: string[]
  scheduledAt: string | null
}

export interface Estimate {
  recipients: number
  excluded: number
  points: number
  balance: number
  blockedReason: 'INSUFFICIENT_POINTS' | 'AD_NIGHT_TIME' | 'ALIMTALK_BLOCKED' | null
}

const UNIT: Record<MessageChannel, number> = { SMS: 1, LMS: 3, ALIMTALK: 1 }

function recipients(req: Pick<SendRequest, 'scope' | 'classGroupIds' | 'isAd'>) {
  let list = db.students.filter((s) => s.status === 'ENROLLED')
  if (req.scope === 'CLASSES') {
    const ids = new Set(req.classGroupIds.flatMap((id) => rosterOf(id).map((s) => s.id)))
    list = list.filter((s) => ids.has(s.id))
  }
  if (req.scope === 'UNPAID') {
    const unpaid = new Set(db.invoices.filter((i) => i.status === 'UNPAID' || i.status === 'PARTIAL').map((i) => i.studentId))
    list = list.filter((s) => unpaid.has(s.id))
  }
  const phones = new Map<string, boolean>()
  for (const s of list) {
    const g = s.guardians.find((x) => x.isPrimary) ?? s.guardians[0]!
    phones.set(g.phone, !req.isAd || g.receiveMarketing)
  }
  const allowed = [...phones.values()].filter(Boolean).length
  return { allowed, excluded: phones.size - allowed }
}

/** 광고성 메시지는 21시~08시 발송 금지 (FR-AC-074) */
export function isNightTime(at: dayjs.Dayjs) {
  const h = at.hour()
  return h >= 21 || h < 8
}

export function estimateMessageSend(req: SendRequest): Promise<Estimate> {
  const { allowed, excluded } = recipients(req)
  const points = allowed * UNIT[req.channel]
  const sendAt = req.scheduledAt ? dayjs(req.scheduledAt) : dayjs()
  return respond(
    {
      recipients: allowed,
      excluded,
      points,
      balance: db.messagePoints,
      blockedReason: req.isAd && isNightTime(sendAt) ? 'AD_NIGHT_TIME' : points > db.messagePoints ? 'INSUFFICIENT_POINTS' : null,
    },
    120,
  )
}

export function createMessageSend(req: SendRequest, targetLabel: string): Promise<void> {
  const { allowed } = recipients(req)
  const points = allowed * UNIT[req.channel]
  const fail = req.scheduledAt ? 0 : Math.round(allowed * 0.01)
  db.messageSends.unshift({
    id: nextId('msg'),
    channel: req.channel,
    title: req.title,
    content: req.isAd && !req.content.startsWith('(광고)') ? `(광고)${req.content}\n무료수신거부 080-123-4567` : req.content,
    isAd: req.isAd,
    targetLabel,
    total: allowed,
    success: req.scheduledAt ? 0 : allowed - fail,
    fail,
    points,
    status: req.scheduledAt ? 'QUEUED' : 'DONE',
    createdAt: new Date().toISOString(),
    scheduledAt: req.scheduledAt,
    requestedBy: 'm-owner',
  })
  db.messagePoints -= points
  db.activities.unshift({ id: nextId('act'), kind: 'MESSAGE', text: `'${req.title}' ${req.scheduledAt ? '예약' : ''} 발송 (${allowed}명)`, at: new Date().toISOString() })
  return respond(undefined, 500)
}

export function cancelMessageSend(id: string): Promise<void> {
  const m = db.messageSends.find((x) => x.id === id)!
  m.status = 'CANCELED'
  db.messagePoints += m.points
  return respond(undefined, 200)
}

export function listMessageSends() {
  return respond(db.messageSends.map((m) => ({ ...m, requester: memberName(m.requestedBy) })))
}

export function listTemplates() {
  return respond(db.messageTemplates)
}

export function getPoints() {
  return respond(db.messagePoints, 60)
}

export function listNotices(): Promise<learningReal.NoticeRow[]> {
  if (isReal('notices')) return learningReal.listNotices()
  return respond(
    db.notices
      .map((n) => ({ ...n, author: memberName(n.authorId), classNames: n.classGroupIds.map((id) => db.classGroups.find((c) => c.id === id)?.name ?? '') }))
      .sort((a, b) => Number(b.pinned) - Number(a.pinned) || b.publishedAt.localeCompare(a.publishedAt)),
  )
}

export function saveNotice(input: Pick<Notice, 'title' | 'content' | 'target' | 'classGroupIds' | 'pinned'> & { id?: string }): Promise<void> {
  if (isReal('notices')) return learningReal.saveNotice(input)
  if (input.id) Object.assign(db.notices.find((n) => n.id === input.id)!, input)
  else db.notices.unshift({ ...input, id: nextId('nt'), publishedAt: new Date().toISOString(), authorId: 'm-owner', views: 0 })
  return respond(undefined, 200)
}

export function deleteNotice(id: string): Promise<void> {
  if (isReal('notices')) return learningReal.deleteNotice(id)
  db.notices.splice(db.notices.findIndex((n) => n.id === id), 1)
  return respond(undefined, 150)
}
