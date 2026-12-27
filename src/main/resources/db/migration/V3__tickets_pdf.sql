-- =====================================================
-- TICKETS PDF ATTACHED TO THE EMAIL
-- =====================================================
-- The confirmation email carries a PDF with one page per ticket and its QR code.
-- The PDF is built by the sending job at every attempt, not when the event arrives:
-- the QR images are downloaded then from the RustFS bucket of Tickets, so if RustFS is
-- unreachable the attempt fails and is retried like an SMTP failure.
--
-- This column keeps what the job needs to build the PDF: order, event, and for each
-- ticket its seat and the key of its QR image (qrObjectKey), e.g.
--   {"orderId": "...", "customerName": "...", "event": {...},
--    "tickets": [{"ticketId": "...", "qrObjectKey": "tickets/.../qr.png", ...}]}
-- Neither the PDF nor the QR images are stored here: a QR code is the credential that
-- lets its holder in, so Notifications does not keep a copy of it.
--
-- NULL: the email has no attachment (e.g. rows created before this migration).

ALTER TABLE email_notifications
    ADD COLUMN tickets_pdf JSONB;
