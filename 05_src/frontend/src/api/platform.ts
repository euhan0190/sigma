/**
 * 플랫폼 운영 콘솔 API (FR-PA-001~017)
 */
import { isReal, respond } from './client'
import * as settingsReal from './settingsReal'
import { db } from './mock/db'
import type { Plan, TenantStatus } from './types'

export function getPlatformDashboard(): Promise<settingsReal.PlatformDashboard> {
  if (isReal('platform')) return settingsReal.getPlatformDashboard()
  const active = db.tenants.filter((t) => t.status === 'ACTIVE' || t.status === 'PAST_DUE')
  const mrr = active.reduce((s, t) => s + t.mrr, 0)
  const last = db.mrrSeries[db.mrrSeries.length - 1]!
  const prev = db.mrrSeries[db.mrrSeries.length - 2]!
  return respond({
    mrr,
    arr: mrr * 12,
    mrrGrowth: ((last.mrr - prev.mrr) / prev.mrr) * 100,
    tenants: db.tenants.length,
    byStatus: (['ACTIVE', 'TRIAL', 'PAST_DUE', 'SUSPENDED', 'CANCELED'] as TenantStatus[]).map((s) => ({ status: s, count: db.tenants.filter((t) => t.status === s).length })),
    byPlan: db.plans.map((p) => ({ plan: p.name, count: db.tenants.filter((t) => t.planCode === p.code && t.status !== 'CANCELED').length, mrr: active.filter((t) => t.planCode === p.code).reduce((s, t) => s + t.mrr, 0) })),
    churnRate: (last.churnedMrr / prev.mrr) * 100,
    mrrSeries: db.mrrSeries,
    pastDue: db.tenants.filter((t) => t.status === 'PAST_DUE'),
    totalStudents: db.tenants.reduce((s, t) => s + t.students, 0),
    recent: [...db.tenants].sort((a, b) => b.joinedOn.localeCompare(a.joinedOn)).slice(0, 6),
  })
}

export function listTenants() {
  if (isReal('platform')) return settingsReal.listTenants()
  return respond(db.tenants)
}

export function setTenantStatus(id: string, status: TenantStatus): Promise<void> {
  if (isReal('platform')) return settingsReal.setTenantStatus(id, status)
  db.tenants.find((t) => t.id === id)!.status = status
  return respond(undefined, 200)
}

export function listPlans() {
  if (isReal('platform')) return settingsReal.listPlans()
  return respond(db.plans)
}

export function updatePlan(code: Plan['code'], patch: Partial<Pick<Plan, 'monthlyPrice' | 'yearlyPrice'>>): Promise<void> {
  if (isReal('platform')) return settingsReal.updatePlan(code, patch)
  Object.assign(db.plans.find((p) => p.code === code)!, patch)
  return respond(undefined, 200)
}
