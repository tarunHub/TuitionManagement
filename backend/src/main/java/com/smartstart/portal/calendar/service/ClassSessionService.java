package com.smartstart.portal.calendar.service;

import com.smartstart.portal.attendance.entity.Attendance;
import com.smartstart.portal.attendance.entity.AttendanceStatus;
import com.smartstart.portal.attendance.repository.AttendanceRepository;
import com.smartstart.portal.calendar.dto.ClassCalendarDtos.ClearRequest;
import com.smartstart.portal.calendar.dto.ClassCalendarDtos.ClearResult;
import com.smartstart.portal.calendar.dto.ClassCalendarDtos.RepeatWeeklyRequest;
import com.smartstart.portal.calendar.dto.ClassCalendarDtos.RepeatWeeklyResult;
import com.smartstart.portal.calendar.dto.ClassCalendarDtos.SessionRequest;
import com.smartstart.portal.calendar.dto.ClassCalendarDtos.SessionResponse;
import com.smartstart.portal.calendar.entity.ClassSession;
import com.smartstart.portal.calendar.repository.ClassSessionRepository;
import com.smartstart.portal.classgroup.entity.ClassGroup;
import com.smartstart.portal.classgroup.repository.ClassGroupRepository;
import com.smartstart.portal.classgroup.service.ClassGroupService;
import com.smartstart.portal.common.exception.BadRequestException;
import com.smartstart.portal.common.exception.ConflictException;
import com.smartstart.portal.common.exception.NotFoundException;
import com.smartstart.portal.common.util.MonthLock;
import com.smartstart.portal.student.entity.Student;
import com.smartstart.portal.student.repository.StudentRepository;
import com.smartstart.portal.student.service.BatchHistoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** The monthly class calendar: which days each batch has class. */
@Service
@RequiredArgsConstructor
public class ClassSessionService {

    private final ClassSessionRepository repository;
    private final ClassGroupService groups;
    private final ClassGroupRepository groupRepository;
    private final StudentRepository students;
    private final AttendanceRepository attendance;
    private final BatchHistoryService batchHistory;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final MonthLock monthLock;

    private static final String WHAT = "class schedule";

    @Transactional(readOnly = true)
    public List<SessionResponse> list(YearMonth month, Long groupId) {
        return toResponses(repository.findBetween(month.atDay(1), month.atEndOfMonth(), groupId));
    }

    /** The month's classes that are going ahead (cancelled ones left out), for messages and the assistant. */
    @Transactional(readOnly = true)
    public List<ClassSession> sessions(YearMonth month, Long groupId) {
        return repository.findBetween(month.atDay(1), month.atEndOfMonth(), groupId).stream().filter(s -> !s.isCancelled()).toList();
    }

    /** The month's cancelled classes, for the assistant. */
    @Transactional(readOnly = true)
    public List<ClassSession> cancelledSessions(YearMonth month, Long groupId) {
        return repository.findBetween(month.atDay(1), month.atEndOfMonth(), groupId).stream().filter(ClassSession::isCancelled).toList();
    }

    /** Classes going ahead on one day (for the morning reminders). */
    @Transactional(readOnly = true)
    public List<ClassSession> sessionsOn(LocalDate date) {
        return repository.findBetween(date, date, null).stream().filter(s -> !s.isCancelled()).toList();
    }

    /** Which days each student has class in the month. */
    @Transactional(readOnly = true)
    public ClassDays classDays(YearMonth month) {
        return classDays(month.atDay(1), month.atEndOfMonth());
    }

    /** Which days each student has class between two dates (inclusive). */
    @Transactional(readOnly = true)
    public ClassDays classDays(LocalDate from, LocalDate to) {
        return new ClassDays(repository.findBetween(from, to, null));
    }

    @Transactional
    public SessionResponse create(SessionRequest request) {
        monthLock.requireOpen(request.date(), WHAT);
        ClassGroup group = groups.require(request.classGroupId());
        checkTimes(request.startTime(), request.endTime());
        Set<Long> selected = selection(group, request.studentIds(), Set.of());
        requireFree(group, request.date(), selected, null);
        ClassSession s = new ClassSession();
        s.setClassGroup(group);
        apply(s, request);
        s.assignStudents(selected);
        SessionResponse saved = toResponse(repository.saveAndFlush(s));
        changed(request.date());
        return saved;
    }

