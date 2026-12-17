package com.smartdoorbell.gateway.repository;

import com.smartdoorbell.gateway.entity.EventTriggerReceipt;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface EventTriggerReceiptRepository extends JpaRepository<EventTriggerReceipt, String> {
    List<EventTriggerReceipt> findByEventTypeAndTriggeredAtAfter(String eventType,
                                                                 LocalDateTime cutoff);

    List<EventTriggerReceipt> findTop100ByOrderByTriggeredAtDesc();
}
