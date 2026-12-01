#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// The doorbell chime: 16-bit little-endian signed mono PCM at 44.1 kHz.
// main/CMakeLists.txt embeds main/assets/doorbell_chime.pcm with EMBED_FILES,
// which provides these start and end symbols. The data is not 2-byte aligned,
// so read samples byte by byte rather than through an int16_t pointer.
extern const uint8_t g_doorbell_chime_pcm[] __asm__("_binary_doorbell_chime_pcm_start");
extern const uint8_t g_doorbell_chime_pcm_end[] __asm__("_binary_doorbell_chime_pcm_end");

static inline uint32_t doorbell_chime_pcm_len(void)
{
    return (uint32_t)(g_doorbell_chime_pcm_end - g_doorbell_chime_pcm);
}

#ifdef __cplusplus
}
#endif
