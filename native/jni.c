#include <jni.h>
#include <limits.h>
#include <string.h>
#include "engine.h"

typedef struct {
    JNIEnv *env;
    jobject listener;
    jmethodID cancelled;
    jmethodID words;
    jmethodID progress;
    jmethodID read;
    jshortArray samples;
} Listener;

static bool is_cancelled(void *context) {
    Listener *listener = context;
    JNIEnv *env = listener->env;
    if ((*env)->ExceptionCheck(env)) return true;
    jboolean stopped = (*env)->CallBooleanMethod(env, listener->listener, listener->cancelled);
    return (*env)->ExceptionCheck(env) || stopped;
}

static bool send_words(void *context, const char *json) {
    Listener *listener = context;
    JNIEnv *env = listener->env;
    size_t size = strlen(json);
    if (size > INT_MAX) return false;
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize)size);
    if (!bytes) return false;
    (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)size, (const jbyte *)json);
    if (!(*env)->ExceptionCheck(env)) {
        (*env)->CallVoidMethod(env, listener->listener, listener->words, bytes);
    }
    bool failed = (*env)->ExceptionCheck(env);
    (*env)->DeleteLocalRef(env, bytes);
    return !failed && !is_cancelled(context);
}

static void send_progress(void *context, double seconds, double duration) {
    Listener *listener = context;
    JNIEnv *env = listener->env;
    (*env)->CallVoidMethod(env, listener->listener, listener->progress, seconds, duration);
    (*env)->ExceptionCheck(env);
}

static int read_microphone(void *context, float *output, int capacity) {
    Listener *listener = context;
    JNIEnv *env = listener->env;
    if (capacity > LIVE_CHUNK_SAMPLES) return -1;
    jint count = (*env)->CallIntMethod(env, listener->listener, listener->read, listener->samples);
    if ((*env)->ExceptionCheck(env) || count > capacity) return -1;
    if (count <= 0) return count;
    jshort input[LIVE_CHUNK_SAMPLES];
    (*env)->GetShortArrayRegion(env, listener->samples, 0, count, input);
    if ((*env)->ExceptionCheck(env)) return -1;
    for (int i = 0; i < count; ++i) output[i] = input[i] / 32768.0f;
    return count;
}

JNIEXPORT jint JNICALL Java_app_negaresh_Transcriber_runNative(
        JNIEnv *env, jclass unused, jstring audio, jstring model, jstring vad, jstring lid,
        jstring language, jboolean live, jobject callback) {
    (void)unused;
    jclass type = (*env)->GetObjectClass(env, callback);
    if (!type) return RECOGNITION_ERROR;
    Listener listener = {.env = env, .listener = callback};
    listener.cancelled = (*env)->GetMethodID(env, type, "isCancelled", "()Z");
    if (!listener.cancelled) return RECOGNITION_ERROR;
    listener.words = (*env)->GetMethodID(env, type, "onWords", "([B)V");
    if (!listener.words) return RECOGNITION_ERROR;
    if (live) {
        listener.read = (*env)->GetMethodID(env, type, "readSamples", "([S)I");
        if (!listener.read) return RECOGNITION_ERROR;
        listener.samples = (*env)->NewShortArray(env, LIVE_CHUNK_SAMPLES);
        if (!listener.samples) return RECOGNITION_ERROR;
    } else {
        listener.progress = (*env)->GetMethodID(env, type, "onProgress", "(DD)V");
        if (!listener.progress) return RECOGNITION_ERROR;
    }

    jstring strings[] = {audio, model, vad, lid, language};
    const char *paths[5] = {0};
    int status = RECOGNITION_ERROR;
    char error[512] = {0};
    for (unsigned i = 0; i < 5; ++i) {
        paths[i] = (*env)->GetStringUTFChars(env, strings[i], NULL);
        if (!paths[i]) goto cleanup;
    }
    RecognitionCallbacks callbacks = {&listener, is_cancelled, send_words, send_progress};
    status = live
        ? recognize_live(paths[1], paths[2], paths[3], paths[4], read_microphone,
                         callbacks, error, sizeof(error))
        : recognize_file(paths[0], paths[1], paths[2], paths[3], paths[4],
                         callbacks, error, sizeof(error));
cleanup:
    for (unsigned i = 0; i < 5; ++i) {
        if (paths[i]) (*env)->ReleaseStringUTFChars(env, strings[i], paths[i]);
    }
    if (status == RECOGNITION_ERROR && !(*env)->ExceptionCheck(env)) {
        jclass exception = (*env)->FindClass(env, "java/io/IOException");
        if (exception) {
            (*env)->ThrowNew(env, exception, error[0] ? error : "Audio could not be read");
        }
    }
    return status;
}
