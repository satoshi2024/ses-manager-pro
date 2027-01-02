CREATE TABLE IF NOT EXISTS t_document_number_sequence (
    number_type VARCHAR(20) NOT NULL,
    number_month CHAR(6) NOT NULL,
    last_number BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (number_type, number_month)
);
