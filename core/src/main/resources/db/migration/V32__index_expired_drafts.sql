-- 승인하지 않고 만료된 초안을 찾아 지운다(CheckoutDraftCleaner). 항목 · 단계 · 여행자 · 여행은 ON DELETE CASCADE로 함께 지워진다.
CREATE INDEX idx_checkouts_draft_expires ON checkouts (expires_at) WHERE status = 'DRAFT';
