package com.smartstart.portal.notification.service;

import com.smartstart.portal.classgroup.entity.ClassGroup;
import com.smartstart.portal.classgroup.repository.ClassGroupRepository;
import com.smartstart.portal.common.dto.PageResponse;
import com.smartstart.portal.common.exception.BadRequestException;
import com.smartstart.portal.common.exception.ConflictException;
import com.smartstart.portal.common.exception.NotFoundException;
import com.smartstart.portal.common.util.EmailListParser;
import com.smartstart.portal.common.util.PhoneNumbers;
import com.smartstart.portal.fee.dto.FeeDtos.FeeRowResponse;
import com.smartstart.portal.fee.entity.FeeStatus;
import com.smartstart.portal.fee.service.FeeService;
import com.smartstart.portal.feedback.entity.MonthlyFeedback;
import com.smartstart.portal.feedback.service.FeedbackService;
import com.smartstart.portal.notification.dto.NotificationDtos.BulkSendResult;
import com.smartstart.portal.notification.dto.NotificationDtos.ChannelStatusResponse;
import com.smartstart.portal.notification.dto.NotificationDtos.ComposeAction;
import com.smartstart.portal.notification.dto.NotificationDtos.ComposeFields;
import com.smartstart.portal.notification.dto.NotificationDtos.MessagePreview;
import com.smartstart.portal.notification.dto.NotificationDtos.MessageToSend;
import com.smartstart.portal.notification.dto.NotificationDtos.OutgoingMessage;
import com.smartstart.portal.notification.dto.NotificationDtos.NotificationResponse;
import com.smartstart.portal.notification.dto.NotificationDtos.PreviewRequest;
import com.smartstart.portal.notification.dto.NotificationDtos.PreviewResponse;
import com.smartstart.portal.notification.dto.NotificationDtos.RecipientSelection;
import com.smartstart.portal.notification.entity.Notification;
import com.smartstart.portal.notification.entity.NotificationChannel;
import com.smartstart.portal.notification.entity.NotificationStatus;
import com.smartstart.portal.notification.entity.NotificationTemplate;
import com.smartstart.portal.notification.entity.NotificationType;
import com.smartstart.portal.notification.mapper.NotificationMapper;
import com.smartstart.portal.notification.repository.NotificationRepository;
import com.smartstart.portal.notification.repository.NotificationTemplateRepository;
import com.smartstart.portal.notification.service.NotificationSender.NotificationDeliveryException;
import com.smartstart.portal.schedule.entity.ScheduleSlot;
import com.smartstart.portal.schedule.entity.Term;
import com.smartstart.portal.schedule.service.RecipientResolver;
import com.smartstart.portal.schedule.service.ScheduleSlotService;
import com.smartstart.portal.schedule.service.TermService;
import com.smartstart.portal.student.entity.Student;
import com.smartstart.portal.student.repository.StudentRepository;
import jakarta.persistence.criteria.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import com.smartstart.portal.calendar.dto.ClassCalendarDtos.ChangeKind;
import com.smartstart.portal.calendar.dto.ClassCalendarDtos.ClassChangeRequest;
import com.smartstart.portal.calendar.entity.ClassSession;
import com.smartstart.portal.calendar.service.ClassSessionService;
import com.smartstart.portal.common.util.AppTime;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
public class NotificationService {

    private static final Set<NotificationStatus> EDITABLE = EnumSet.of(NotificationStatus.DRAFT, NotificationStatus.SCHEDULED);

    private final NotificationRepository repository;
    private final NotificationTemplateRepository templateRepository;
    private final StudentRepository studentRepository;
    private final ClassGroupRepository classGroupRepository;
    private final FeeService feeService;
    private final FeedbackService feedbackService;
    private final ScheduleSlotService slotService;
    private final TermService termService;
    private final ClassSessionService classSessions;
    private final RecipientResolver recipientResolver;
    private final NotificationContextFactory contextFactory;
    private final TemplateRenderer renderer;
    private final NotificationMapper mapper;
    private final Map<NotificationChannel, NotificationSender> senders;
    private final SmsGatewayNotificationSender sms;
    private final Clock clock;

