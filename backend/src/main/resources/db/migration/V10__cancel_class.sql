-- A cancelled class stays on the calendar (crossed out) but isn't scheduled, billed or reminded.
ALTER TABLE class_session ADD COLUMN cancelled_at  TIMESTAMPTZ;
ALTER TABLE class_session ADD COLUMN cancel_reason VARCHAR(200);

-- Absences removed from attendance when the class was cancelled, so undoing the cancellation can put them back.
CREATE TABLE class_session_cleared_absence (
    class_session_id BIGINT NOT NULL REFERENCES class_session (id) ON DELETE CASCADE,
    student_id       BIGINT NOT NULL REFERENCES student (id) ON DELETE CASCADE,
    PRIMARY KEY (class_session_id, student_id)
);
CREATE INDEX ix_cleared_absence_student ON class_session_cleared_absence (student_id);
