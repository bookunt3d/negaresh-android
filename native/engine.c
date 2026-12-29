#include "engine.h"
#include "tinyasr.h"
#include "tinylid.h"

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/mem.h>
#include <libswresample/swresample.h>

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

enum {
    SAMPLE_RATE = 16000,
    STEP = SAMPLE_RATE / 50,
    FEED = SAMPLE_RATE / 2,
    MIN_SECTION = SAMPLE_RATE * 3,
    MAX_SECTION = SAMPLE_RATE * 16
};

#if defined(__ANDROID__) && defined(__x86_64__)
/* Android's software x86 emulator can stall inside the engine's worker pool. */
enum { INFERENCE_THREADS = 1 };
#else
enum { INFERENCE_THREADS = 2 };
#endif

typedef struct {
    RecognitionCallbacks cb;
    tinyasr_models *model;
    tinyasr_file *recognition;
    TinylidModel *lid;
    const char *language;
    char previous_language[32];
    const char *base_model;
    const char *vad;
    char loaded_path[1024];
    RecognitionOptions options;
    double offset;
    int64_t section_cursor;
    int64_t decoded_samples;
    int64_t trim_start;
    int64_t trim_end;
    bool reached_end;
    float *analysis;
    double energy;
    int64_t clipped;
    float *section;
    size_t section_size;
    float speech_energy;
    unsigned quiet_steps;
    int64_t total_samples;
    double duration;
    double last_progress;
    char *error;
    unsigned error_size;
} Job;

static bool cancelled(const Job *job) {
    return job->cb.cancelled(job->cb.context);
}

static int fail(Job *job, const char *message, int status) {
    char detail[AV_ERROR_MAX_STRING_SIZE];
    av_strerror(status, detail, sizeof(detail));
    snprintf(job->error, job->error_size, "%s (%s)", message, detail);
    return RECOGNITION_ERROR;
}

static void *read_model(const char *path, size_t *size) {
    FILE *file = fopen(path, "rb");
    if (!file) return NULL;
    void *data = NULL;
    if (fseek(file, 0, SEEK_END) == 0) {
        long length = ftell(file);
        if (length > 0 && fseek(file, 0, SEEK_SET) == 0) {
            data = malloc((size_t)length);
            if (data && fread(data, 1, (size_t)length, file) == (size_t)length) {
                *size = (size_t)length;
            } else {
                free(data);
                data = NULL;
            }
        }
    }
    fclose(file);
    return data;
}

static TinylidModel *load_language_model(const char *lid_path, const char *vad_path) {
    size_t length = 0;
    void *bytes = read_model(lid_path, &length);
    TinylidModel *lid = bytes ? tinylid_load(bytes, length) : NULL;
    free(bytes);
    if (!lid) return NULL;
    bytes = read_model(vad_path, &length);
    int status = bytes ? tinylid_set_vad(lid, bytes, length) : -1;
    free(bytes);
    if (status < 0) {
        tinylid_free(lid);
        return NULL;
    }
    tinylid_set_threads(lid, INFERENCE_THREADS);
    return lid;
}

static int drain_words(Job *job) {
    while (!cancelled(job)) {
        const char *words = tinyasr_file_next(job->recognition);
        if (!words) return RECOGNITION_OK;
        if (!job->cb.words(job->cb.context, words, job->offset)) break;
    }
    return RECOGNITION_CANCELLED;
}

static int feed_recognition(Job *job, const float *audio, size_t count) {
    for (size_t offset = 0; offset < count;) {
        if (cancelled(job)) return RECOGNITION_CANCELLED;
        size_t chunk = count - offset < FEED ? count - offset : FEED;
        tinyasr_file_push(job->recognition, audio + offset, chunk);
        int status = drain_words(job);
        if (status != RECOGNITION_OK) return status;
        offset += chunk;
    }
    return RECOGNITION_OK;
}

static bool select_model(Job *job, const char *language) {
    const char *path = job->base_model;
    char alternate[1024];
    const char *entry = job->options.pack_paths;
    size_t length = strlen(language);
    while (entry && *entry) {
        const char *end = strchr(entry, '\n');
        size_t size = end ? (size_t)(end - entry) : strlen(entry);
        if (size > length + 1 && size - length - 1 < sizeof(alternate) &&
            !strncmp(entry, language, length) && entry[length] == '=') {
            memcpy(alternate, entry + length + 1, size - length - 1);
            alternate[size - length - 1] = '\0';
            path = alternate;
            break;
        }
        entry = end ? end + 1 : NULL;
    }
    if (job->model && !strcmp(path, job->loaded_path)) return true;
    tinyasr_free(job->model);
    job->model = tinyasr_load_file(path, job->vad, job->error, job->error_size);
    if (!job->model) return false;
    snprintf(job->loaded_path, sizeof(job->loaded_path), "%s", path);
    tinyasr_set_threads(job->model, INFERENCE_THREADS);
    return true;
}

