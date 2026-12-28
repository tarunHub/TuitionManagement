-- A class can be for the whole batch (as before) or only for some of its students.
-- selected_only says which, so a class whose last selected student is deleted doesn't turn into a whole-batch class.
ALTER TABLE class_session ADD COLUMN selected_only BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE class_session_student (
    class_session_id BIGINT NOT NULL REFERENCES class_session (id) ON DELETE CASCADE,
    student_id       BIGINT NOT NULL REFERENCES student (id) ON DELETE CASCADE,
    PRIMARY KEY (class_session_id, student_id)
);
CREATE INDEX ix_class_session_student_student ON class_session_student (student_id);

-- A batch can be split over several classes on one day (e.g. some at 17:00, others at 18:00). The application makes
-- sure no student is in two classes of their batch on the same day.
ALTER TABLE class_session DROP CONSTRAINT ux_class_session_group_date;
CREATE INDEX ix_class_session_group_date ON class_session (class_group_id, class_date);