    @Transactional
    public SessionResponse update(Long id, SessionRequest request) {
        ClassSession s = require(id);
        monthLock.requireOpen(s.getClassDate(), WHAT);
        monthLock.requireOpen(request.date(), WHAT);
        if (s.isCancelled()) {
            throw new ConflictException("CLASS_CANCELLED", "This class is cancelled. Undo the cancellation before changing it");
        }
        ClassGroup group = groups.require(request.classGroupId());
        checkTimes(request.startTime(), request.endTime());
        LocalDate previousDate = s.getClassDate();
        Set<Long> alreadySelected = group.getId().equals(s.getClassGroup().getId()) ? Set.copyOf(s.getStudentIds()) : Set.of();
        Set<Long> selected = selection(group, request.studentIds(), alreadySelected);
        requireFree(group, request.date(), selected, id);
        s.assignStudents(selected);
        s.setClassGroup(group);
        apply(s, request);
        SessionResponse saved = toResponse(repository.saveAndFlush(s));
        changed(previousDate, request.date());
        return saved;
    }

    /**
     * Cancels a class: it stays on the calendar but no longer counts as scheduled, so it comes off the fees of every
     * student it was for, and their absences for it are removed. Allowed in past months too, where nothing else on
     * the bills changes. Payments are never touched. Refused while someone is marked present.
     */
    @Transactional
    public SessionResponse cancel(Long id, String reason) {
        ClassSession s = lockAndRequire(id);
        if (s.isCancelled()) {
            throw new ConflictException("CLASS_CANCELLED", "This class is already cancelled");
        }
        List<Attendance> marks = marksFor(s);
        List<String> present = marks.stream().filter(a -> a.getStatus() == AttendanceStatus.PRESENT)
                .map(a -> a.getStudent().getFullName()).sorted().toList();
        if (!present.isEmpty()) {
            throw new ConflictException("CLASS_ATTENDED", "Marked present on " + s.getClassDate() + ": " + String.join(", ", present)
                    + ". If the class didn't take place, clear those marks on the Attendance page first");
        }
        Set<Long> absent = marks.stream().map(a -> a.getStudent().getId()).collect(Collectors.toSet());
        attendance.deleteAll(marks);
        s.setCancelledAt(clock.instant());
        s.setCancelReason(blankToNull(reason));
        s.getClearedAbsences().addAll(absent);
        return cancellationChanged(s, absent);
    }

    /** Undoes {@link #cancel}: the class counts again and the absences it removed are put back. */
    @Transactional
    public SessionResponse restore(Long id) {
        ClassSession s = lockAndRequire(id);
        if (!s.isCancelled()) {
            throw new ConflictException("CLASS_NOT_CANCELLED", "This class is not cancelled");
        }
        requireFree(s.getClassGroup(), s.getClassDate(), s.isSelectedOnly() ? Set.copyOf(s.getStudentIds()) : null, id);
        Set<Long> putBack = new HashSet<>(s.getClearedAbsences());
        if (!putBack.isEmpty()) {
            attendance.findForUpdate(putBack, s.getClassDate(), s.getClassDate()).forEach(a -> putBack.remove(a.getStudent().getId()));
        }
        for (Student student : students.findAllById(putBack)) {
            Attendance a = new Attendance();
            a.setStudent(student);
            a.setClassDate(s.getClassDate());
            a.setStatus(AttendanceStatus.ABSENT);
            attendance.save(a);
        }
        s.setCancelledAt(null);
        s.setCancelReason(null);
        s.getClearedAbsences().clear();
        return cancellationChanged(s, putBack);
    }

    /** Locks the batch before reading the class, so two people can't cancel or restore it at the same time. */
    private ClassSession lockAndRequire(Long id) {
        groupRepository.lockForSession(id);
        return require(id);
    }