/* Bound the language-classifier cost on Android x86_64 using the strongest
 * contiguous four seconds. The recognizer still receives every input sample. */
static int detect_section(Job *job, size_t count, char *language, size_t capacity, float *confidence) {
#if defined(__ANDROID__) && defined(__x86_64__)
    size_t window = SAMPLE_RATE * 4;
#else
    size_t window = count;
#endif
    size_t start = 0;
    if (count > window) {
        double energy = 0;
        for (size_t i = 0; i < window; ++i) energy += job->section[i] * (double)job->section[i];
        double best = energy;
        for (size_t offset = STEP; offset + window <= count; offset += STEP) {
            for (size_t j = 0; j < STEP; ++j) {
                float leaving = job->section[offset - STEP + j];
                float arriving = job->section[offset + window - STEP + j];
                energy += arriving * (double)arriving - leaving * (double)leaving;
            }
            if (energy > best) {
                best = energy;
                start = offset;
            }
        }
    } else {
        window = count;
    }
    return tinylid_detect(job->lid, job->section + start, window, job->options.candidates,
                          language, capacity, confidence);
}

static int end_section(Job *job, size_t count) {
    if (!count) return RECOGNITION_OK;
    if (cancelled(job)) return RECOGNITION_CANCELLED;
    int64_t position = job->section_cursor;
    job->section_cursor += (int64_t)count;
    char language[32];
    float confidence = 0;
    int detected = detect_section(job, count, language, sizeof(language), &confidence);
    if (detected == 0) {
        /* Keep silent audio after the first phrase so later word times stay aligned. */
        return job->recognition ? feed_recognition(job, job->section, count) : RECOGNITION_OK;
    }
    if (detected < 0) return fail(job, "Language detection", AVERROR_INVALIDDATA);
    if (confidence < 0.63f && job->previous_language[0]) {
        snprintf(language, sizeof(language), "%s", job->previous_language);
    }
    if (!job->recognition || strcmp(job->previous_language, language) != 0) {
        if (job->recognition) {
            tinyasr_file_finish(job->recognition);
            int status = drain_words(job);
            if (status != RECOGNITION_OK) return status;
            tinyasr_file_free(job->recognition);
            job->recognition = NULL;
        }
        if (!select_model(job, language)) return RECOGNITION_ERROR;
        job->offset = (double)(job->trim_start + position) / SAMPLE_RATE;
        job->recognition = tinyasr_file_new(job->model, language, 0, job->error, job->error_size);
        if (!job->recognition) return RECOGNITION_ERROR;
        tinyasr_file_set_context(job->recognition, job->options.glossary, NULL, NULL, 0);
        snprintf(job->previous_language, sizeof(job->previous_language), "%s", language);
    }
    return feed_recognition(job, job->section, count);
}

/* Prefer a pause for language decisions. Consecutive sections in the same language share one ASR
 * stream, so a forced language-check boundary does not split words or reset its context. */
static int feed_sections(Job *job, const float *samples, size_t count) {
    while (count) {
        size_t remaining = STEP - job->section_size % STEP;
        size_t take = remaining < count ? remaining : count;
        memcpy(job->section + job->section_size, samples, take * sizeof(float));
        job->section_size += take;
        samples += take;
        count -= take;
        if (take < remaining) continue;

        float energy = 0;
        for (size_t i = job->section_size - STEP; i < job->section_size; ++i) {
            energy += job->section[i] * job->section[i];
        }
        energy /= STEP;
        job->speech_energy = fmaxf(energy, 0.99f * job->speech_energy);
        if (energy < fmaxf(0.000004f, 0.012f * job->speech_energy)) {
            ++job->quiet_steps;
        } else {
            job->quiet_steps = 0;
        }
        if (job->section_size == MAX_SECTION ||
            (job->section_size >= MIN_SECTION && job->quiet_steps >= 18)) {
            int status = end_section(job, job->section_size);
            if (status != RECOGNITION_OK) return status;
            job->section_size = 0;
            job->quiet_steps = 0;
            job->speech_energy = 0;
        }
    }
    return RECOGNITION_OK;
}

