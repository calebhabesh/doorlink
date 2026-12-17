package com.smartdoorbell.gateway.repository;

import com.smartdoorbell.gateway.entity.Event;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import com.smartdoorbell.gateway.entity.VisitorSession;

@Repository
public interface EventRepository extends JpaRepository<Event, Long> {
    Optional<Event> findFirstByOrderByTimestampAscIdAsc();
    Optional<Event> findByEventId(String eventId);
    List<Event> findBySessionOrderByPressNumberAsc(VisitorSession session);
    Optional<Event> findFirstBySessionOrderByPressNumberDesc(VisitorSession session);
    List<Event> findBySessionIsNullOrderByTimestampDesc();

    /** The storage key of every photo and recording that belongs to a press. */
    @Query(value = "select image_key from events where image_key is not null"
            + " union select clean_image_key from events where clean_image_key is not null"
            + " union select audio_key from events where audio_key is not null"
            + " union select audio_key from visitor_recordings"
            + " union select clean_audio_key from visitor_recordings"
            + " where clean_audio_key is not null"
            + " union select audio_key from intercom_messages",
            nativeQuery = true)
    List<String> findStoredFileKeys();

    /** Stored photos not yet cleaned by the given filter version, newest first. */
    @Query("select e.id from Event e where e.imageKey is not null and e.imageKey <> :pendingKey"
            + " and (e.cleanImageKey is null or e.photoCleanupVersion is null"
            + " or e.photoCleanupVersion < :version) order by e.timestamp desc")
    List<Long> findIdsAwaitingPhotoCleanup(@Param("pendingKey") String pendingKey,
                                           @Param("version") int version);

    @Modifying
    @Transactional
    @Query(value = "update events set clean_image_key = :cleanImageKey,"
            + " stripe_before = :stripeBefore, stripe_after = :stripeAfter,"
            + " photo_cleanup_version = :version where id = :id",
            nativeQuery = true)
    int recordPhotoCleanup(@Param("id") Long id,
                           @Param("cleanImageKey") String cleanImageKey,
                           @Param("stripeBefore") Float stripeBefore,
                           @Param("stripeAfter") Float stripeAfter,
                           @Param("version") int version);

    @Query("select e.session from Event e where e.id = :id")
    Optional<VisitorSession> findSessionByEventId(@Param("id") Long id);
}
