package com.smartstart.portal.calendar.service;

import com.smartstart.portal.calendar.entity.ClassSession;

import java.util.Set;

/**
 * Published when a class in a past month is cancelled ({@code cancelled} true) or that is undone (false). Past bills
 * are otherwise final, so only this one class is taken off (or put back on) the bills of the students it was for.
 *
 * @param absentStudentIds students whose absence for the class was removed from (or put back in) attendance
 */
public record PastClassCancellation(ClassSession session, boolean cancelled, Set<Long> absentStudentIds) {
}
