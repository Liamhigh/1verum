// JNI bridge to llama.cpp for one shared on-device model
// (ON_DEVICE_LLM_ARCHITECTURE.md). The same handle serves extraction, narration,
// and chat; Kotlin serializes generation on that handle. The work is in
// voinference_core.cpp.
//
// Text crosses as UTF-8 bytes. JNI's own string calls use a modified UTF-8 that
// garbles emoji going in and can end the app on a cut-off character coming out.

#include <jni.h>
#include <android/log.h>
#include <mutex>
#include <string>
#include <vector>

#include "ggml-backend.h"
#include "voinference_core.h"

#define LOG_TAG "VoInference"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::once_flag g_backendInitFlag;

// Picks, from the processor builds shipped in the app, the best one this phone can run.
void ensureBackendInit(const std::string & libraryDir) {
    std::call_once(g_backendInitFlag, [&] {
        ggml_backend_load_all_from_path(libraryDir.c_str());
        // If the libraries were not unpacked as files, the system can still find one by name.
        if (ggml_backend_dev_count() == 0) ggml_backend_load("libggml-cpu-android_armv8.2_1.so");
        if (ggml_backend_dev_count() == 0) ggml_backend_load("libggml-cpu-android_armv8.0_1.so");
        llama_backend_init();
        for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
            LOGI("Processor build: %s", ggml_backend_dev_description(ggml_backend_dev_get(i)));
        }
        LOGI("%s", llama_print_system_info());
    });
}

std::string toStd(JNIEnv * env, jbyteArray bytes) {
    std::string text(static_cast<size_t>(env->GetArrayLength(bytes)), '\0');
    env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(text.size()), reinterpret_cast<jbyte *>(&text[0]));
    return text;
}

vo::Session * session(jlong handle) { return reinterpret_cast<vo::Session *>(handle); }

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_verumomnis_forensic_engine_llm_LlamaBridge_nativeLoadModel(
        JNIEnv * env, jobject /*thiz*/, jbyteArray jModelPath, jint nCtx, jint nGpuLayers, jbyteArray jLibraryDir,
        jbyteArray jKeepPath) {
    ensureBackendInit(toStd(env, jLibraryDir));
    const std::string path = toStd(env, jModelPath);
    std::string error;
    vo::Session * loaded = vo::Session::load(path, nCtx, nGpuLayers, error, toStd(env, jKeepPath));
    if (loaded == nullptr) LOGE("%s", error.c_str());
    else LOGI("Loaded model %s (n_ctx=%d)", path.c_str(), nCtx);
    return reinterpret_cast<jlong>(loaded);
}

/** The answer as UTF-8 bytes, or null when nothing was generated (failed, too long, or stopped). */
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_verumomnis_forensic_engine_llm_LlamaBridge_nativeGenerate(
        JNIEnv * env, jobject /*thiz*/, jlong handle, jbyteArray jPrompt, jintArray jCuts, jint maxTokens) {
    if (handle == 0) return nullptr;
    std::vector<jint> raw(static_cast<size_t>(env->GetArrayLength(jCuts)));
    env->GetIntArrayRegion(jCuts, 0, static_cast<jsize>(raw.size()), raw.data());
    std::string out;
    if (!session(handle)->generate(toStd(env, jPrompt), std::vector<size_t>(raw.begin(), raw.end()), maxTokens, out)) {
        LOGE("Generation gave nothing: %s", out.c_str());
        return nullptr;
    }
    jbyteArray result = env->NewByteArray(static_cast<jsize>(out.size()));
    if (result != nullptr) {
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(out.size()), reinterpret_cast<const jbyte *>(out.data()));
    }
    return result;
}

/** See GenerationProgress: the first four are of the running call, the rest since the model was loaded. */
extern "C" JNIEXPORT jintArray JNICALL
Java_com_verumomnis_forensic_engine_llm_LlamaBridge_nativeProgress(JNIEnv * env, jobject /*thiz*/, jlong handle) {
    jint values[9] = {0};
    if (handle != 0) {
        values[0] = session(handle)->promptTokensRead;
        values[1] = session(handle)->promptTokensTotal;
        values[2] = session(handle)->tokensWritten;
        values[3] = session(handle)->promptTokensKept;
        values[4] = session(handle)->millisOnGoverningText;
        values[5] = session(handle)->allRead;
        values[6] = session(handle)->allReadMillis;
        values[7] = session(handle)->allWritten;
        values[8] = session(handle)->allWrittenMillis;
    }
    jintArray result = env->NewIntArray(9);
    if (result != nullptr) env->SetIntArrayRegion(result, 0, 9, values);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_verumomnis_forensic_engine_llm_LlamaBridge_nativeStop(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle, jboolean stop) {
    if (handle != 0) session(handle)->stop(stop == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_verumomnis_forensic_engine_llm_LlamaBridge_nativeFree(JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    delete session(handle);
}