    private SessionResponse cancellationChanged(ClassSession s, Set<Long> absences) {
        SessionResponse saved = toResponse(repository.saveAndFlush(s));
        if (monthLock.isPast(YearMonth.from(s.getClassDate()))) {
            events.publishEvent(new PastClassCancellation(s, s.isCancelled(), absences));
        } else {
            changed(s.getClassDate());
        }
        return saved;
    }

    /** Attendance marked for the class: that day's marks of the students it is for, by the batch they were in then. */
    private List<Attendance> marksFor(ClassSession s) {
        List<Student> marked = students.findAllWithGroupByIdIn(attendance.findStudentIdsBetween(s.getClassDate(), s.getClassDate()));
        Map<Long, ClassGroup> groupsThen = batchHistory.groupsIn(YearMonth.from(s.getClassDate()), marked);
        Set<Long> ids = marked.stream().filter(x -> BatchHistoryService.sameGroup(groupsThen.get(x.getId()), s.getClassGroup()))
                .map(Student::getId).filter(s::includes).collect(Collectors.toSet());
        return ids.isEmpty() ? List.of() : attendance.findForUpdate(ids, s.getClassDate(), s.getClassDate());
    }

    /** Removes the class day only; attendance already marked for it is kept. */
    @Transactional
    public void delete(Long id) {
        ClassSession s = require(id);
        monthLock.requireOpen(s.getClassDate(), WHAT);
        repository.delete(s);
        repository.flush();
        changed(s.getClassDate());
    }

    /**
     * Removes every class between two dates (inclusive), for one batch or all, optionally only on some weekdays.
     * Attendance already marked is kept. Parents are not notified.
     */
    @Transactional
    public ClearResult clear(ClearRequest request) {
        LocalDate from = request.from();
        LocalDate to = request.to();
        if (to.isBefore(from)) {
            throw new BadRequestException("VALIDATION_FAILED", "must be on or after the start date", "to");
        }
        if (from.plusYears(1).isBefore(to)) {
            throw new BadRequestException("VALIDATION_FAILED", "can cover at most one year", "to");
        }
        monthLock.requireOpen(from, WHAT);
        if (request.classGroupId() != null) {
            groups.require(request.classGroupId());
        }
        List<ClassSession> doomed = repository.findBetween(from, to, request.classGroupId()).stream()
                .filter(s -> request.weekdays() == null || request.weekdays().isEmpty()
                        || request.weekdays().contains(s.getClassDate().getDayOfWeek()))
                .toList();
        if (doomed.isEmpty()) {
            return new ClearResult(0);
        }
        repository.deleteAll(doomed);
        repository.flush();
        changed(doomed.stream().map(ClassSession::getClassDate).toArray(LocalDate[]::new));
        return new ClearResult(doomed.size());
    }

    @Transactional
    public RepeatWeeklyResult repeatWeekly(RepeatWeeklyRequest request) {
        ClassGroup group = groups.require(request.classGroupId());
        checkTimes(request.startTime(), request.endTime());
        YearMonth month = YearMonth.parse(request.month());
        monthLock.requireOpen(month, WHAT);
        Set<Long> selected = selection(group, request.studentIds(), Set.of());
        groupRepository.lock(group.getId());
        Set<LocalDate> taken = new HashSet<>();
        repository.findBetween(month.atDay(1), month.atEndOfMonth(), group.getId()).stream()
                .filter(s -> s.overlaps(selected))
                .forEach(s -> taken.add(s.getClassDate()));

        List<ClassSession> created = new ArrayList<>();
        int skipped = 0;
        for (int d = 1; d <= month.lengthOfMonth(); d++) {
            LocalDate date = month.atDay(d);
            if (!request.weekdays().contains(date.getDayOfWeek())) {
                continue;
            }
            if (taken.contains(date)) {
                skipped++;
                continue;
            }
            ClassSession s = new ClassSession();
            s.setClassGroup(group);
            s.setClassDate(date);
            s.setStartTime(request.startTime());
            s.setEndTime(request.endTime());
            s.setLocation(blankToNull(request.location()));
            s.assignStudents(selected);
            created.add(s);
        }
        repository.saveAllAndFlush(created);
        if (!created.isEmpty()) {
            changed(month.atDay(1));
        }
        return new RepeatWeeklyResult(created.size(), skipped);
    }

