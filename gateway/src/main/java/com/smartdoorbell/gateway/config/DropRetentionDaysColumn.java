package com.smartdoorbell.gateway.config;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Settings used to keep visits for a number of days; they now keep them up to
 * a storage limit. Hibernate adds new columns but never drops old ones, and
 * the old retention_days column is NOT NULL with no default, so it would block
 * saving a new settings row. Dropping it is a no-op once it is gone.
 */
@Component
public class DropRetentionDaysColumn {

    private final JdbcTemplate jdbc;

    public DropRetentionDaysColumn(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void drop() {
        jdbc.execute("alter table if exists system_settings drop column if exists retention_days");
    }
}
