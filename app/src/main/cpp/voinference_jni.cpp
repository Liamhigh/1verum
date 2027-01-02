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

jbyteArray toBytes(JNIEnv * env, const std::string & text) {
    jbyteArray result = env->NewByteArray(static_cast<jsize>(text.size()));
    if (result != nullptr) {
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(text.size()), reinterpret_cast<const jbyte *>(text.data()));
    }
    return result;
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
    return toBytes(env, out);
}

/** Reads the prompt for a form that the calls below fill in; see Session::begin. */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_verumomnis_forensic_engine_llm_LlamaBridge_nativeBegin(
        JNIEnv * env, jobject /*thiz*/, jlong handle, jbyteArray jPrompt, jintArray jCuts, jint maxTokens) {
    if (handle == 0) return JNI_FALSE;
    std::vector<jint> raw(static_cast<size_t>(env->GetArrayLength(jCuts)));
    env->GetIntArrayRegion(jCuts, 0, static_cast<jsize>(raw.size()), raw.data());
    std::string error;
    const bool ok = session(handle)->begin(toStd(env, jPrompt), std::vector<size_t>(raw.begin(), raw.end()), maxTokens, error);
    if (!ok) LOGE("The form could not be begun: %s", error.c_str());
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_verumomnis_forensic_engine_llm_LlamaBridge_nativeAdd(JNIEnv * env, jobject /*thiz*/, jlong handle, jbyteArray jText) {
    return handle != 0 && session(handle)->add(toStd(env, jText)) ? JNI_TRUE : JNI_FALSE;
}

/** What the model wrote, as UTF-8 bytes, or null when nothing more can come. */
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_verumomnis_forensic_engine_llm_LlamaBridge_nativeWrite(JNIEnv * env, jobject /*thiz*/, jlong handle, jint maxTokens) {
    std::string out;
    if (handle == 0 || !session(handle)->write(maxTokens, out)) return nullptr;
    return toBytes(env, out);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_verumomnis_forensic_engine_llm_LlamaBridge_nativeChoose(JNIEnv * env, jobject /*thiz*/, jlong handle, jobjectArray jOptions) {
    if (handle == 0) return -1;
    std::vector<std::string> options;
    for (jsize i = 0; i < env->GetArrayLength(jOptions); i++) {
        auto option = static_cast<jbyteArray>(env->GetObjectArrayElement(jOptions, i));
        options.push_back(toStd(env, option));
        env->DeleteLocalRef(option);
    }
    return session(handle)->choose(options);
}

/** Loads the part of the model that sees, from its own file; see Session::openPictures. */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_verumomnis_forensic_engine_llm_LlamaBridge_nativeOpenPictures(JNIEnv * env, jobject /*thiz*/, jlong handle, jbyteArray jPath) {
    std::string error;
    const bool ok = handle != 0 && session(handle)->openPictures(toStd(env, jPath), error);
    if (!ok) LOGE("Pictures: %s", error.c_str());
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_verumomnis_forensic_engine_llm_LlamaBridge_nativeClosePictures(JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    if (handle != 0) session(handle)->closePictures();
}

/** [jRgb] holds three bytes for each point of the picture. The answer is then taken as from a form. */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_verumomnis_forensic_engine_llm_LlamaBridge_nativeLook(
        JNIEnv * env, jobject /*thiz*/, jlong handle, jbyteArray jRgb, jint width, jint height, jbyteArray jQuestion, jint maxTokens) {
    if (handle == 0 || width <= 0 || height <= 0 || env->GetArrayLength(jRgb) != static_cast<jlong>(width) * height * 3) return JNI_FALSE;
    const std::string rgb = toStd(env, jRgb);
    std::string error;
    const bool ok = session(handle)->look(
            reinterpret_cast<const uint8_t *>(rgb.data()), static_cast<uint32_t>(width), static_cast<uint32_t>(height),
            toStd(env, jQuestion), maxTokens, error);
    if (!ok) LOGE("Pictures: %s", error.c_str());
    return ok ? JNI_TRUE : JNI_FALSE;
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