static int inspect_samples(Job *job, const float *samples, int count) {
    double duration = job->duration > 0 ? job->duration : 60;
    for (int i = 0; i < count; ++i) {
        int64_t sample = job->total_samples + i;
        if (!job->duration && sample >= 60 * SAMPLE_RATE) {
            job->reached_end = true;
            break;
        }
        int bin = (int)(sample * (double)WAVE_PEAKS / (duration * SAMPLE_RATE));
        if (bin >= WAVE_PEAKS) bin = WAVE_PEAKS - 1;
        float amplitude = fabsf(samples[i]);
        job->analysis[1] = fmaxf(job->analysis[1], amplitude);
        job->analysis[4 + bin] = fmaxf(job->analysis[4 + bin], amplitude);
        if (amplitude >= 0.995f) job->clipped++;
        job->energy += amplitude * (double)amplitude;
    }
    job->total_samples += count;
    return RECOGNITION_OK;
}

static int accept_audio(Job *job, const float *samples, int count) {
    if (cancelled(job)) return RECOGNITION_CANCELLED;
    if (job->analysis) return inspect_samples(job, samples, count);
    int64_t first = job->decoded_samples;
    job->decoded_samples += count;
    if (job->decoded_samples <= job->trim_start) return RECOGNITION_OK;
    if (job->trim_end && first >= job->trim_end) {
        job->reached_end = true;
        return RECOGNITION_OK;
    }
    if (first < job->trim_start) {
        int skip = (int)(job->trim_start - first);
        samples += skip;
        count -= skip;
        first += skip;
    }
    if (job->trim_end && first + count >= job->trim_end) {
        count = (int)(job->trim_end - first);
        job->reached_end = true;
    }
    job->total_samples += count;
    double seconds = (double)job->total_samples / SAMPLE_RATE;
    if (seconds - job->last_progress >= 0.25) {
        job->last_progress = seconds;
        job->cb.progress(job->cb.context, seconds, job->duration);
    }
    return job->lid ? feed_sections(job, samples, (size_t)count)
                    : feed_recognition(job, samples, (size_t)count);
}

typedef struct {
    SwrContext *resampler;
    AVChannelLayout layout;
    enum AVSampleFormat format;
    int sample_rate;
} AudioConversion;

static int convert(Job *job, SwrContext *resampler, const uint8_t **input, int frames) {
    float output[4096];
    uint8_t *planes[] = {(uint8_t *)output};
    do {
        int count = swr_convert(resampler, planes, 4096, input, frames);
        if (count < 0) return fail(job, "Audio conversion", count);
        if (!count) return RECOGNITION_OK;
        int status = accept_audio(job, output, count);
        if (status != RECOGNITION_OK || count < 4096 || input) return status;
    } while (true);
}

