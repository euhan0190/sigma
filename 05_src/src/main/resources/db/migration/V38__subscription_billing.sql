-- =====================================================================
-- V38: 구독 정기결제 골격 (FR-PA-013, 014, FR-AC-103)
--  - suspend_at: 최종 재시도까지 실패한 뒤 정지(SUSPENDED)로 바꿀 시각 (최종 실패 + 7일)
--  - 결제사(PG)는 아직 정하지 않았다(CL-002). 어댑터(BillingGateway)로 분리하고, 배치는 설정으로 켠다
-- =====================================================================
ALTER TABLE subscription ADD COLUMN suspend_at timestamptz;
COMMENT ON COLUMN subscription.suspend_at IS '결제 최종 실패 후 정지 예정 시각 (PAST_DUE → SUSPENDED)';
CREATE INDEX ix_subscription_due ON subscription (current_period_end) WHERE status IN ('TRIAL', 'ACTIVE');
