package com.smartstart.portal.classgroup.repository;

import com.smartstart.portal.classgroup.entity.ClassGroup;
import org.springframework.data.jpa.repository.JpaRepository;

import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import java.util.Optional;

public interface ClassGroupRepository extends JpaRepository<ClassGroup, Long> {

    boolean existsByNameIgnoreCase(String name);

    /** Locks the batch until the transaction ends, so two people can't schedule overlapping classes for it at once. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from ClassGroup g where g.id = :id")
    Optional<ClassGroup> lock(@Param("id") Long id);

    /** Same lock, for the batch a class belongs to. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from ClassGroup g where g.id = (select s.classGroup.id from ClassSession s where s.id = :sessionId)")
    Optional<ClassGroup> lockForSession(@Param("sessionId") Long sessionId);
}
