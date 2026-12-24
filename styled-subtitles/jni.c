// What the app calls (see StyledNative.kt).
#include "styled.h"
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#ifdef __ANDROID__
#include <android/bitmap.h>
#endif

#define NAME(f) Java_app_kinostash_android_player_styled_StyledNative_##f
#define ME ((Styled *)(intptr_t)me)

JNIEXPORT jlong JNICALL NAME(open)(JNIEnv *e, jobject o) { (void)e; (void)o; return (jlong)(intptr_t)styled_open(); }
JNIEXPORT void JNICALL NAME(close)(JNIEnv *e, jobject o, jlong me) { (void)e; (void)o; styled_close(ME); }

static const char *text(JNIEnv *e, jstring s) { return s ? (*e)->GetStringUTFChars(e, s, NULL) : NULL; }
static void done(JNIEnv *e, jstring s, const char *t) { if (t) (*e)->ReleaseStringUTFChars(e, s, t); }

JNIEXPORT void JNICALL NAME(systemFonts)(JNIEnv *e, jobject o, jlong me, jstring conf, jstring fallback) {
    (void)o; const char *c = text(e, conf), *f = text(e, fallback);
    styled_system_fonts(ME, c, f);
    done(e, conf, c); done(e, fallback, f);
}

JNIEXPORT void JNICALL NAME(lookThroughFonts)(JNIEnv *e, jobject o, jstring conf) {
    (void)o; const char *c = text(e, conf);
    if (c) styled_look_through_fonts(c);
    done(e, conf, c);
}

JNIEXPORT jboolean JNICALL NAME(font)(JNIEnv *e, jobject o, jlong me, jstring name, jstring path) {
    (void)o; const char *n = text(e, name), *p = text(e, path); jboolean ok = JNI_FALSE;
    FILE *in = p ? fopen(p, "rb") : NULL;
    if (in) {
        long size = fseek(in, 0, SEEK_END) == 0 ? ftell(in) : -1;
        void *data = size > 0 && fseek(in, 0, SEEK_SET) == 0 ? malloc((size_t)size) : NULL;
        if (data && fread(data, 1, (size_t)size, in) == (size_t)size) { styled_font(ME, n ? n : "", data, (size_t)size); ok = JNI_TRUE; }
        free(data); fclose(in);
    }
    done(e, name, n); done(e, path, p);
    return ok;
}

// (A copy of the bytes: libass takes its time with them, and meanwhile Java couldn't tidy up its memory.)
static void *bytes(JNIEnv *e, jbyteArray from, jint at, jint size) {
    if (!from || at < 0 || size <= 0 || at > (*e)->GetArrayLength(e, from) - size) return NULL;
    void *copy = malloc((size_t)size);
    if (copy) (*e)->GetByteArrayRegion(e, from, at, size, copy);
    return copy;
}

JNIEXPORT jboolean JNICALL NAME(begin)(JNIEnv *e, jobject o, jlong me, jbyteArray header) {
    (void)o; jint size = header ? (*e)->GetArrayLength(e, header) : 0; void *h = bytes(e, header, 0, size);
    int ok = styled_begin(ME, h, h ? (size_t)size : 0);
    free(h); return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL NAME(line)(JNIEnv *e, jobject o, jlong me, jbyteArray line, jint at, jint size, jlong start, jlong length) {
    (void)o; void *l = bytes(e, line, at, size);
    if (l) styled_line(ME, l, (size_t)size, start, length);
    free(l);
}

JNIEXPORT jboolean JNICALL NAME(whole)(JNIEnv *e, jobject o, jlong me, jbyteArray script) {
    (void)o; jint size = script ? (*e)->GetArrayLength(e, script) : 0; void *t = bytes(e, script, 0, size);
    int ok = t && styled_whole(ME, t, (size_t)size);
    free(t); return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL NAME(place)(JNIEnv *e, jobject o, jlong me, jint w, jint h, jint video_w, jint video_h, jint top, jint bottom, jint left, jint right, jdouble scale, jboolean hd) {
    (void)e; (void)o; styled_place(ME, w, h, video_w, video_h, top, bottom, left, right, scale); styled_hd(ME, hd);
}

JNIEXPORT jboolean JNICALL NAME(look)(JNIEnv *e, jobject o, jlong me, jlong ms, jintArray area) {
    (void)o; Area a; int news = styled_look(ME, ms, &a); jint found[4] = {a.x0, a.y0, a.x1, a.y1};
    (*e)->SetIntArrayRegion(e, area, 0, 4, found);
    return news ? JNI_TRUE : JNI_FALSE;
}

// Into a picture of Android's: as big as that is, from (x, y) on.
JNIEXPORT jboolean JNICALL NAME(draw)(JNIEnv *e, jobject o, jlong me, jobject bitmap, jint x, jint y) {
    (void)o;
#ifdef __ANDROID__
    AndroidBitmapInfo i; void *dots;
    if (AndroidBitmap_getInfo(e, bitmap, &i) != 0 || i.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || AndroidBitmap_lockPixels(e, bitmap, &dots) != 0) return JNI_FALSE;
    styled_draw(ME, dots, (int)(i.stride / 4), x, y, (int)i.width, (int)i.height);
    AndroidBitmap_unlockPixels(e, bitmap);
    return JNI_TRUE;
#else
    (void)e; (void)me; (void)bitmap; (void)x; (void)y; return JNI_FALSE;
#endif
}

// The same into memory, for tests on a computer.
JNIEXPORT jboolean JNICALL NAME(drawTo)(JNIEnv *e, jobject o, jlong me, jobject buffer, jint w, jint h, jint x, jint y) {
    (void)o; void *dots = (*e)->GetDirectBufferAddress(e, buffer);
    if (!dots || w <= 0 || h <= 0 || (*e)->GetDirectBufferCapacity(e, buffer) < (jlong)w * h * 4) return JNI_FALSE;
    styled_draw(ME, dots, w, x, y, w, h);
    return JNI_TRUE;
}
