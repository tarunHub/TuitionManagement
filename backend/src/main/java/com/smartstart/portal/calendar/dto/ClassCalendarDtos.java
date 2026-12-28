package com.smartstart.portal.calendar.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.smartstart.portal.notification.entity.NotificationChannel;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;

public final class ClassCalendarDtos {

    private ClassCalendarDtos() {
    }

    public record SessionRequest(
            @NotNull Long classGroupId,
            @NotNull LocalDate date,
            @NotNull @JsonFormat(pattern = "HH:mm") LocalTime startTime,
            @NotNull @JsonFormat(pattern = "HH:mm") LocalTime endTime,
            @Size(max = 150) String location,
            @Size(max = 500) String notes,
            /* null = the whole batch; otherwise only these students of the batch */
            @Size(min = 1, message = "Choose at least one student") Set<@NotNull Long> studentIds
    ) {
    }

    public record SessionResponse(
            Long id,
            Long classGroupId,
            String classGroupName,
            LocalDate date,
            @JsonFormat(pattern = "HH:mm") LocalTime startTime,
            @JsonFormat(pattern = "HH:mm") LocalTime endTime,
            String location,
            String notes,
            /* null = the whole batch; otherwise only these students */
            List<Long> studentIds,
            List<String> studentNames,
            boolean cancelled,
            String cancelReason
    ) {
    }

    public record CancelRequest(@Size(max = 200) String reason) {
    }

    /** "Every Tue and Thu, 17:00–18:00" for one batch and month; days when any of the students already have a class are skipped. */
    public record RepeatWeeklyRequest(
            @NotNull Long classGroupId,
            @NotNull @Pattern(regexp = "\\d{4}-\\d{2}", message = "must be YYYY-MM") String month,
            @NotEmpty List<DayOfWeek> weekdays,
            @NotNull @JsonFormat(pattern = "HH:mm") LocalTime startTime,
            @NotNull @JsonFormat(pattern = "HH:mm") LocalTime endTime,
            @Size(max = 150) String location,
            /* null = the whole batch; otherwise only these students of the batch */
            @Size(min = 1, message = "Choose at least one student") Set<@NotNull Long> studentIds
    ) {
    }

    public record RepeatWeeklyResult(int created, int skipped) {
    }

    /** Remove classes in bulk: a date range, one batch or all (null), and optionally only some weekdays. */
    public record ClearRequest(
            @NotNull LocalDate from,
            @NotNull LocalDate to,
            Long classGroupId,
            List<DayOfWeek> weekdays
    ) {
    }

    public record ClearResult(int removed) {
    }

    /**
     * Batches to send the month's schedule for (empty or null = every batch with classes) and how: EMAIL, SMS or
     * both (empty or null = EMAIL).
     */
    public record SendScheduleRequest(
            @NotNull @Pattern(regexp = "\\d{4}-\\d{2}", message = "must be YYYY-MM") String month,
            List<Long> classGroupIds,
            Set<NotificationChannel> channels
    ) {
    }

    public record ReminderSettingsRequest(
            boolean enabled,
            @Min(0) @Max(2) int daysBefore,
            @NotNull @JsonFormat(pattern = "HH:mm") LocalTime sendTime,
            boolean sendEmail,
            boolean sendSms
    ) {
    }

    /** {@code smsAvailable} is false when SMS isn't set up in .env, in which case only email goes out. */
    public record ReminderSettingsResponse(
            boolean enabled,
            int daysBefore,
            @JsonFormat(pattern = "HH:mm") LocalTime sendTime,
            boolean sendEmail,
            boolean sendSms,
            LocalDate lastRunDate,
            boolean smsAvailable
    ) {
    }

    public enum ChangeKind {
        ADDED,
        CHANGED,
        CANCELLED
    }

    /**
     * Tells a batch's parents about one class that was added, changed or cancelled. Sent only when the admin
     * confirms, so it carries the details itself (a cancelled class no longer exists). The previous* fields describe
     * the class before a change. {@code studentIds} is who the class is for (null = the whole batch) and
     * {@code previousStudentIds} who it was for before a change: students dropped from the class are told it is
     * cancelled, students added to it are told it was added.
     */
    public record ClassChangeRequest(
            @NotNull ChangeKind kind,
            @NotNull Long classGroupId,
            @NotNull LocalDate date,
            @NotNull @JsonFormat(pattern = "HH:mm") LocalTime startTime,
            @NotNull @JsonFormat(pattern = "HH:mm") LocalTime endTime,
            @Size(max = 150) String location,
            LocalDate previousDate,
            @JsonFormat(pattern = "HH:mm") LocalTime previousStartTime,
            @JsonFormat(pattern = "HH:mm") LocalTime previousEndTime,
            @Size(max = 150) String previousLocation,
            Set<Long> studentIds,
            Set<Long> previousStudentIds
    ) {
    }
}
