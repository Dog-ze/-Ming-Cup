CREATE INDEX idx_ai_question_created_id
    ON ai_question_log (created_at DESC, id DESC);
