package com.smartdoorbell.gateway.service.voice;

/** Published after a visitor recording's cleaned copy is stored, so viewers can swap it in. */
public record VoiceCleanedEvent(Long recordingId) {}
