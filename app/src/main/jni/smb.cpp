#include <jni.h>
#include <pthread.h>

#include <mpv/client.h>
#include <mpv/stream_cb.h>

#include "globals.h"
#include "jni_utils.h"
#include "log.h"
#include "smb.h"

// Connects mpv's stream callback API to the Java class SmbStream.
// The cookie of each stream is a global reference to its object.

static jclass smb_SmbStream;
static jmethodID smb_SmbStream_open,
    smb_SmbStream_read,
    smb_SmbStream_seek,
    smb_SmbStream_getSize,
    smb_SmbStream_cancel,
    smb_SmbStream_close;

static pthread_key_t detach_key;

static void detach_thread(void *)
{
    g_vm->DetachCurrentThread();
}

// The callbacks run on threads created by mpv. These need to be detached before they exit.
static JNIEnv *get_env()
{
    JNIEnv *env = NULL;
    if (g_vm->GetEnv((void**) &env, JNI_VERSION_1_6) == JNI_OK)
        return env;
    if (!acquire_jni_env(g_vm, &env))
        return NULL;
    pthread_setspecific(detach_key, env);
    return env;
}

// returns whether there was an exception
static bool clear_exception(JNIEnv *env)
{
    if (!env->ExceptionCheck())
        return false;
    env->ExceptionDescribe();
    env->ExceptionClear();
    return true;
}

static int64_t smb_read(void *cookie, char *buf, uint64_t nbytes)
{
    JNIEnv *env = get_env();
    if (!env)
        return -1;
    jobject buffer = env->NewDirectByteBuffer(buf, (jlong) nbytes);
    if (!buffer) {
        clear_exception(env);
        return -1;
    }
    jint ret = env->CallIntMethod((jobject) cookie, smb_SmbStream_read, buffer);
    if (clear_exception(env))
        ret = -1;
    env->DeleteLocalRef(buffer);
    return ret;
}

static int64_t smb_seek(void *cookie, int64_t offset)
{
    JNIEnv *env = get_env();
    if (!env)
        return MPV_ERROR_GENERIC;
    jboolean ok = env->CallBooleanMethod((jobject) cookie, smb_SmbStream_seek, (jlong) offset);
    if (clear_exception(env) || !ok)
        return MPV_ERROR_GENERIC;
    return offset;
}

static int64_t smb_size(void *cookie)
{
    JNIEnv *env = get_env();
    if (!env)
        return MPV_ERROR_GENERIC;
    jlong size = env->CallLongMethod((jobject) cookie, smb_SmbStream_getSize);
    return clear_exception(env) ? (int64_t) MPV_ERROR_GENERIC : size;
}

static void smb_cancel(void *cookie)
{
    JNIEnv *env = get_env();
    if (!env)
        return;
    env->CallVoidMethod((jobject) cookie, smb_SmbStream_cancel);
    clear_exception(env);
}

static void smb_close(void *cookie)
{
    JNIEnv *env = get_env();
    if (!env)
        return;
    env->CallVoidMethod((jobject) cookie, smb_SmbStream_close);
    clear_exception(env);
    env->DeleteGlobalRef((jobject) cookie);
}

static int smb_open(void *, char *uri, mpv_stream_cb_info *info)
{
    // Java only accepts its own flavor of UTF-8, but proper URLs are plain ASCII anyway
    for (const char *c = uri; *c; c++) {
        if (static_cast<unsigned char>(*c) >= 0x80)
            return MPV_ERROR_LOADING_FAILED;
    }

    JNIEnv *env = get_env();
    if (!env)
        return MPV_ERROR_LOADING_FAILED;

    jstring juri = env->NewStringUTF(uri);
    jobject stream = env->CallStaticObjectMethod(smb_SmbStream, smb_SmbStream_open, juri);
    if (clear_exception(env))
        stream = NULL;
    env->DeleteLocalRef(juri);
    if (!stream)
        return MPV_ERROR_LOADING_FAILED;

    info->cookie = env->NewGlobalRef(stream);
    env->DeleteLocalRef(stream);
    info->read_fn = smb_read;
    info->seek_fn = smb_seek;
    info->size_fn = smb_size;
    info->cancel_fn = smb_cancel;
    info->close_fn = smb_close;
    return 0;
}

void register_smb_protocol(JNIEnv *env)
{
    if (!smb_SmbStream) {
        smb_SmbStream = reinterpret_cast<jclass>(
            env->NewGlobalRef(env->FindClass("is/xyz/mpv/smb/SmbStream")));
        smb_SmbStream_open = env->GetStaticMethodID(smb_SmbStream, "open", "(Ljava/lang/String;)Lis/xyz/mpv/smb/SmbStream;");
        smb_SmbStream_read = env->GetMethodID(smb_SmbStream, "read", "(Ljava/nio/ByteBuffer;)I");
        smb_SmbStream_seek = env->GetMethodID(smb_SmbStream, "seek", "(J)Z");
        smb_SmbStream_getSize = env->GetMethodID(smb_SmbStream, "getSize", "()J");
        smb_SmbStream_cancel = env->GetMethodID(smb_SmbStream, "cancel", "()V");
        smb_SmbStream_close = env->GetMethodID(smb_SmbStream, "close", "()V");
        pthread_key_create(&detach_key, detach_thread);
    }

    if (mpv_stream_cb_add_ro(g_mpv, "smbj", NULL, smb_open) < 0)
        ALOGE("failed to register SMB protocol");
}