static int convert_frame(Job *job, AudioConversion *conversion, const AVFrame *frame) {
    const AVChannelLayout *layout = &frame->ch_layout;
    if (frame->sample_rate <= 0 || layout->nb_channels <= 0) {
        return fail(job, "Invalid audio format", AVERROR_INVALIDDATA);
    }
    AVChannelLayout inferred = {0};
    if (layout->order == AV_CHANNEL_ORDER_UNSPEC) {
        av_channel_layout_default(&inferred, layout->nb_channels);
        layout = &inferred;
    }
    if (!conversion->resampler || conversion->sample_rate != frame->sample_rate ||
        conversion->format != frame->format || av_channel_layout_compare(&conversion->layout, layout)) {
        if (conversion->resampler) {
            int status = convert(job, conversion->resampler, NULL, 0);
            if (status != RECOGNITION_OK) return status;
            swr_free(&conversion->resampler);
            av_channel_layout_uninit(&conversion->layout);
        }
        conversion->sample_rate = frame->sample_rate;
        conversion->format = frame->format;
        int rc = av_channel_layout_copy(&conversion->layout, layout);
        if (rc < 0) return fail(job, "Audio channel layout", rc);
        AVChannelLayout mono = AV_CHANNEL_LAYOUT_MONO;
        rc = swr_alloc_set_opts2(&conversion->resampler, &mono, AV_SAMPLE_FMT_FLT, SAMPLE_RATE,
                                 &conversion->layout, conversion->format, conversion->sample_rate, 0, NULL);
        if (rc >= 0 && job->options.channel > 0 && layout->nb_channels > 1) {
            if (layout->nb_channels > 64 || job->options.channel > layout->nb_channels) {
                return fail(job, "Audio channel unavailable", AVERROR_INVALIDDATA);
            }
            double mix[64] = {0};
            mix[job->options.channel - 1] = 1;
            rc = swr_set_matrix(conversion->resampler, mix, layout->nb_channels);
        } else if (rc >= 0 && job->options.channel > 0) {
            return fail(job, "Stereo audio required", AVERROR_INVALIDDATA);
        }
        if (rc >= 0) rc = swr_init(conversion->resampler);
        if (rc < 0) return fail(job, "Audio conversion setup", rc);
    }

    /* Leave enough output room for low-rate and large PCM frames without accumulating input in SWR. */
    int capacity = swr_get_out_samples(conversion->resampler, frame->nb_samples);
    if (capacity < 0) return fail(job, "Audio sample count", capacity);
    if (capacity <= 4096) {
        return convert(job, conversion->resampler, (const uint8_t **)frame->extended_data,
                       frame->nb_samples);
    }
    if (capacity > SAMPLE_RATE * 30) return fail(job, "Audio frame too large", AVERROR_INVALIDDATA);
    float *output = av_malloc_array((size_t)capacity, sizeof(float));
    if (!output) return fail(job, "Audio buffer", AVERROR(ENOMEM));
    uint8_t *planes[] = {(uint8_t *)output};
    int count = swr_convert(conversion->resampler, planes, capacity,
                            (const uint8_t **)frame->extended_data, frame->nb_samples);
    int status = count < 0 ? fail(job, "Audio conversion", count) : accept_audio(job, output, count);
    av_free(output);
    return status;
}

static int decode_packets(Job *job, AVCodecContext *codec, AudioConversion *conversion,
                          const AVPacket *packet, AVFrame *frame) {
    int rc = avcodec_send_packet(codec, packet);
    if (rc < 0) return fail(job, "Audio packet", rc);
    while (!cancelled(job)) {
        rc = avcodec_receive_frame(codec, frame);
        if (rc == AVERROR(EAGAIN) || rc == AVERROR_EOF) return RECOGNITION_OK;
        if (rc < 0) return fail(job, "Audio decoding", rc);
        int status = convert_frame(job, conversion, frame);
        av_frame_unref(frame);
        if (status != RECOGNITION_OK) return status;
    }
    return RECOGNITION_CANCELLED;
}

static int interrupt_decode(void *context) {
    return cancelled(context);
}

static int decode_file(Job *job, const char *audio) {
    AVFormatContext *input = avformat_alloc_context();
    AVCodecContext *codec = NULL;
    AVPacket *packet = NULL;
    AVFrame *frame = NULL;
    AudioConversion conversion = {0};
    AVDictionary *options = NULL;
    int status = RECOGNITION_ERROR;
    int rc = AVERROR(ENOMEM);
    const char *operation = "Audio reader";
    const AVCodec *decoder = NULL;
    if (!input) goto cleanup;
    input->interrupt_callback = (AVIOInterruptCB){interrupt_decode, job};
    av_dict_set(&options, "protocol_whitelist", "file", 0);
    rc = avformat_open_input(&input, audio, NULL, &options);
    if (rc < 0) goto cleanup;
    operation = "Audio stream";
    rc = avformat_find_stream_info(input, NULL);
    if (rc < 0) goto cleanup;
    int track = av_find_best_stream(input, AVMEDIA_TYPE_AUDIO, -1, -1, &decoder, 0);
    rc = track;
    if (track < 0) goto cleanup;
    AVStream *stream = input->streams[track];
    if (stream->duration > 0) {
        job->duration = stream->duration * av_q2d(stream->time_base);
    } else if (input->duration > 0) {
        job->duration = (double)input->duration / AV_TIME_BASE;
    }
    if (job->trim_end) {
        double until = (double)job->trim_end / SAMPLE_RATE;
        if (!job->duration || job->duration > until) job->duration = until;
    }
    if (job->duration > 0) job->duration = fmax(0, job->duration - job->offset);
    codec = avcodec_alloc_context3(decoder);
    packet = av_packet_alloc();
    frame = av_frame_alloc();
    operation = "Audio decoder";
    rc = AVERROR(ENOMEM);
    if (!codec || !packet || !frame) goto cleanup;
    rc = avcodec_parameters_to_context(codec, stream->codecpar);
    if (rc < 0) goto cleanup;
    rc = avcodec_open2(codec, decoder, NULL);
    if (rc < 0) goto cleanup;
    operation = "Reading audio";
    while (!cancelled(job) && !job->reached_end && (rc = av_read_frame(input, packet)) >= 0) {
        if (packet->stream_index == track) {
            status = decode_packets(job, codec, &conversion, packet, frame);
        }
        av_packet_unref(packet);
        if (status == RECOGNITION_CANCELLED || (status == RECOGNITION_ERROR && job->error[0])) {
            goto cleanup;
        }
    }
    if (cancelled(job) || (!job->reached_end && rc != AVERROR_EOF)) goto cleanup;
    status = job->reached_end ? RECOGNITION_OK : decode_packets(job, codec, &conversion, NULL, frame);
    if (status == RECOGNITION_OK && !job->reached_end && conversion.resampler) {
        status = convert(job, conversion.resampler, NULL, 0);
    }
    if (status == RECOGNITION_OK && job->total_samples == 0) {
        status = fail(job, "Empty audio stream", AVERROR_INVALIDDATA);
    }
    if (status == RECOGNITION_OK && job->lid) status = end_section(job, job->section_size);
    if (status == RECOGNITION_OK && job->recognition) {
        tinyasr_file_finish(job->recognition);
        status = drain_words(job);
    }
    rc = 0;

cleanup:
    av_dict_free(&options);
    av_frame_free(&frame);
    av_packet_free(&packet);
    avcodec_free_context(&codec);
    avformat_close_input(&input);
    swr_free(&conversion.resampler);
    av_channel_layout_uninit(&conversion.layout);
    if (cancelled(job)) return RECOGNITION_CANCELLED;
    return rc < 0 && rc != AVERROR_EOF && !job->error[0] ? fail(job, operation, rc) : status;
}

