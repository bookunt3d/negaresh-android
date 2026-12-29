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

typedef struct {
    RecognitionCallbacks cb;
    tinyasr_models *model;
    tinyasr_file *recognition;
    TinylidModel *lid;
    const char *language;
    char previous_language[8];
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
    tinylid_set_threads(lid, 2);
    return lid;
}

static int drain_words(Job *job) {
    while (!cancelled(job)) {
        const char *words = tinyasr_file_next(job->recognition);
        if (!words) return RECOGNITION_OK;
        if (!job->cb.words(job->cb.context, words)) break;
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

static int end_section(Job *job, size_t count) {
    if (!count) return RECOGNITION_OK;
    if (cancelled(job)) return RECOGNITION_CANCELLED;
    char language[32];
    float confidence = 0;
    int detected = tinylid_detect(job->lid, job->section, count, "fa,en",
                                  language, sizeof(language), &confidence);
    if (detected == 0) return RECOGNITION_OK; /* Silero detected no speech. */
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
        }
        job->recognition = tinyasr_file_new(job->model, language, 0, job->error, job->error_size);
        if (!job->recognition) return RECOGNITION_ERROR;
        memcpy(job->previous_language, language, 3); /* Only fa and en are candidates. */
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

static int accept_audio(Job *job, const float *samples, int count) {
    if (cancelled(job)) return RECOGNITION_CANCELLED;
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
    while (!cancelled(job) && (rc = av_read_frame(input, packet)) >= 0) {
        if (packet->stream_index == track) {
            status = decode_packets(job, codec, &conversion, packet, frame);
        }
        av_packet_unref(packet);
        if (status == RECOGNITION_CANCELLED || (status == RECOGNITION_ERROR && job->error[0])) {
            goto cleanup;
        }
    }
    if (cancelled(job) || rc != AVERROR_EOF) goto cleanup;
    status = decode_packets(job, codec, &conversion, NULL, frame);
    if (status == RECOGNITION_OK && conversion.resampler) {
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

int recognize_file(const char *audio, const char *model, const char *vad, const char *lid,
                   const char *language, RecognitionCallbacks callbacks, char *error, unsigned error_size) {
    Job job = {.cb = callbacks, .language = language, .error = error, .error_size = error_size};
    error[0] = '\0';
    if (cancelled(&job)) return RECOGNITION_CANCELLED;
    job.model = tinyasr_load_file(model, vad, error, error_size);
    if (!job.model) return RECOGNITION_ERROR;
    tinyasr_set_threads(job.model, 2);
    int status = RECOGNITION_ERROR;
    if (strcmp(job.language, "auto") == 0) {
        job.lid = load_language_model(lid, vad);
        job.section = malloc(MAX_SECTION * sizeof(float));
        if (!job.lid || !job.section) {
            snprintf(error, error_size, "Language detection model could not be loaded");
            goto cleanup;
        }
    } else {
        job.recognition = tinyasr_file_new(job.model, job.language, 0, error, error_size);
        if (!job.recognition) goto cleanup;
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
                              job->cb.words(job->cb.context, events));
}

int recognize_live(const char *model, const char *vad, const char *lid, const char *language,
                   LiveReader read, RecognitionCallbacks callbacks, char *error, unsigned error_size) {
    Job job = {.cb = callbacks, .error = error, .error_size = error_size};
    error[0] = '\0';
    if (cancelled(&job)) return RECOGNITION_CANCELLED;
    job.model = tinyasr_load_file(model, vad, error, error_size);
    if (!job.model) return RECOGNITION_ERROR;
    tinyasr_set_threads(job.model, 2);

    tinyasr_session *session = NULL;
    size_t used = 0;
    int status = RECOGNITION_ERROR;

    if (!strcmp(language, "auto")) {
        job.lid = load_language_model(lid, vad);
        job.section = malloc(LANGUAGE_WINDOW * sizeof(float));
        if (!job.lid || !job.section) {
            snprintf(error, error_size, "Language detection model could not be loaded");
            goto cleanup;
        }
    } else {
        session = tinyasr_session_new(job.model, language, NULL, 0, 0, error, error_size);
        if (!session) goto cleanup;
    }

    while (!cancelled(&job)) {
        float samples[LIVE_CHUNK_SAMPLES];
        int count = read(job.cb.context, samples, LIVE_CHUNK_SAMPLES);
        if (count < 0 || count > LIVE_CHUNK_SAMPLES) {
            snprintf(error, error_size, "Microphone read failed");
            goto cleanup;
        }
        if (session && count > 0) {
            if (!live_words(&job, tinyasr_session_push(session, samples, (size_t)count))) break;
        } else if (!session) {
            size_t remaining = LANGUAGE_WINDOW - used;
            size_t copied = (size_t)count < remaining ? (size_t)count : remaining;
            memcpy(job.section + used, samples, copied * sizeof(float));
            used += copied;
            if (used > 0 && (used == LANGUAGE_WINDOW || count == 0)) {
                char detected[32];
                int found = tinylid_detect(job.lid, job.section, used, "fa,en", detected,
                                           sizeof(detected), NULL);
                if (found < 0) {
                    snprintf(error, error_size, "Language detection failed");
                    goto cleanup;
                }
                if (found == 1) {
                    session = tinyasr_session_new(job.model, detected, NULL, 0, 0, error, error_size);
                    if (!session) goto cleanup;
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
