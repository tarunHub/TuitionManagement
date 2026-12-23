package com.smartstart.portal.calendar.entity;

import com.smartstart.portal.classgroup.entity.ClassGroup;
import com.smartstart.portal.centre.tenancy.TenantEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashSet;
import java.util.Set;

/** One class day for a batch on the monthly class calendar (a batch can be split over several classes a day, each student in at most one). */
@Getter
@Setter
@Entity
@Table(name = "class_session")
public class ClassSession extends TenantEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "class_group_id", nullable = false)
    private ClassGroup classGroup;

    @Column(name = "class_date", nullable = false)
    private LocalDate classDate;

    @Column(name = "start_time", nullable = false)
    private LocalTime startTime;

    @Column(name = "end_time", nullable = false)
    private LocalTime endTime;

    @Column(length = 150)
    private String location;

    @Column(length = 500)
    private String notes;

    /** False = the whole batch; true = only the students in {@link #studentIds}. */
    @Column(name = "selected_only", nullable = false)
    private boolean selectedOnly;

    @ElementCollection
    @CollectionTable(name = "class_session_student", joinColumns = @JoinColumn(name = "class_session_id"))
    @Column(name = "student_id", nullable = false)
    private Set<Long> studentIds = new HashSet<>();

    /** Set when the class was cancelled: it stays on the calendar but isn't scheduled, billed or reminded. */
    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "cancel_reason", length = 200)
    private String cancelReason;

    /** Students whose absence was removed when the class was cancelled, to put back if that is undone. */
    @ElementCollection
    @CollectionTable(name = "class_session_cleared_absence", joinColumns = @JoinColumn(name = "class_session_id"))
    @Column(name = "student_id", nullable = false)
    private Set<Long> clearedAbsences = new HashSet<>();

    public boolean isCancelled() {
        return cancelledAt != null;
    }

    /** Whether a student of this batch is called to this class. */
    public boolean includes(Long studentId) {
        return !selectedOnly || studentIds.contains(studentId);
    }

    /** Whether a class for {@code ids} (null = the whole batch) would share students with this one. */
    public boolean overlaps(Set<Long> ids) {
        return !selectedOnly || ids == null || ids.stream().anyMatch(studentIds::contains);
    }

    /** Null = the whole batch. */
    public void assignStudents(Set<Long> ids) {
        selectedOnly = ids != null;
        studentIds.clear();
        if (ids != null) {
            studentIds.addAll(ids);
        }
    }
}
