-- 公開 API（Integration Hub・NF-05）は撤去したが、MySQL の m_api_client の表と既存の行は残す。
-- 法人の利用状況（LegalEntityUsageMapper）が、この表の legal_entity_id を数えるため、H2 にも同じ列を持つ表を置く。
CREATE TABLE IF NOT EXISTS m_api_client (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    client_id VARCHAR(100) NOT NULL,
    owner_ref VARCHAR(100) NOT NULL,
    tenant_id VARCHAR(64) NOT NULL,
    legal_entity_id BIGINT,
    data_scope_json TEXT NOT NULL,
    allowed_cidrs TEXT NOT NULL,
    client_tier VARCHAR(32) NOT NULL DEFAULT 'STANDARD',
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    expires_at TIMESTAMP,
    revoked_at TIMESTAMP,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version INT NOT NULL DEFAULT 0
);
