package com.smartdoorbell.gateway.repository;

import com.smartdoorbell.gateway.entity.VisitorRecording;
import com.smartdoorbell.gateway.entity.VisitorSession;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

public interface VisitorRecordingRepository extends JpaRepository<VisitorRecording, Long> {
    Optional<VisitorRecording> findByRecordingId(String recordingId);

    /** Recordings not yet cleaned by the given filter version, newest first. */
    @Query("select r.id from VisitorRecording r where r.cleanAudioKey is null"
            + " or r.voiceCleanupVersion is null or r.voiceCleanupVersion < :version"
            + " order by r.createdAt desc")
    List<Long> findIdsAwaitingVoiceCleanup(@Param("version") int version);

    @Modifying
    @Transactional
    @Query(value = "update visitor_recordings set clean_audio_key = :cleanAudioKey,"
            + " noise_before_db = :noiseBeforeDb, noise_after_db = :noiseAfterDb,"
            + " speech_before_db = :speechBeforeDb, speech_after_db = :speechAfterDb,"
            + " voice_cleanup_version = :version where id = :id",
            nativeQuery = true)
    int recordVoiceCleanup(@Param("id") Long id,
                           @Param("cleanAudioKey") String cleanAudioKey,
                           @Param("noiseBeforeDb") Float noiseBeforeDb,
                           @Param("noiseAfterDb") Float noiseAfterDb,
                           @Param("speechBeforeDb") Float speechBeforeDb,
                           @Param("speechAfterDb") Float speechAfterDb,
                           @Param("version") int version);

    @Query("select r.press.session from VisitorRecording r where r.id = :id")
    Optional<VisitorSession> findSessionByRecordingId(@Param("id") Long id);
}
