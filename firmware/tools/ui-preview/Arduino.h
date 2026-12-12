// Minimal Arduino shim so NowPlayingUI.h / MusicLink.h compile on a PC (preview only).
#pragma once
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
extern uint32_t g_fakeMillis;  // advanced by the renderer to animate the marquee
inline uint32_t millis() { return g_fakeMillis; }
inline uint32_t micros() { return g_fakeMillis * 1000u; }
// Real Arduino cores define these as macros: kept here so a clash shows up in the preview build too.
#define bit(b) (1UL << (b))