    /**
     * The students a class is for (null = the whole batch). They must be active students of the batch. Students who
     * were already selected but have since left the batch or become inactive can't be unticked on screen, so they
     * stay selected and what they were billed for this class doesn't change.
     */
    private Set<Long> selection(ClassGroup group, Set<Long> requested, Set<Long> alreadySelected) {
        if (requested == null) {
            return null;
        }
        Set<Long> inBatch = students.findActiveInGroups(List.of(group.getId())).stream().map(Student::getId).collect(Collectors.toSet());
        if (!requested.stream().allMatch(id -> inBatch.contains(id) || alreadySelected.contains(id))) {
            throw new BadRequestException("VALIDATION_FAILED", "Only active students of " + group.getName() + " can be chosen", "studentIds");
        }
        Set<Long> out = new HashSet<>(requested);
        alreadySelected.stream().filter(id -> !inBatch.contains(id)).forEach(out::add);
        return out;
    }

    private void changed(LocalDate... dates) {
        Set<YearMonth> months = new HashSet<>();
        for (LocalDate d : dates) {
            months.add(YearMonth.from(d));
        }
        events.publishEvent(new ClassCalendarChanged(months));
    }

    public ClassSession require(Long id) {
        return repository.findById(id).orElseThrow(() -> new NotFoundException("Class", id));
    }

    private static void apply(ClassSession s, SessionRequest r) {
        s.setClassDate(r.date());
        s.setStartTime(r.startTime());
        s.setEndTime(r.endTime());
        s.setLocation(blankToNull(r.location()));
        s.setNotes(blankToNull(r.notes()));
    }

    private static void checkTimes(LocalTime start, LocalTime end) {
        if (!end.isAfter(start)) {
            throw new BadRequestException("VALIDATION_FAILED", "must be after the start time", "endTime");
        }
    }

    /** A student can be in only one of their batch's classes a day: attendance and fees count class days. */
    private void requireFree(ClassGroup group, LocalDate date, Set<Long> selected, Long ignoreId) {
        groupRepository.lock(group.getId());
        for (ClassSession other : repository.findBetween(date, date, group.getId())) {
            if (other.getId().equals(ignoreId) || other.isCancelled() || !other.overlaps(selected)) {
                continue;
            }
            String when = " on " + date + " at " + other.getStartTime();
            if (!other.isSelectedOnly()) {
                throw new ConflictException("CLASS_EXISTS", group.getName() + " already has a whole-batch class" + when
                        + ". To split the batch, edit that class and untick some students first");
            }
            if (selected == null) {
                throw new ConflictException("CLASS_EXISTS", "Some students of " + group.getName() + " already have a class" + when
                        + ". Choose only the others");
            }
            String names = students.findAllWithGroupByIdIn(selected.stream().filter(other.getStudentIds()::contains).toList()).stream()
                    .map(Student::getFullName).collect(Collectors.joining(", "));
            throw new ConflictException("CLASS_EXISTS", "Already in the " + group.getName() + " class" + when + ": " + names);
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private SessionResponse toResponse(ClassSession s) {
        return toResponses(List.of(s)).getFirst();
    }

    private List<SessionResponse> toResponses(List<ClassSession> sessions) {
        Set<Long> ids = sessions.stream().filter(ClassSession::isSelectedOnly).flatMap(s -> s.getStudentIds().stream()).collect(Collectors.toSet());
        List<Student> selected = ids.isEmpty() ? List.of() : students.findAllWithGroupByIdIn(ids);
        return sessions.stream().map(s -> {
            List<Student> attending = s.isSelectedOnly() ? selected.stream().filter(x -> s.includes(x.getId())).toList() : null;
            return new SessionResponse(s.getId(), s.getClassGroup().getId(), s.getClassGroup().getName(), s.getClassDate(),
                    s.getStartTime(), s.getEndTime(), s.getLocation(), s.getNotes(),
                    attending == null ? null : attending.stream().map(Student::getId).toList(),
                    attending == null ? null : attending.stream().map(Student::getFullName).toList(),
                    s.isCancelled(), s.getCancelReason());
        }).toList();
    }
}
