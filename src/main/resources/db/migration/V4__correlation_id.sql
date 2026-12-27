-- =====================================================
-- CORRELATION ID
-- =====================================================
-- The id that follows a purchase through all the services (field correlationId of the events).
-- The email is sent later, by a scheduled job: by then the event that asked for it has already
-- been handled, possibly before a restart. The id is stored here so that the job can write it
-- in its log lines as well.
--
-- Only for reading the logs: not unique, no constraint depends on it.
-- NULL: rows created before this migration.

ALTER TABLE email_notifications
    ADD COLUMN correlation_id VARCHAR(100);
