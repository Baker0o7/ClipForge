#include <jni.h>
#include <atomic>
#include <string>
#include "whisper.h"

static std::atomic<int> progress{0};
static std::atomic<bool> stop{false};

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_baker_clipforge_Whisper_load(JNIEnv *env, jobject, jstring path) {
    const char *file = env->GetStringUTFChars(path, nullptr);
    whisper_context_params params = whisper_context_default_params();
    params.use_gpu = false;
    whisper_context *context = whisper_init_from_file_with_params(file, params);
    env->ReleaseStringUTFChars(path, file);
    stop = false;
    return reinterpret_cast<jlong>(context);
}

JNIEXPORT void JNICALL
Java_com_baker_clipforge_Whisper_free(JNIEnv *, jobject, jlong handle) {
    whisper_free(reinterpret_cast<whisper_context *>(handle));
}

JNIEXPORT jint JNICALL
Java_com_baker_clipforge_Whisper_progress(JNIEnv *, jobject) { return progress; }

JNIEXPORT void JNICALL
Java_com_baker_clipforge_Whisper_cancel(JNIEnv *, jobject) { stop = true; }

// One line per word (per phrase when translating): start and end in milliseconds, then the word. Returned as raw UTF-8 bytes
// because JNI strings cannot safely carry every character. Null if recognition failed.
JNIEXPORT jbyteArray JNICALL
Java_com_baker_clipforge_Whisper_transcribe(
        JNIEnv *env, jobject, jlong handle, jfloatArray audio, jstring language, jboolean translate, jint threads) {
    whisper_context *context = reinterpret_cast<whisper_context *>(handle);
    const char *code = env->GetStringUTFChars(language, nullptr);

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.n_threads = threads;
    params.language = code;
    params.translate = translate;
    params.no_context = true;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_timestamps = false;
    params.suppress_nst = true;
    // A segment length of one, split between words, gives a timestamp for every word. Translated
    // words have no reliable times of their own, so a translation comes back a phrase at a time.
    if (!translate) {
        params.token_timestamps = true;
        params.max_len = 1;
        params.split_on_word = true;
    }
    params.progress_callback = [](whisper_context *, whisper_state *, int percent, void *) {
        progress = percent;
    };
    params.abort_callback = [](void *) -> bool { return stop; };

    progress = 0;
    jsize length = env->GetArrayLength(audio);
    jfloat *samples = env->GetFloatArrayElements(audio, nullptr);
    int failed = whisper_full(context, params, samples, length);
    env->ReleaseFloatArrayElements(audio, samples, JNI_ABORT);
    env->ReleaseStringUTFChars(language, code);
    if (failed) return nullptr;

    std::string out;
    for (int i = 0; i < whisper_full_n_segments(context); i++) {
        std::string word = whisper_full_get_segment_text(context, i);
        for (char &c : word) if (c == '\n' || c == '\t') c = ' ';
        // Times come in hundredths of a second.
        out += std::to_string(whisper_full_get_segment_t0(context, i) * 10) + '\t' +
               std::to_string(whisper_full_get_segment_t1(context, i) * 10) + '\t' + word + '\n';
    }
    jbyteArray result = env->NewByteArray(static_cast<jsize>(out.size()));
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(out.size()),
                            reinterpret_cast<const jbyte *>(out.data()));
    return result;
}

}