    public NotificationService(NotificationRepository repository, NotificationTemplateRepository templateRepository,
                               StudentRepository studentRepository, ClassGroupRepository classGroupRepository,
                               FeeService feeService, FeedbackService feedbackService, ScheduleSlotService slotService,
                               TermService termService, ClassSessionService classSessions, RecipientResolver recipientResolver,
                               NotificationContextFactory contextFactory, TemplateRenderer renderer,
                               NotificationMapper mapper, List<NotificationSender> senders,
                               SmsGatewayNotificationSender sms, Clock clock) {
        this.repository = repository;
        this.templateRepository = templateRepository;
        this.studentRepository = studentRepository;
        this.classGroupRepository = classGroupRepository;
        this.feeService = feeService;
        this.feedbackService = feedbackService;
        this.slotService = slotService;
        this.termService = termService;
        this.classSessions = classSessions;
        this.recipientResolver = recipientResolver;
        this.contextFactory = contextFactory;
        this.renderer = renderer;
        this.mapper = mapper;
        this.senders = senders.stream().collect(Collectors.toMap(NotificationSender::channel, Function.identity()));
        this.sms = sms;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- CRUD

    @Transactional(readOnly = true)
    public PageResponse<NotificationResponse> list(NotificationStatus status, NotificationType type, Pageable pageable) {
        Specification<Notification> spec = (root, query, cb) -> {
            List<Predicate> p = new ArrayList<>();
            if (status != null) {
                p.add(cb.equal(root.get("status"), status));
            }
            if (type != null) {
                p.add(cb.equal(root.get("type"), type));
            }
            return cb.and(p.toArray(Predicate[]::new));
        };
        Pageable safe = PageRequest.of(pageable.getPageNumber(), Math.min(Math.max(pageable.getPageSize(), 1), 100),
                Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "id")));
        return PageResponse.of(repository.findAll(spec, safe), mapper::toResponse);
    }

    @Transactional(readOnly = true)
    public NotificationResponse get(Long id) {
        return mapper.toResponse(require(id));
    }

    @Transactional
    public NotificationResponse create(ComposeFields request) {
        Notification n = new Notification();
        applyCompose(n, request);
        repository.saveAndFlush(n);
        if (request.action() == ComposeAction.SEND_NOW) {
            deliver(n);
        }
        return mapper.toResponse(n);
    }

    @Transactional
    public NotificationResponse update(Long id, ComposeFields request) {
        Notification n = require(id);
        if (!EDITABLE.contains(n.getStatus())) {
            throw new ConflictException("NOT_EDITABLE", "Only draft or scheduled notifications can be edited");
        }
        applyCompose(n, request);
        repository.saveAndFlush(n);
        if (request.action() == ComposeAction.SEND_NOW) {
            deliver(n);
        }
        return mapper.toResponse(n);
    }

    @Transactional
    public void delete(Long id) {
        Notification n = require(id);
        if (!EDITABLE.contains(n.getStatus())) {
            throw new ConflictException("NOT_DELETABLE", "Only draft or scheduled notifications can be deleted");
        }
        repository.delete(n);
    }

    @Transactional
    public NotificationResponse send(Long id) {
        Notification n = require(id);
        if (n.getStatus() == NotificationStatus.SENT) {
            throw new ConflictException("ALREADY_SENT", "This notification has already been sent");
        }
        deliver(n);
        return mapper.toResponse(n);
    }

    @Transactional
    public NotificationResponse retry(Long id) {
        Notification n = require(id);
        if (n.getStatus() != NotificationStatus.FAILED) {
            throw new ConflictException("NOT_FAILED", "Only failed notifications can be retried");
        }
        deliver(n);
        return mapper.toResponse(n);
    }

    /** Sends a scheduled notification if it is still scheduled (called by the dispatch job, one transaction each). */
    @Transactional
    public void sendIfStillScheduled(Long id) {
        repository.findById(id)
                .filter(n -> n.getStatus() == NotificationStatus.SCHEDULED)
                .ifPresent(this::deliver);
    }

    @Transactional(readOnly = true)
    public List<Long> dueScheduledIds() {
        return repository.findDueIds(NotificationStatus.SCHEDULED, clock.instant());
    }

    public ChannelStatusResponse channels() {
        return new ChannelStatusResponse(true, sms.isConfigured(), sms.isConfigured() ? null
                : "SMS is off for this centre. Turn it on in Centre settings → SMS.");
    }

    // ---------------------------------------------------------------- Preview

    @Transactional(readOnly = true)
    public PreviewResponse preview(PreviewRequest request) {
        String subject = request.subject();
        String body = request.body();
        if (request.templateId() != null) {
            NotificationTemplate t = requireTemplate(request.templateId());
            subject = subject == null || subject.isBlank() ? t.getSubject() : subject;
            body = body == null || body.isBlank() ? t.getBody() : body;
        }
        YearMonth month = request.month() == null ? YearMonth.now(clock) : YearMonth.parse(request.month());
        List<String> recipients = List.of();
        Map<String, String> ctx;
        if (request.recipients() != null) {
            Resolved resolved = resolve(request.recipients(), channelOf(request.channel()));
            recipients = resolved.addresses();
            ctx = context(resolved, month);
            if (resolved.student() == null) {
                // Show realistic per-parent values in the preview even for broadcasts.
                Map<String, String> sample = contextFactory.sample(month);
                sample.putAll(Map.of("scheduleTable", ctx.get("scheduleTable"), "classDates", ctx.get("classDates"), "className",
                        resolved.group() != null ? ctx.get("className") : sample.get("className")));
                ctx = sample;
            }
        } else {
            ctx = contextFactory.sample(month);
            List<ClassSession> sessions = classSessions.sessions(month, null);
            putClassDates(ctx, sessions, null, true);
        }
        return new PreviewResponse(renderer.render(subject, ctx), renderer.render(body, ctx), recipients);
    }

    // ---------------------------------------------------------------- Specialised flows

    /** One FEE_REMINDER per selected Unpaid/Partial fee, rendered per student and sent immediately. */
    @Transactional
    public BulkSendResult feeReminders(List<Long> feeIds) {
        List<FeeRowResponse> rows = feeService.rows(feeIds).stream()
                .filter(r -> r.status() == FeeStatus.UNPAID || r.status() == FeeStatus.PARTIAL)
                .toList();
        if (rows.isEmpty()) {
            throw new BadRequestException("NOTHING_TO_REMIND", "None of the selected fees are unpaid or partially paid");
        }
        Map<Long, Student> students = studentRepository.findAllById(rows.stream().map(FeeRowResponse::studentId).toList())
                .stream().collect(Collectors.toMap(Student::getId, Function.identity()));
        NotificationTemplate template = templateRepository.findByNameIgnoreCase(BuiltInTemplates.FEE_REMINDER.templateName()).orElse(null);
        NotificationTemplate smsTemplate = templateRepository.findByNameIgnoreCase(BuiltInTemplates.FEE_REMINDER_SMS.templateName()).orElse(null);
        List<Notification> created = new ArrayList<>();
        for (FeeRowResponse row : rows) {
            Student s = students.get(row.studentId());
            Map<String, String> ctx = contextFactory.forFee(row, s.getGuardianName());
            if (s.getEmail() != null) {
                created.add(createAndSend(NotificationChannel.EMAIL, NotificationType.FEE_REMINDER, template, BuiltInTemplates.FEE_REMINDER, ctx, List.of(s.getEmail())));
            }
            if (sms.isConfigured()) {
                RecipientResolver.smsNumber(s, sms.defaultCountryCode()).ifPresent(phone -> created.add(createAndSend(
                        NotificationChannel.SMS, NotificationType.FEE_REMINDER, smsTemplate, BuiltInTemplates.FEE_REMINDER_SMS, ctx, List.of(phone))));
            }
        }
        return result(created);
    }

    /** FEEDBACK email to one student's parent with that month's feedback. */
    @Transactional
    public NotificationResponse feedbackEmail(Long studentId, YearMonth month) {
        Student student = studentRepository.findById(studentId).orElseThrow(() -> new NotFoundException("Student", studentId));
        if (student.getEmail() == null) {
            throw new BadRequestException("NO_EMAIL", student.getFullName() + " has no parent email on file");
        }
        MonthlyFeedback feedback = feedbackService.require(studentId, month);
        Map<String, String> ctx = contextFactory.forStudent(student, month);
        StringBuilder text = new StringBuilder("Topics taught:\n").append(feedback.getTopicsTaught());
        if (feedback.getImprovementAreas() != null) {
            text.append("\n\nAreas to improve:\n").append(feedback.getImprovementAreas());
        }
        if (feedback.getAchievements() != null) {
            text.append("\n\nAchievements:\n").append(feedback.getAchievements());
        }
        ctx.put("feedback", text.toString());
        NotificationTemplate template = templateRepository.findByNameIgnoreCase(BuiltInTemplates.FEEDBACK.templateName()).orElse(null);
        Notification n = createAndSend(NotificationChannel.EMAIL, NotificationType.FEEDBACK, template, BuiltInTemplates.FEEDBACK, ctx, List.of(student.getEmail()));
        return mapper.toResponse(n);
    }

    /** One SCHEDULE email per class group of the active term, containing that group's weekly timetable. */
    @Transactional
    public BulkSendResult scheduleBroadcast(Long templateId) {
        List<ScheduleSlot> slots = slotService.activeTermSlots();
        if (slots.isEmpty()) {
            throw new BadRequestException("NO_SLOTS", "The active term has no schedule slots");
        }
        NotificationTemplate template = templateId != null ? requireTemplate(templateId)
                : templateRepository.findByNameIgnoreCase(BuiltInTemplates.WEEKLY_SCHEDULE.templateName()).orElse(null);
        Map<Long, List<String>> groupEmails = recipientResolver.activeParentEmailsByGroup(RecipientResolver.groupIds(slots));
        Map<ClassGroup, List<ScheduleSlot>> byGroup = new LinkedHashMap<>();
        slots.forEach(s -> byGroup.computeIfAbsent(s.getClassGroup(), k -> new ArrayList<>()).add(s));

        List<Notification> created = new ArrayList<>();
        for (Map.Entry<ClassGroup, List<ScheduleSlot>> e : byGroup.entrySet()) {
            List<String> recipients = recipientResolver.forGroup(e.getKey().getId(), e.getValue(), groupEmails);
            if (recipients.isEmpty()) {
                continue;
            }
            Map<String, String> ctx = contextFactory.base(YearMonth.now(clock));
            ctx.put("className", e.getKey().getName());
            ctx.put("scheduleTable", contextFactory.scheduleTable(e.getValue(), false));
            created.add(createAndSend(NotificationChannel.EMAIL, NotificationType.SCHEDULE, template, BuiltInTemplates.WEEKLY_SCHEDULE, ctx, recipients));
        }
        if (created.isEmpty()) {
            throw new BadRequestException("NO_RECIPIENTS", "No class group in the active term has any recipients");
        }
        return result(created);
    }

    /**
     * The month's class dates per batch from the class calendar: one email per student to the parent and/or one SMS
     * to opted-in parents. {@code groupIds} empty means every batch with classes.
     */
    @Transactional
    public BulkSendResult monthlySchedule(YearMonth month, List<Long> groupIds, Set<NotificationChannel> channels) {
        return sendAll(monthlyScheduleDrafts(month, groupIds, channels).messages());
    }

    /** The schedule messages {@link #monthlySchedule} would send, for the admin to review first. */
    @Transactional(readOnly = true)
    public MessagePreview monthlyScheduleDrafts(YearMonth month, List<Long> groupIds, Set<NotificationChannel> channels) {
        Set<NotificationChannel> wanted = channels == null || channels.isEmpty() ? EnumSet.of(NotificationChannel.EMAIL) : channels;
        if (wanted.contains(NotificationChannel.SMS) && !sms.isConfigured()) {
            throw new BadRequestException("SMS_NOT_CONFIGURED", "SMS is not set up for this centre (see Centre settings)", "channels");
        }
        Map<ClassGroup, List<ClassSession>> byGroup = new LinkedHashMap<>();
        classSessions.sessions(month, null).stream()
                .filter(s -> groupIds == null || groupIds.isEmpty() || groupIds.contains(s.getClassGroup().getId()))
                .forEach(s -> byGroup.computeIfAbsent(s.getClassGroup(), k -> new ArrayList<>()).add(s));
        if (byGroup.isEmpty()) {
            throw new BadRequestException("NO_CLASSES", "No classes are on the calendar for " + AppTime.monthLabel(month)
                    + (groupIds == null || groupIds.isEmpty() ? "" : " for the selected batch"));
        }
        NotificationTemplate template = templateRepository.findByNameIgnoreCase(BuiltInTemplates.MONTHLY_SCHEDULE.templateName()).orElse(null);
        NotificationTemplate smsTemplate = templateRepository.findByNameIgnoreCase(BuiltInTemplates.MONTHLY_SCHEDULE_SMS.templateName()).orElse(null);

        // One message per student so {{studentName}} / {{guardianName}} are filled in for each family.
        MessagePreview out = new MessagePreview(new ArrayList<>(), new ArrayList<>());
        for (Map.Entry<ClassGroup, List<ClassSession>> e : byGroup.entrySet()) {
            for (Student student : studentRepository.findActiveInGroups(List.of(e.getKey().getId()))) {
                List<ClassSession> own = e.getValue().stream().filter(s -> s.includes(student.getId())).toList();
                if (own.isEmpty()) {
                    continue; // every class this month is for other students of the batch
                }
                Map<String, String> ctx = contextFactory.forStudent(student, month);
                ctx.put("className", e.getKey().getName());
                ctx.put("scheduleTable", contextFactory.sessionTable(own, false));
                ctx.put("classDates", contextFactory.compactDates(own));
                familyDrafts(out, student, e.getKey(), NotificationType.SCHEDULE, wanted, ctx, template, BuiltInTemplates.MONTHLY_SCHEDULE,
                        smsTemplate, BuiltInTemplates.MONTHLY_SCHEDULE_SMS);
            }
        }
        return requireRecipients(out, wanted, byGroup.keySet());
    }

    /**
     * Same-day reminders (the morning job passes today) for every class on the class calendar that day: email to
     * the batch's parents and SMS to those who opted in.
     */
    @Transactional
    public BulkSendResult classReminders(LocalDate date) {
        return classReminders(date, availableChannels());
    }

    /** Reminders for every class on {@code date} over the given channels (the automatic run uses the saved settings). */
    @Transactional
    public BulkSendResult classReminders(LocalDate date, Set<NotificationChannel> channels) {
        return sendAll(classReminderDrafts(date, channels).messages());
    }

    /** The reminders for every class on {@code date}, for the "Send today's reminders" review. */
    @Transactional(readOnly = true)
    public MessagePreview classReminderDrafts(LocalDate date) {
        List<ClassSession> sessions = classSessions.sessionsOn(date);
        if (sessions.isEmpty()) {
            throw new BadRequestException("NO_CLASSES", "No classes are on the calendar for " + contextFactory.formatDate(date));
        }
        MessagePreview out = classReminderDrafts(date, availableChannels());
        return requireRecipients(out, availableChannels(), sessions.stream().map(ClassSession::getClassGroup).distinct().toList());
    }

    private MessagePreview classReminderDrafts(LocalDate date, Set<NotificationChannel> channels) {
        MessagePreview out = new MessagePreview(new ArrayList<>(), new ArrayList<>());
        for (ClassSession session : classSessions.sessionsOn(date)) {
            remindDrafts(out, session, channels);
        }
        return out;
    }

    /** The "Send reminder now" button: email + SMS reminder for one class on the calendar. */
    @Transactional
    public BulkSendResult classReminder(Long sessionId) {
        return sendAll(classReminderDrafts(sessionId).messages());
    }

    @Transactional(readOnly = true)
    public MessagePreview classReminderDrafts(Long sessionId) {
        ClassSession session = classSessions.require(sessionId);
        if (session.isCancelled()) {
            throw new BadRequestException("CLASS_CANCELLED", "This class is cancelled, so there is nothing to remind parents about");
        }
        MessagePreview out = new MessagePreview(new ArrayList<>(), new ArrayList<>());
        remindDrafts(out, session, availableChannels());
        return requireRecipients(out, availableChannels(), List.of(session.getClassGroup()));
    }

    /**
     * Tells the batch's parents (email, plus SMS to those who opted in) that a class was added, changed or cancelled.
     * Only called after the admin confirms on the Class Calendar.
     */
    @Transactional
    public BulkSendResult classChange(ClassChangeRequest r) {
        return sendAll(classChangeDrafts(r).messages());
    }

    @Transactional(readOnly = true)
    public MessagePreview classChangeDrafts(ClassChangeRequest r) {
        ClassGroup group = classGroupRepository.findById(r.classGroupId())
                .orElseThrow(() -> new NotFoundException("Class group", r.classGroupId()));
        NotificationTemplate template = templateRepository.findByNameIgnoreCase(BuiltInTemplates.CLASS_CHANGE.templateName()).orElse(null);
        NotificationTemplate smsTemplate = templateRepository.findByNameIgnoreCase(BuiltInTemplates.CLASS_CHANGE_SMS.templateName()).orElse(null);
        MessagePreview out = new MessagePreview(new ArrayList<>(), new ArrayList<>());
        for (Student student : studentRepository.findActiveInGroups(List.of(group.getId()))) {
            ClassChangeRequest own = changeFor(student.getId(), r);
            if (own == null) {
                continue;
            }
            NotificationType type = own.kind() == ChangeKind.CANCELLED ? NotificationType.CLASS_CANCELLED : NotificationType.SCHEDULE_CHANGE;
            Map<String, String> ctx = contextFactory.forStudent(student, YearMonth.from(own.date()));
            ctx.put("className", group.getName());
            ctx.put("date", contextFactory.formatDate(own.date()));
            ctx.put("time", own.startTime() + "–" + own.endTime());
            ctx.put("location", own.location() == null || own.location().isBlank() ? "the usual location" : own.location().strip());
            ctx.put("change", contextFactory.describeChange(own));
            familyDrafts(out, student, group, type, availableChannels(), ctx, template, BuiltInTemplates.CLASS_CHANGE,
                    smsTemplate, BuiltInTemplates.CLASS_CHANGE_SMS);
        }
        return requireRecipients(out, availableChannels(), List.of(group));
    }

    /**
     * The change as one student sees it, or null if it doesn't affect them. When a class's students change, those
     * dropped see the old class cancelled and those added see a new class.
     */
    private static ClassChangeRequest changeFor(Long studentId, ClassChangeRequest r) {
        boolean now = r.studentIds() == null || r.studentIds().contains(studentId);
        if (r.kind() != ChangeKind.CHANGED) {
            return now ? r : null;
        }
        boolean before = r.previousStudentIds() == null || r.previousStudentIds().contains(studentId);
        if (now && before) {
            boolean same = r.date().equals(r.previousDate()) && r.startTime().equals(r.previousStartTime())
                    && r.endTime().equals(r.previousEndTime()) && Objects.equals(r.location(), r.previousLocation());
            return same ? null : r;
        }
        if (now) {
            return new ClassChangeRequest(ChangeKind.ADDED, r.classGroupId(), r.date(), r.startTime(), r.endTime(), r.location(),
                    null, null, null, null, null, null);
        }
        if (before) {
            return new ClassChangeRequest(ChangeKind.CANCELLED, r.classGroupId(),
                    r.previousDate() == null ? r.date() : r.previousDate(),
                    r.previousStartTime() == null ? r.startTime() : r.previousStartTime(),
                    r.previousEndTime() == null ? r.endTime() : r.previousEndTime(),
                    r.previousLocation(), null, null, null, null, null, null);
        }
        return null;
    }

    /**
     * Sends messages the admin reviewed (some students unticked, text possibly edited). Recipients are looked up again
     * from the student record, so only the parent on file can receive them.
     */
    @Transactional
    public BulkSendResult sendReviewed(List<MessageToSend> messages) {
        if (messages.stream().anyMatch(m -> m.channel() == NotificationChannel.SMS) && !sms.isConfigured()) {
            throw new BadRequestException("SMS_NOT_CONFIGURED", "SMS is not set up for this centre (see Centre settings)", "messages");
        }
        Map<Long, Student> students = studentRepository.findAllById(messages.stream().map(MessageToSend::studentId).distinct().toList())
                .stream().collect(Collectors.toMap(Student::getId, Function.identity()));
        List<Notification> created = new ArrayList<>();
        for (MessageToSend m : messages) {
            Student student = students.get(m.studentId());
            if (student == null) {
                throw new NotFoundException("Student", m.studentId());
            }
            String recipient = recipientFor(student, m.channel()).orElseThrow(() -> new BadRequestException("NO_RECIPIENTS",
                    student.getFullName() + " has no " + (m.channel() == NotificationChannel.SMS ? "SMS opt-in" : "parent email") + " on file"));
            NotificationTemplate template = m.templateId() == null ? null : templateRepository.findById(m.templateId()).orElse(null);
            String subject = m.subject() == null || m.subject().isBlank() ? m.type().name() : m.subject().strip();
            created.add(createAndSend(m.channel(), m.type(), template, subject, m.body().strip(), List.of(recipient)));
        }
        return result(created);
    }

    private Set<NotificationChannel> availableChannels() {
        return sms.isConfigured() ? EnumSet.of(NotificationChannel.EMAIL, NotificationChannel.SMS) : EnumSet.of(NotificationChannel.EMAIL);
    }

    /** One reminder per active student called to the class: email to the parent, SMS if they opted in. */
    private void remindDrafts(MessagePreview out, ClassSession session, Set<NotificationChannel> channels) {
        ClassGroup group = session.getClassGroup();
        NotificationTemplate template = templateRepository.findByNameIgnoreCase(BuiltInTemplates.CLASS_REMINDER.templateName()).orElse(null);
        NotificationTemplate smsTemplate = templateRepository.findByNameIgnoreCase(BuiltInTemplates.CLASS_REMINDER_SMS.templateName()).orElse(null);
        for (Student student : studentRepository.findActiveInGroups(List.of(group.getId()))) {
            if (!session.includes(student.getId())) {
                continue;
            }
            Map<String, String> ctx = contextFactory.forStudent(student, YearMonth.from(session.getClassDate()));
            ctx.put("className", group.getName());
            ctx.put("date", contextFactory.formatDate(session.getClassDate()));
            ctx.put("time", session.getStartTime() + "–" + session.getEndTime());
            ctx.put("location", session.getLocation() == null ? "the usual location" : session.getLocation());
            ctx.put("scheduleTable", contextFactory.sessionTable(List.of(session), false));
            familyDrafts(out, student, group, NotificationType.SCHEDULE, channels, ctx, template, BuiltInTemplates.CLASS_REMINDER,
                    smsTemplate, BuiltInTemplates.CLASS_REMINDER_SMS);
        }
    }

    /**
     * Adds the student's email (if a parent email is on file) and SMS (if opted in with a valid number) for the wanted
     * channels; a student with neither is listed in {@code skipped}.
     */
    private void familyDrafts(MessagePreview out, Student student, ClassGroup group, NotificationType type,
                              Set<NotificationChannel> channels, Map<String, String> ctx,
                              NotificationTemplate emailTemplate, BuiltInTemplates emailFallback,
                              NotificationTemplate smsTemplate, BuiltInTemplates smsFallback) {
        int before = out.messages().size();
        for (NotificationChannel channel : List.of(NotificationChannel.EMAIL, NotificationChannel.SMS)) {
            if (!channels.contains(channel)) {
                continue;
            }
            NotificationTemplate template = channel == NotificationChannel.EMAIL ? emailTemplate : smsTemplate;
            BuiltInTemplates fallback = channel == NotificationChannel.EMAIL ? emailFallback : smsFallback;
            recipientFor(student, channel).ifPresent(to -> out.messages().add(new OutgoingMessage(
                    student.getId(), student.getFullName(), group.getName(), channel, type,
                    template == null ? null : template.getId(), to,
                    truncate(renderer.render(template != null ? template.getSubject() : fallback.subject(), ctx), 200),
                    renderer.render(template != null ? template.getBody() : fallback.body(), ctx))));
        }
        if (out.messages().size() == before) {
            out.skipped().add(student.getFullName());
        }
    }

    private Optional<String> recipientFor(Student student, NotificationChannel channel) {
        if (channel == NotificationChannel.SMS) {
            return RecipientResolver.smsNumber(student, sms.defaultCountryCode());
        }
        return student.getEmail() == null || student.getEmail().isBlank() ? Optional.empty() : Optional.of(student.getEmail().trim());
    }

    private MessagePreview requireRecipients(MessagePreview out, Set<NotificationChannel> channels, Collection<ClassGroup> groups) {
        if (out.messages().isEmpty()) {
            throw new BadRequestException("NO_RECIPIENTS", noRecipientsMessage(channels, groups));
        }
        return out;
    }

    private BulkSendResult sendAll(List<OutgoingMessage> messages) {
        List<Notification> created = new ArrayList<>();
        for (OutgoingMessage m : messages) {
            NotificationTemplate template = m.templateId() == null ? null : templateRepository.findById(m.templateId()).orElse(null);
            created.add(createAndSend(m.channel(), m.type(), template, m.subject(), m.body(), List.of(m.recipient())));
        }
        return result(created);
    }

    private static String noRecipientsMessage(Set<NotificationChannel> channels, Collection<ClassGroup> groups) {
        String who = channels.contains(NotificationChannel.SMS) && channels.contains(NotificationChannel.EMAIL)
                ? "a parent email or an SMS opt-in"
                : channels.contains(NotificationChannel.SMS) ? "a parent who opted in to SMS" : "a parent email address";
        return "No active student in " + groups.stream().map(ClassGroup::getName).collect(Collectors.joining(", ")) + " has " + who
                + ". Add it on the Students page.";
    }

    /** Fee reminders for the given month's Unpaid/Partial fees (the monthly job passes the previous month). */
    @Transactional
    public BulkSendResult feeRemindersForMonth(YearMonth month) {
        List<Long> ids = feeService.rowsForMonth(month).stream()
                .filter(r -> r.status() == FeeStatus.UNPAID || r.status() == FeeStatus.PARTIAL)
                .map(FeeRowResponse::id)
                .toList();
        if (ids.isEmpty()) {
            return new BulkSendResult(0, 0, 0, List.of());
        }
        return feeReminders(ids);
    }

    // ---------------------------------------------------------------- internals

    private void applyCompose(Notification n, ComposeFields request) {
        NotificationTemplate template = request.templateId() == null ? null : requireTemplate(request.templateId());
        YearMonth month = request.month() == null ? YearMonth.now(clock) : YearMonth.parse(request.month());
        NotificationChannel channel = channelOf(request.channel());
        if (channel == NotificationChannel.SMS && !sms.isConfigured() && request.action() != ComposeAction.DRAFT) {
            throw new BadRequestException("SMS_NOT_CONFIGURED", "SMS is not configured; save as a draft or switch to email", "channel");
        }
        Resolved resolved = resolve(request.recipients(), channel);
        if (resolved.addresses().isEmpty() && request.action() != ComposeAction.DRAFT) {
            throw new BadRequestException("NO_RECIPIENTS", channel == NotificationChannel.SMS
                    ? "None of the selected parents have opted in to SMS with a valid phone number"
                    : "The selected recipients do not include any email address", "recipients");
        }
        Map<String, String> ctx = context(resolved, month);
        n.setChannel(channel);
        n.setType(request.type());
        n.setTemplate(template);
        n.setSubject(truncate(renderer.render(request.subject().trim(), ctx), 200));
        n.setBody(renderer.render(request.body(), ctx));
        n.assignRecipients(resolved.addresses());
        n.setErrorMessage(null);
        switch (request.action()) {
            case DRAFT -> {
                n.setStatus(NotificationStatus.DRAFT);
                n.setScheduledAt(null);
            }
            case SCHEDULE -> {
                Instant at = request.scheduledAt();
                if (at == null || !at.isAfter(clock.instant())) {
                    throw new BadRequestException("VALIDATION_FAILED", "must be in the future", "scheduledAt");
                }
                n.setStatus(NotificationStatus.SCHEDULED);
                n.setScheduledAt(at);
            }
            case SEND_NOW -> n.setScheduledAt(null);
        }
    }

    private Map<String, String> context(Resolved resolved, YearMonth month) {
        Map<String, String> ctx;
        if (resolved.student() != null) {
            Student s = resolved.student();
            ctx = contextFactory.forStudent(s, month);
            feeService.rowsForMonth(month).stream()
                    .filter(r -> r.studentId().equals(s.getId()))
                    .findFirst()
                    .ifPresent(fee -> ctx.putAll(contextFactory.forFee(fee, s.getGuardianName())));
        } else {
            ctx = contextFactory.base(month);
        }
        // {{scheduleTable}} / {{classDates}}: the month's class calendar (one batch, or all batches with a Batch column).
        ClassGroup group = resolved.group() != null ? resolved.group()
                : resolved.student() != null ? resolved.student().getClassGroup() : null;
        List<ClassSession> sessions = classSessions.sessions(month, group == null ? null : group.getId());
        if (group != null) {
            ctx.put("className", group.getName());
        }
        putClassDates(ctx, sessions, resolved.student(), group == null);
        return ctx;
    }

    /**
     * {{scheduleTable}} / {{classDates}}. For one student: the classes they are called to. For a message shared by
     * several families ({@code student} null): whole-batch classes, with those for selected students listed apart.
     */
    private void putClassDates(Map<String, String> ctx, List<ClassSession> sessions, Student student, boolean includeGroup) {
        List<ClassSession> main = sessions.stream()
                .filter(s -> student == null ? !s.isSelectedOnly() : s.includes(student.getId())).toList();
        List<ClassSession> some = student != null ? List.of() : sessions.stream().filter(ClassSession::isSelectedOnly).toList();
        String table = contextFactory.sessionTable(main, includeGroup);
        String dates = contextFactory.compactDates(main);
        if (!some.isEmpty()) {
            table += "\n\nFor selected students only:\n" + contextFactory.sessionTable(some, includeGroup);
            dates += "; for selected students only: " + contextFactory.compactDates(some);
        }
        ctx.put("scheduleTable", table);
        ctx.put("classDates", dates);
    }

    /** Email addresses or, for SMS, E.164 numbers of opted-in parents (others are skipped, the preview shows the count). */
    private Resolved resolve(RecipientSelection selection, NotificationChannel channel) {
        List<Student> picked = new ArrayList<>();
        Student single = null;
        ClassGroup group = null;
        switch (selection.mode()) {
            case ALL_ACTIVE -> picked.addAll(studentRepository.findAllActive());
            case CLASS_GROUPS -> {
                List<Long> ids = selection.classGroupIds() == null ? List.of() : selection.classGroupIds();
                if (ids.isEmpty()) {
                    throw new BadRequestException("VALIDATION_FAILED", "Select at least one class group", "recipients.classGroupIds");
                }
                List<ClassGroup> groups = classGroupRepository.findAllById(ids);
                if (groups.size() != Set.copyOf(ids).size()) {
                    throw new BadRequestException("VALIDATION_FAILED", "Unknown class group selected", "recipients.classGroupIds");
                }
                picked.addAll(studentRepository.findActiveInGroups(ids));
                if (groups.size() == 1) {
                    group = groups.getFirst();
                }
            }
            case STUDENTS -> {
                List<Long> ids = selection.studentIds() == null ? List.of() : selection.studentIds();
                if (ids.isEmpty()) {
                    throw new BadRequestException("VALIDATION_FAILED", "Select at least one student", "recipients.studentIds");
                }
                List<Student> students = studentRepository.findAllWithGroupByIdIn(ids);
                if (students.size() != Set.copyOf(ids).size()) {
                    throw new BadRequestException("VALIDATION_FAILED", "Unknown student selected", "recipients.studentIds");
                }
                picked.addAll(students);
                if (students.size() == 1) {
                    single = students.getFirst();
                }
            }
            case NONE -> {
                // extra emails / phones only
            }
        }
        List<String> addresses = new ArrayList<>();
        if (channel == NotificationChannel.SMS) {
            picked.forEach(s -> RecipientResolver.smsNumber(s, sms.defaultCountryCode()).ifPresent(addresses::add));
            addresses.addAll(PhoneNumbers.parse(selection.extraPhones(), sms.defaultCountryCode(), "recipients.extraPhones"));
        } else {
            picked.forEach(s -> addresses.add(s.getEmail()));
            addresses.addAll(EmailListParser.parse(selection.extraEmails(), "recipients.extraEmails"));
        }
        return new Resolved(EmailListParser.dedupe(addresses), single, group);
    }

    private static NotificationChannel channelOf(NotificationChannel requested) {
        return requested == null ? NotificationChannel.EMAIL : requested;
    }

    private Notification createAndSend(NotificationChannel channel, NotificationType type, NotificationTemplate template,
                                       BuiltInTemplates fallback, Map<String, String> ctx, List<String> recipients) {
        Notification n = new Notification();
        n.setChannel(channel);
        n.setType(type);
        n.setTemplate(template);
        n.setSubject(truncate(renderer.render(template != null ? template.getSubject() : fallback.subject(), ctx), 200));
        n.setBody(renderer.render(template != null ? template.getBody() : fallback.body(), ctx));
        n.assignRecipients(recipients);
        repository.saveAndFlush(n);
        deliver(n);
        return n;
    }

    private Notification createAndSend(NotificationChannel channel, NotificationType type, NotificationTemplate template,
                                       String subject, String body, List<String> recipients) {
        Notification n = new Notification();
        n.setChannel(channel);
        n.setType(type);
        n.setTemplate(template);
        n.setSubject(truncate(subject, 200));
        n.setBody(body);
        n.assignRecipients(recipients);
        repository.saveAndFlush(n);
        deliver(n);
        return n;
    }

    /** Sends through the channel's sender and records SENT or FAILED (with the error) — never throws. */
    private void deliver(Notification n) {
        NotificationSender sender = senders.get(n.getChannel());
        try {
            if (sender == null) {
                throw new NotificationDeliveryException("No sender configured for channel " + n.getChannel(), null);
            }
            sender.send(n);
            n.setStatus(NotificationStatus.SENT);
            n.setSentAt(clock.instant());
            n.setErrorMessage(null);
        } catch (NotificationDeliveryException e) {
            log.warn("Notification {} failed: {}", n.getId(), e.getMessage());
            n.setStatus(NotificationStatus.FAILED);
            n.setErrorMessage(e.getMessage());
        }
    }

    private BulkSendResult result(List<Notification> created) {
        int sent = (int) created.stream().filter(n -> n.getStatus() == NotificationStatus.SENT).count();
        return new BulkSendResult(created.size(), sent, created.size() - sent, created.stream().map(mapper::toResponse).toList());
    }

    private Notification require(Long id) {
        return repository.findById(id).orElseThrow(() -> new NotFoundException("Notification", id));
    }

    private NotificationTemplate requireTemplate(Long id) {
        return templateRepository.findById(id)
                .orElseThrow(() -> new BadRequestException("VALIDATION_FAILED", "Template " + id + " does not exist", "templateId"));
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private record Resolved(List<String> addresses, Student student, ClassGroup group) {
    }
}
