package com.smartdoorbell.gateway.repository;

import com.smartdoorbell.gateway.entity.Event;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import com.smartdoorbell.gateway.entity.VisitorSession;

@Repository
public interface EventRepository extends JpaRepository<Event, Long> {
    List<Event> findByTimestampBefore(LocalDateTime date);
    Optional<Event> findByEventId(String eventId);
    List<Event> findBySessionOrderByPressNumberAsc(VisitorSession session);
    Optional<Event> findFirstBySessionOrderByPressNumberDesc(VisitorSession session);
    List<Event> findBySessionIsNullOrderByTimestampDesc();

    @Query("select e.id from Event e where e.cleanImageKey is null and e.imageKey is not null"
            + " and e.imageKey <> :pendingKey order by e.timestamp desc")
    List<Long> findIdsAwaitingPhotoCleanup(@Param("pendingKey") String pendingKey);

    @Modifying
    @Transactional
    @Query(value = "update events set clean_image_key = :cleanImageKey,"
            + " stripe_before = :stripeBefore, stripe_after = :stripeAfter where id = :id",
            nativeQuery = true)
    int recordPhotoCleanup(@Param("id") Long id,
                           @Param("cleanImageKey") String cleanImageKey,
                           @Param("stripeBefore") Float stripeBefore,
                           @Param("stripeAfter") Float stripeAfter);

    @Query("select e.session from Event e where e.id = :id")
    Optional<VisitorSession> findSessionByEventId(@Param("id") Long id);
}
