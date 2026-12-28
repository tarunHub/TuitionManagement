package com.smartstart.portal.calendar.service;

import com.smartstart.portal.calendar.entity.ClassSession;
import com.smartstart.portal.classgroup.entity.ClassGroup;
import com.smartstart.portal.student.entity.Student;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The classes in a period, answering which days a given student has class: their batch's classes, minus cancelled
 * ones and those held only for other students, from their enrollment date on.
 */
public final class ClassDays {

    private final Map<Long, List<ClassSession>> byGroup = new HashMap<>();

    public ClassDays(List<ClassSession> sessions) {
        sessions.stream().filter(s -> !s.isCancelled()).forEach(s -> byGroup.computeIfAbsent(s.getClassGroup().getId(), k -> new ArrayList<>()).add(s));
    }

    /** True when no batch has any class (that isn't cancelled) in the period. */
    public boolean isEmpty() {
        return byGroup.isEmpty();
    }

    /** {@code group} is the batch the student was in during the period (null = none). */
    public Set<LocalDate> of(Student student, ClassGroup group) {
        if (group == null) {
            return Set.of();
        }
        return byGroup.getOrDefault(group.getId(), List.of()).stream()
                .filter(s -> s.includes(student.getId()))
                .map(ClassSession::getClassDate)
                .filter(d -> student.getEnrollmentDate() == null || !d.isBefore(student.getEnrollmentDate()))
                .collect(Collectors.toSet());
    }
}