int inspect_audio(const char *audio, float result[WAVE_PEAKS + 4],
                  RecognitionCallbacks callbacks, char *error, unsigned error_size) {
    Job job = {.cb = callbacks, .analysis = result, .error = error, .error_size = error_size};
    memset(result, 0, (WAVE_PEAKS + 4) * sizeof(float));
    error[0] = '\0';
    int status = decode_file(&job, audio);
    if (status == RECOGNITION_OK && job.total_samples > 0) {
        result[0] = (float)(job.duration > 0 ? job.duration : (double)job.total_samples / SAMPLE_RATE);
        result[2] = (float)((double)job.clipped / job.total_samples);
        result[3] = (float)sqrt(job.energy / job.total_samples);
    }
    return status;
}

int recognize_file(const char *audio, const char *model, const char *vad, const char *lid,
                   const char *language, RecognitionOptions options, RecognitionCallbacks callbacks, char *error, unsigned error_size) {
    Job job = {.cb = callbacks, .language = language, .base_model = model, .vad = vad,
               .options = options, .error = error, .error_size = error_size};
    job.trim_start = (int64_t)(options.start * SAMPLE_RATE);
    job.trim_end = (int64_t)(options.end * SAMPLE_RATE);
    job.offset = (double)job.trim_start / SAMPLE_RATE;
    error[0] = '\0';
    if (cancelled(&job)) return RECOGNITION_CANCELLED;
    int status = RECOGNITION_ERROR;
    if (strcmp(job.language, "auto") == 0) {
        job.lid = load_language_model(lid, vad);
        job.section = malloc(MAX_SECTION * sizeof(float));
        if (!job.lid || !job.section) {
            snprintf(error, error_size, "Language detection model could not be loaded");
            goto cleanup;
        }
    } else {
        if (!select_model(&job, language)) goto cleanup;
        job.recognition = tinyasr_file_new(job.model, job.language, 0, error, error_size);
        if (!job.recognition) goto cleanup;
        tinyasr_file_set_context(job.recognition, options.glossary, NULL, NULL, 0);
    }
    status = decode_file(&job, audio);

cleanup:
    tinyasr_file_free(job.recognition);
    tinylid_free(job.lid);
    tinyasr_free(job.model);
    free(job.section);
    return status;
}

enum { LANGUAGE_WINDOW = SAMPLE_RATE * 4 };

static bool live_words(Job *job, const char *events) {
    return !cancelled(job) && (!events || strcmp(events, "[]") == 0 ||
                              job->cb.words(job->cb.context, events, job->offset));
}

