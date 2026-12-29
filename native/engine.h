#ifndef NEGARESH_ENGINE_H
#define NEGARESH_ENGINE_H

#include <stdbool.h>

typedef struct {
    void *context;
    bool (*cancelled)(void *context);
    bool (*words)(void *context, const char *utf8_json, double offset);
    void (*progress)(void *context, double seconds, double duration);
} RecognitionCallbacks;

enum { RECOGNITION_ERROR = -1, RECOGNITION_OK = 0, RECOGNITION_CANCELLED = 1 };

typedef struct {
    const char *glossary;
    const char *candidates;
    const char *pack_paths;
    double start;
    double end;
    int channel;
} RecognitionOptions;

int recognize_file(const char *audio, const char *model, const char *vad, const char *lid,
                   const char *language, RecognitionOptions options, RecognitionCallbacks callbacks, char *error, unsigned error_size);

enum { WAVE_PEAKS = 80 };
int inspect_audio(const char *audio, float result[WAVE_PEAKS + 4],
                  RecognitionCallbacks callbacks, char *error, unsigned error_size);

/* Reader yields mono 16 kHz float PCM, zero on normal stop, or a negative value on failure. */
enum { LIVE_CHUNK_SAMPLES = 1600 };
typedef int (*LiveReader)(void *context, float *samples, int capacity);

int recognize_live(const char *model, const char *vad, const char *lid, const char *language,
                   RecognitionOptions options, LiveReader read, RecognitionCallbacks callbacks, char *error, unsigned error_size);

#endif
