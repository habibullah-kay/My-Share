// JNI bridge: com.habibitservice.myshare.NativeTransfer <-> C++ engine.
// Callbacks fire on native worker threads; each callback attaches the
// thread to the JVM, calls Kotlin, and detaches. Nothing is swallowed:
// a missing method or a Kotlin exception is reported through onLog
// when possible and always clears the pending JNI exception.
#include <jni.h>

#include <mutex>
#include <string>
#include <vector>

#include "myshare/engine.h"

namespace {

myshare::Control g_control;
JavaVM* g_vm = nullptr;

struct CallbackRef {
    jobject global = nullptr;
    jmethodID progress = nullptr;
    jmethodID log = nullptr;
    jmethodID manifest = nullptr;
};

std::string toStd(JNIEnv* env, jstring s) {
    if (!s) return "";
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}

struct Attached {
    JNIEnv* env = nullptr;
    bool detach = false;
    explicit Attached(JavaVM* vm) {
        if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) !=
            JNI_OK) {
            if (vm->AttachCurrentThread(&env, nullptr) == JNI_OK)
                detach = true;
            else
                env = nullptr;
        }
    }
    ~Attached() {
        if (env && env->ExceptionCheck()) env->ExceptionClear();
        if (detach) g_vm->DetachCurrentThread();
    }
};

CallbackRef makeCallback(JNIEnv* env, jobject callback, std::string& error) {
    CallbackRef ref;
    if (!callback) { error = "no callback"; return ref; }
    ref.global = env->NewGlobalRef(callback);
    jclass cls = env->GetObjectClass(callback);
    ref.progress = env->GetMethodID(cls, "onProgress", "(IJJJJJ)V");
    ref.log = env->GetMethodID(cls, "onLog", "(Ljava/lang/String;)V");
    ref.manifest = env->GetMethodID(
        cls, "onManifest", "([Ljava/lang/String;[J)Z");
    env->DeleteLocalRef(cls);
    if (!ref.progress || !ref.log || !ref.manifest) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        error = "callback methods not found";
    }
    return ref;
}

void freeCallback(JNIEnv* env, CallbackRef& ref) {
    if (ref.global) env->DeleteGlobalRef(ref.global);
    ref.global = nullptr;
}

myshare::ProgressFn progressFn(CallbackRef ref) {
    return [ref](const myshare::Progress& p) {
        Attached att(g_vm);
        if (!att.env || !ref.global || !ref.progress) return;
        att.env->CallVoidMethod(
            ref.global, ref.progress, jint(p.fileIndex),
            jlong(p.fileDone), jlong(p.fileTotal),
            jlong(p.overallDone), jlong(p.overallTotal),
            jlong(p.resumedBytes));
    };
}

myshare::LogFn logFn(CallbackRef ref) {
    return [ref](const std::string& message) {
        Attached att(g_vm);
        if (!att.env || !ref.global || !ref.log) return;
        jstring text = att.env->NewStringUTF(message.c_str());
        att.env->CallVoidMethod(ref.global, ref.log, text);
        att.env->DeleteLocalRef(text);
    };
}

myshare::ManifestFn manifestFn(CallbackRef ref) {
    return [ref](const std::vector<myshare::FileSpec>& files) {
        Attached att(g_vm);
        if (!att.env || !ref.global || !ref.manifest) return false;
        JNIEnv* env = att.env;
        jclass stringCls = env->FindClass("java/lang/String");
        jobjectArray names = env->NewObjectArray(
            jsize(files.size()), stringCls, nullptr);
        jlongArray sizes = env->NewLongArray(jsize(files.size()));
        if (!names || !sizes) return false;
        std::vector<jlong> sizeData;
        sizeData.reserve(files.size());
        for (size_t i = 0; i < files.size(); i++) {
            jstring name = env->NewStringUTF(files[i].name.c_str());
            env->SetObjectArrayElement(names, jsize(i), name);
            env->DeleteLocalRef(name);
            sizeData.push_back(jlong(files[i].size));
        }
        env->SetLongArrayRegion(sizes, 0, jsize(files.size()),
                                sizeData.data());
        jboolean ok = env->CallBooleanMethod(
            ref.global, ref.manifest, names, sizes);
        env->DeleteLocalRef(names);
        env->DeleteLocalRef(sizes);
        env->DeleteLocalRef(stringCls);
        return ok == JNI_TRUE;
    };
}

jstring resultString(JNIEnv* env, const myshare::Result& r) {
    return env->NewStringUTF(r.ok ? "" : r.error.c_str());
}

} // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    g_vm = vm;
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_habibitservice_myshare_NativeTransfer_nativeSend(
    JNIEnv* env, jobject, jint controlFd, jstring host, jstring token,
    jobjectArray paths, jobjectArray names, jlongArray sizes,
    jlongArray modifiedMs, jint streams, jint protocolVersion,
    jobject callback) {
    std::string error;
    CallbackRef ref = makeCallback(env, callback, error);
    if (!error.empty()) return env->NewStringUTF(error.c_str());
    jsize count = env->GetArrayLength(paths);
    std::vector<myshare::FileSpec> files;
    jlong* sizeData = env->GetLongArrayElements(sizes, nullptr);
    jlong* modData = env->GetLongArrayElements(modifiedMs, nullptr);
    for (jsize i = 0; i < count; i++) {
        myshare::FileSpec f;
        auto path = jstring(env->GetObjectArrayElement(paths, i));
        auto name = jstring(env->GetObjectArrayElement(names, i));
        f.path = toStd(env, path);
        f.name = toStd(env, name);
        f.size = uint64_t(sizeData[i]);
        f.modifiedMs = int64_t(modData[i]);
        env->DeleteLocalRef(path);
        env->DeleteLocalRef(name);
        files.push_back(f);
    }
    env->ReleaseLongArrayElements(sizes, sizeData, JNI_ABORT);
    env->ReleaseLongArrayElements(modifiedMs, modData, JNI_ABORT);
    myshare::Options options;
    options.streams = streams;
    options.protocolVersion = protocolVersion;
    g_control.cancelled.store(false);
    g_control.paused.store(false);
    myshare::Result r = myshare::sendFiles(
        controlFd, toStd(env, host), toStd(env, token), files, options,
        g_control, progressFn(ref), logFn(ref));
    freeCallback(env, ref);
    return resultString(env, r);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_habibitservice_myshare_NativeTransfer_nativeReceive(
    JNIEnv* env, jobject, jint controlFd, jstring token,
    jstring saveDir, jint streams, jobject callback) {
    std::string error;
    CallbackRef ref = makeCallback(env, callback, error);
    if (!error.empty()) return env->NewStringUTF(error.c_str());
    myshare::Options options;
    options.streams = streams;
    g_control.cancelled.store(false);
    g_control.paused.store(false);
    myshare::Result r = myshare::receiveFiles(
        controlFd, toStd(env, token), toStd(env, saveDir), options,
        g_control, progressFn(ref), logFn(ref), manifestFn(ref));
    freeCallback(env, ref);
    return resultString(env, r);
}

extern "C" JNIEXPORT void JNICALL
Java_com_habibitservice_myshare_NativeTransfer_nativeSetPaused(
    JNIEnv*, jobject, jboolean paused) {
    g_control.setPaused(paused == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_habibitservice_myshare_NativeTransfer_nativeCancel(
    JNIEnv*, jobject) {
    g_control.cancel();
}