int recognize_live(const char *model, const char *vad, const char *lid, const char *language,
                   RecognitionOptions options, LiveReader read, RecognitionCallbacks callbacks, char *error, unsigned error_size) {
    Job job = {.cb = callbacks, .base_model = model, .vad = vad, .options = options,
               .error = error, .error_size = error_size};
    error[0] = '\0';
    if (cancelled(&job)) return RECOGNITION_CANCELLED;

    tinyasr_session *session = NULL;
    size_t used = 0;
    size_t quiet_samples = 0;
    int64_t position = 0;
    int status = RECOGNITION_ERROR;

    if (!strcmp(language, "auto")) {
        job.lid = load_language_model(lid, vad);
        job.section = malloc(LANGUAGE_WINDOW * sizeof(float));
        if (!job.lid || !job.section) {
            snprintf(error, error_size, "Language detection model could not be loaded");
            goto cleanup;
        }
    } else {
        if (!select_model(&job, language)) goto cleanup;
        session = tinyasr_session_new(job.model, language, NULL, 0, 0, error, error_size);
        if (!session) goto cleanup;
        tinyasr_session_set_context(session, options.glossary, NULL, NULL, 0);
    }

    while (!cancelled(&job)) {
        float samples[LIVE_CHUNK_SAMPLES];
        int count = read(job.cb.context, samples, LIVE_CHUNK_SAMPLES);
        if (count < 0 || count > LIVE_CHUNK_SAMPLES) {
            snprintf(error, error_size, "Microphone read failed");
            goto cleanup;
        }
        position += count;
        if (session && count > 0) {
            if (!live_words(&job, tinyasr_session_push(session, samples, (size_t)count))) break;
            if (job.lid) {
                double energy = 0;
                for (int i = 0; i < count; ++i) energy += samples[i] * samples[i];
                float mean = (float)(energy / count);
                job.speech_energy = fmaxf(mean, job.speech_energy * 0.995f);
                quiet_samples = mean < fmaxf(1e-8f, job.speech_energy * 0.015f)
                        ? quiet_samples + (size_t)count : 0;
                if (quiet_samples >= SAMPLE_RATE * 2) {
                    if (!live_words(&job, tinyasr_session_finish(session))) break;
                    tinyasr_session_free(session);
                    session = NULL;
                    used = 0;
                    quiet_samples = 0;
                }
            }
        } else if (!session) {
            size_t remaining = LANGUAGE_WINDOW - used;
            size_t copied = (size_t)count < remaining ? (size_t)count : remaining;
            memcpy(job.section + used, samples, copied * sizeof(float));
            used += copied;
            if (used > 0 && (used == LANGUAGE_WINDOW || count == 0)) {
                char detected[32];
                int found = tinylid_detect(job.lid, job.section, used, options.candidates, detected,
                                           sizeof(detected), NULL);
                if (found < 0) {
                    snprintf(error, error_size, "Language detection failed");
                    goto cleanup;
                }
                if (found == 1) {
                    if (!select_model(&job, detected)) goto cleanup;
                    job.offset = (double)(position - (int64_t)used - (count - (int64_t)copied)) / SAMPLE_RATE;
                    session = tinyasr_session_new(job.model, detected, NULL, 0, 0, error, error_size);
                    if (!session) goto cleanup;
                    tinyasr_session_set_context(session, options.glossary, NULL, NULL, 0);
                    if (!live_words(&job, tinyasr_session_push(session, job.section, used))) break;
                    size_t extra = (size_t)count - copied;
                    if (extra && !live_words(&job, tinyasr_session_push(session, samples + copied, extra))) break;
                } else if (count > 0) {
                    /* Retain a little audio across windows so a boundary does not hide a short utterance. */
                    used = SAMPLE_RATE / 2;
                    memmove(job.section, job.section + LANGUAGE_WINDOW - used, used * sizeof(float));
                    size_t extra = (size_t)count - copied;
                    memcpy(job.section + used, samples + copied, extra * sizeof(float));
                    used += extra;
                }
            }
        }
        if (count == 0) {
            if (!session || live_words(&job, tinyasr_session_finish(session))) status = RECOGNITION_OK;
            else status = RECOGNITION_CANCELLED;
            goto cleanup;
        }
    }
    status = RECOGNITION_CANCELLED;

cleanup:
    tinyasr_session_free(session);
    tinylid_free(job.lid);
    tinyasr_free(job.model);
    free(job.section);
    return status;
}
