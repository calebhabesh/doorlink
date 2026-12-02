package com.smartdoorbell.gateway.service.photo;

/** Published after a press's cleaned photo is stored, so viewers can swap it in. */
public record PhotoCleanedEvent(Long eventId) {}
