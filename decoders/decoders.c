/*
 * FFmpeg's decoders for what a phone has none for: Dolby's and DTS's sound, and pictures with ten bits a colour (HEVC, H.264).
 * One of them at a time belongs to a Decoders.Sound or Decoders.Picture in Kotlin; it's only ever used by one thread at once.
 */
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include "libavcodec/avcodec.h"
#include "libavutil/channel_layout.h"
#include "libavutil/imgutils.h"
#include "libavutil/log.h"
#include "libavutil/pixdesc.h"

typedef struct { AVCodecContext *c; AVPacket *p; AVFrame *f; int has; } Own;

enum { BAD = -1, SMALL = -2, BROKEN = -3 };

static const struct { int id; enum AVCodecID codec; } KINDS[] = {
    { 1, AV_CODEC_ID_AC3 }, { 2, AV_CODEC_ID_EAC3 }, { 3, AV_CODEC_ID_DTS }, { 4, AV_CODEC_ID_TRUEHD }, { 5, AV_CODEC_ID_MP2 }, { 6, AV_CODEC_ID_ALAC },
    { 20, AV_CODEC_ID_H264 }, { 21, AV_CODEC_ID_HEVC }, { 22, AV_CODEC_ID_MPEG4 }, { 23, AV_CODEC_ID_MPEG2VIDEO }, { 24, AV_CODEC_ID_VC1 },
};

static const AVCodec *codec_of(int kind) {
    for (size_t i = 0; i < sizeof KINDS / sizeof *KINDS; i++) if (KINDS[i].id == kind) return avcodec_find_decoder(KINDS[i].codec);
    return NULL;
}

/* Not all of them are built in everywhere. */
JNIEXPORT jboolean JNICALL Java_app_kinostash_android_player_own_Native_has(JNIEnv *env, jclass k, jint kind) { return codec_of(kind) != NULL; }

static void shut(Own *o) {
    if (!o) return;
    avcodec_free_context(&o->c); av_packet_free(&o->p); av_frame_free(&o->f); free(o);
}

/* [threads]: 1 for sound. Pictures: as many as there's to gain from. */
JNIEXPORT jlong JNICALL Java_app_kinostash_android_player_own_Native_open(JNIEnv *env, jclass k, jint kind, jbyteArray extra, jint channels, jint rate, jint threads) {
    const AVCodec *codec = codec_of(kind);
    if (!codec) return 0;
    av_log_set_level(AV_LOG_QUIET);
    Own *o = calloc(1, sizeof *o);
    if (!o) return 0;
    if (!(o->c = avcodec_alloc_context3(codec)) || !(o->p = av_packet_alloc()) || !(o->f = av_frame_alloc())) { shut(o); return 0; }
    jsize n = extra ? (*env)->GetArrayLength(env, extra) : 0;
    if (n > 0) {
        if (!(o->c->extradata = av_mallocz(n + AV_INPUT_BUFFER_PADDING_SIZE))) { shut(o); return 0; }
        (*env)->GetByteArrayRegion(env, extra, 0, n, (jbyte *)o->c->extradata); o->c->extradata_size = n;
    }
    if (channels > 0) av_channel_layout_default(&o->c->ch_layout, channels);
    if (rate > 0) o->c->sample_rate = rate;
    o->c->thread_count = threads < 1 ? 1 : threads;
    o->c->thread_type = threads > 1 ? FF_THREAD_FRAME | FF_THREAD_SLICE : 0;
    o->c->pkt_timebase = (AVRational){ 1, 1000000 };
    o->c->err_recognition = AV_EF_IGNORE_ERR;
    if (avcodec_open2(o->c, codec, NULL) < 0) { shut(o); return 0; }
    return (jlong)(intptr_t)o;
}

JNIEXPORT void JNICALL Java_app_kinostash_android_player_own_Native_close(JNIEnv *env, jclass k, jlong at) { shut((Own *)(intptr_t)at); }

JNIEXPORT void JNICALL Java_app_kinostash_android_player_own_Native_flush(JNIEnv *env, jclass k, jlong at) {
    Own *o = (Own *)(intptr_t)at;
    avcodec_flush_buffers(o->c); av_frame_unref(o->f); o->has = 0;
}

static int fill(JNIEnv *env, Own *o, jobject in, jint size, jlong time) {
    uint8_t *data = (*env)->GetDirectBufferAddress(env, in);
    if (!data || size <= 0 || (*env)->GetDirectBufferCapacity(env, in) < size) return BROKEN;
    /* (FFmpeg reads a little past the end: what's there must be its own.) */
    if (av_new_packet(o->p, size) < 0) return BROKEN;
    memcpy(o->p->data, data, size); o->p->pts = o->p->dts = time;
    return 0;
}

/* --- Sound --------------------------------------------------------------------------------- */

static inline int16_t s16(float v) { v *= 32768.0f; return v >= 32767.0f ? 32767 : v <= -32768.0f ? -32768 : (int16_t)lrintf(v); }

static int samples(const AVFrame *f, int16_t *out) {
    int ch = f->ch_layout.nb_channels, n = f->nb_samples;
    for (int c = 0; c < ch; c++) {
        const uint8_t *p = av_sample_fmt_is_planar(f->format) ? f->extended_data[c] : f->extended_data[0] + c * av_get_bytes_per_sample(f->format);
        int step = av_sample_fmt_is_planar(f->format) ? 1 : ch; int16_t *o = out + c;
        switch (f->format) {
            case AV_SAMPLE_FMT_FLT: case AV_SAMPLE_FMT_FLTP: for (int i = 0; i < n; i++, o += ch) *o = s16(((const float *)p)[i * step]); break;
            case AV_SAMPLE_FMT_S32: case AV_SAMPLE_FMT_S32P: for (int i = 0; i < n; i++, o += ch) *o = (int16_t)(((const int32_t *)p)[i * step] >> 16); break;
            case AV_SAMPLE_FMT_S16: case AV_SAMPLE_FMT_S16P: for (int i = 0; i < n; i++, o += ch) *o = ((const int16_t *)p)[i * step]; break;
            default: return BROKEN;
        }
    }
    return n * ch * 2;
}

/* What's in [in] as 16-bit samples in [out]: how many bytes; BAD: it couldn't be read; SMALL: there isn't room for it (and it's gone). */
JNIEXPORT jint JNICALL Java_app_kinostash_android_player_own_Native_sound(JNIEnv *env, jclass k, jlong at, jobject in, jint size, jobject out) {
    Own *o = (Own *)(intptr_t)at;
    uint8_t *to = (*env)->GetDirectBufferAddress(env, out); jlong room = (*env)->GetDirectBufferCapacity(env, out);
    int r = fill(env, o, in, size, 0), done = 0, bad = 0;
    if (r < 0 || !to) return BROKEN;
    r = avcodec_send_packet(o->c, o->p); av_packet_unref(o->p);
    if (r < 0 && r != AVERROR(EAGAIN)) return r == AVERROR(ENOMEM) ? BROKEN : BAD;
    while ((r = avcodec_receive_frame(o->c, o->f)) >= 0) {
        int need = o->f->nb_samples * o->f->ch_layout.nb_channels * 2;
        if (done + need > room) bad = SMALL;
        else { int n = samples(o->f, (int16_t *)(to + done)); if (n < 0) bad = n; else done += n; }
        av_frame_unref(o->f);
    }
    if (bad) return bad;
    return r == AVERROR(EAGAIN) || r == AVERROR_EOF ? done : done ? done : BAD;
}

JNIEXPORT jint JNICALL Java_app_kinostash_android_player_own_Native_channels(JNIEnv *env, jclass k, jlong at) { return ((Own *)(intptr_t)at)->c->ch_layout.nb_channels; }
JNIEXPORT jint JNICALL Java_app_kinostash_android_player_own_Native_rate(JNIEnv *env, jclass k, jlong at) { return ((Own *)(intptr_t)at)->c->sample_rate; }

/* --- Pictures ------------------------------------------------------------------------------ */

/* Takes the next piece of the film ([size] 0: that was the last). 1: it has pictures ready that must be taken first. */
JNIEXPORT jint JNICALL Java_app_kinostash_android_player_own_Native_send(JNIEnv *env, jclass k, jlong at, jobject in, jint size, jlong time) {
    Own *o = (Own *)(intptr_t)at; int r;
    if (size > 0 && (r = fill(env, o, in, size, time)) < 0) return r;
    r = avcodec_send_packet(o->c, size > 0 ? o->p : NULL); av_packet_unref(o->p);
    return r == AVERROR(EAGAIN) ? 1 : r >= 0 || r == AVERROR_EOF ? 0 : r == AVERROR(ENOMEM) ? BROKEN : BAD;
}

/* The next picture, if there is one: 1, with what it's like in [info] (when, how wide, how high, a row of brightness, a row of colour, whose colours); 0: not yet; 2: that was the last. */
JNIEXPORT jint JNICALL Java_app_kinostash_android_player_own_Native_receive(JNIEnv *env, jclass k, jlong at, jlongArray info) {
    Own *o = (Own *)(intptr_t)at;
    if (!o->has) {
        int r = avcodec_receive_frame(o->c, o->f);
        if (r < 0) return r == AVERROR(EAGAIN) ? 0 : r == AVERROR_EOF ? 2 : r == AVERROR(ENOMEM) ? BROKEN : BAD;
        const AVPixFmtDescriptor *d = av_pix_fmt_desc_get(o->f->format);
        if (!d || d->nb_components < 1 || d->flags & (AV_PIX_FMT_FLAG_RGB | AV_PIX_FMT_FLAG_HWACCEL | AV_PIX_FMT_FLAG_BE | AV_PIX_FMT_FLAG_PAL)) { av_frame_unref(o->f); return BROKEN; }
        o->has = 1;
    }
    const AVFrame *f = o->f;
    int cs = f->colorspace == AVCOL_SPC_BT2020_NCL || f->colorspace == AVCOL_SPC_BT2020_CL ? 3 : f->colorspace == AVCOL_SPC_SMPTE170M || f->colorspace == AVCOL_SPC_BT470BG ? 1
        : f->colorspace == AVCOL_SPC_BT709 ? 2 : f->height >= 700 ? 2 : 1;
    jlong v[7] = { f->pts, f->width, f->height, (f->width + 15) & ~15, ((f->width + 1) / 2 + 15) & ~15,
        cs | (f->color_range == AVCOL_RANGE_JPEG ? 16 : 0) | (f->color_trc == AVCOL_TRC_SMPTE2084 ? 32 : f->color_trc == AVCOL_TRC_ARIB_STD_B67 ? 64 : 0), f->sample_aspect_ratio.num > 0 && f->sample_aspect_ratio.den > 0 ? 1000000LL * f->sample_aspect_ratio.num / f->sample_aspect_ratio.den : 1000000 };
    (*env)->SetLongArrayRegion(env, info, 0, 7, v);
    return 1;
}

/* Ten bits to eight: what's cut off is spread over the neighbours, or the sky would have steps in it. */
static void narrow(const uint16_t *restrict in, uint8_t *restrict out, int w, int shift, int row) {
    static const uint8_t D[4][8] = { { 0, 8, 2, 10, 0, 8, 2, 10 }, { 12, 4, 14, 6, 12, 4, 14, 6 }, { 3, 11, 1, 9, 3, 11, 1, 9 }, { 15, 7, 13, 5, 15, 7, 13, 5 } };
    uint16_t d[8]; int max = 255 << shift;
    for (int i = 0; i < 8; i++) d[i] = shift >= 4 ? D[row & 3][i] << (shift - 4) : D[row & 3][i] >> (4 - shift);
    int x = 0;
    for (; x + 8 <= w; x += 8) for (int i = 0; i < 8; i++) { int v = in[x + i] + d[i]; out[x + i] = (v > max ? max : v) >> shift; }
    for (; x < w; x++) { int v = in[x] + d[x & 7]; out[x] = (v > max ? max : v) >> shift; }
}

/* The picture [receive] told of, brightness and colours one after the other, with a colour for every four points. */
JNIEXPORT jint JNICALL Java_app_kinostash_android_player_own_Native_picture(JNIEnv *env, jclass k, jlong at, jobject out) {
    Own *o = (Own *)(intptr_t)at; AVFrame *f = o->f;
    uint8_t *to = (*env)->GetDirectBufferAddress(env, out); jlong room = (*env)->GetDirectBufferCapacity(env, out);
    if (!o->has) return BROKEN;
    const AVPixFmtDescriptor *d = av_pix_fmt_desc_get(f->format);
    int depth = d->comp[0].depth, wide = depth > 8, w = f->width, h = f->height, ys = (w + 15) & ~15, cw = (w + 1) / 2, chh = (h + 1) / 2, cs = (cw + 15) & ~15, r = 0;
    if (!to || room < (jlong)ys * h + 2 * (jlong)cs * chh || d->comp[0].step != (wide ? 2 : 1)) r = SMALL;
    else {
        for (int y = 0; y < h; y++) {
            const uint8_t *in = f->data[0] + (ptrdiff_t)y * f->linesize[0];
            uint8_t *line = to + (size_t)y * ys;
            if (wide) narrow((const uint16_t *)in, line, w, depth - 8, y); else memcpy(line, in, w);
            memset(line + w, line[w - 1], ys - w); /* (its edge is blended with what's next to it) */
        }
        uint8_t *c = to + (size_t)ys * h;
        for (int p = 1; p < 3; p++, c += (size_t)cs * chh) {
            if (d->nb_components < 3 || !f->data[p]) { memset(c, 128, (size_t)cs * chh); continue; }
            int sx = 1 - d->log2_chroma_w, sy = 1 - d->log2_chroma_h; /* (4:2:2 and 4:4:4 have more of them: every other one is left out) */
            for (int y = 0; y < chh; y++) {
                const uint8_t *in = f->data[p] + (ptrdiff_t)(y << sy) * f->linesize[p]; uint8_t *line = c + (size_t)y * cs;
                if (!sx) { if (wide) narrow((const uint16_t *)in, line, cw, depth - 8, y); else memcpy(line, in, cw); }
                else for (int x = 0; x < cw; x++) line[x] = wide ? ((const uint16_t *)in)[x << sx] >> (depth - 8) : in[x << sx];
                memset(line + cw, line[cw - 1], cs - cw);
            }
        }
    }
    av_frame_unref(f); o->has = 0;
    return r;
}

/* It can't keep up: 0 all as it should be; 1: pictures no other one builds on aren't smoothed; 2: none is; 3: and those are left out. */
JNIEXPORT void JNICALL Java_app_kinostash_android_player_own_Native_hurry(JNIEnv *env, jclass k, jlong at, jint how) {
    AVCodecContext *c = ((Own *)(intptr_t)at)->c;
    c->skip_loop_filter = how >= 2 ? AVDISCARD_ALL : how == 1 ? AVDISCARD_NONREF : AVDISCARD_DEFAULT;
    c->skip_frame = how >= 3 ? AVDISCARD_NONREF : AVDISCARD_DEFAULT;
}

/* --- One picture by itself, for the seek bar ------------------------------------------------ */

typedef struct { float y0, yk, rv, gu, gv, bu; int shift, beyond; } Colours;

static Colours colours(const AVFrame *f, int depth) {
    double kr = 0.2126, kb = 0.0722; int full = f->color_range == AVCOL_RANGE_JPEG;
    if (f->colorspace == AVCOL_SPC_BT2020_NCL || f->colorspace == AVCOL_SPC_BT2020_CL) { kr = 0.2627; kb = 0.0593; }
    else if (f->colorspace == AVCOL_SPC_SMPTE170M || f->colorspace == AVCOL_SPC_BT470BG || (f->colorspace != AVCOL_SPC_BT709 && f->height < 700)) { kr = 0.299; kb = 0.114; }
    double kg = 1 - kr - kb, s = full ? 1 : 255.0 / 224;
    Colours c = { full ? 0 : 16, full ? 1 : 255.0 / 219, 2 * (1 - kr) * s, -2 * (1 - kb) * kb / kg * s, -2 * (1 - kr) * kr / kg * s, 2 * (1 - kb) * s, depth - 8,
        f->color_trc == AVCOL_TRC_SMPTE2084 ? 1 : f->color_trc == AVCOL_TRC_ARIB_STD_B67 ? 2 : 0 };
    return c;
}

/* From what a bright screen would show to what every screen can (as Screen.kt does it for the film itself). */
static void calm(float *rgb, int beyond) {
    float l[3];
    for (int i = 0; i < 3; i++) {
        float e = rgb[i] < 0 ? 0 : rgb[i] > 1 ? 1 : rgb[i];
        if (beyond == 1) { float p = powf(e, 1 / 78.84375f), n = p - 0.8359375f; l[i] = powf((n < 0 ? 0 : n) / (18.8515625f - 18.6875f * p), 1 / 0.1593017578125f) * 10000 / 203; }
        else l[i] = e <= 0.5f ? e * e / 3 : (expf((e - 0.55991073f) / 0.17883277f) + 0.28466892f) / 12;
    }
    if (beyond == 2) { float y = 0.2627f * l[0] + 0.678f * l[1] + 0.0593f * l[2], k = powf(y < 0.0001f ? 0.0001f : y, 0.2f) * 1000 / 203; for (int i = 0; i < 3; i++) l[i] *= k; }
    float top = l[0] > l[1] ? l[0] : l[1]; if (l[2] > top) top = l[2]; if (top < 0.0001f) top = 0.0001f;
    float k = (1 + top / 25) / (1 + top) * 1.6f, r = l[0] * k, g = l[1] * k, b = l[2] * k;
    float o[3] = { 1.6605f * r - 0.5876f * g - 0.0728f * b, -0.1246f * r + 1.1329f * g - 0.0083f * b, -0.0182f * r - 0.1006f * g + 1.1187f * b };
    for (int i = 0; i < 3; i++) rgb[i] = o[i] <= 0 ? 0 : o[i] >= 1 ? 1 : powf(o[i], 1 / 2.2f);
}

/* The points of [plane] from [x0] to [x1] and [y0] to [y1], on average, as eight bits. */
static float mean(const AVFrame *f, int plane, int x0, int x1, int y0, int y1, int shift) {
    /* (Of a big picture every other one, or every third, will do.) */
    int sx = (x1 - x0) / 6 + 1, sy = (y1 - y0) / 6 + 1; long sum = 0; int n = 0;
    for (int y = y0; y < y1; y += sy) {
        const uint8_t *row = f->data[plane] + (ptrdiff_t)y * f->linesize[plane];
        if (shift) { const uint16_t *wide = (const uint16_t *)row; for (int x = x0; x < x1; x += sx, n++) sum += wide[x]; }
        else for (int x = x0; x < x1; x += sx, n++) sum += row[x];
    }
    return n ? (float)sum / n / (1 << shift) : 0;
}

static inline int byte(float v) { return v <= 0 ? 0 : v >= 1 ? 255 : (int)(v * 255 + 0.5f); }

/*
 * The key picture that's in [data], no wider than [most]: its points, and how wide and high it is in [size]. Null when it can't be decoded.
 * It has a decoder of its own for that moment, so the film that's on isn't disturbed.
 */
JNIEXPORT jintArray JNICALL Java_app_kinostash_android_player_own_Native_glance(JNIEnv *env, jclass k, jint kind, jbyteArray extra, jbyteArray data, jint most, jintArray size) {
    const AVCodec *codec = codec_of(kind); jintArray result = NULL; jint *out = NULL;
    AVCodecContext *c = NULL; AVPacket *p = av_packet_alloc(); AVFrame *f = av_frame_alloc();
    jsize n = extra ? (*env)->GetArrayLength(env, extra) : 0, m = (*env)->GetArrayLength(env, data);
    av_log_set_level(AV_LOG_QUIET);
    if (!codec || !p || !f || m <= 0 || most < 16 || !(c = avcodec_alloc_context3(codec)) || av_new_packet(p, m) < 0) goto done;
    if (n > 0) {
        if (!(c->extradata = av_mallocz(n + AV_INPUT_BUFFER_PADDING_SIZE))) goto done;
        (*env)->GetByteArrayRegion(env, extra, 0, n, (jbyte *)c->extradata); c->extradata_size = n;
    }
    (*env)->GetByteArrayRegion(env, data, 0, m, (jbyte *)p->data);
    p->flags |= AV_PKT_FLAG_KEY;
    c->thread_count = 1; c->skip_loop_filter = AVDISCARD_ALL; c->err_recognition = AV_EF_IGNORE_ERR;
    c->flags |= AV_CODEC_FLAG_OUTPUT_CORRUPT; /* (one that others may still be needed for, by the book: it looks fine all the same) */
    if (avcodec_open2(c, codec, NULL) < 0 || avcodec_send_packet(c, p) < 0) goto done;
    avcodec_send_packet(c, NULL);
    if (avcodec_receive_frame(c, f) < 0) goto done;
    const AVPixFmtDescriptor *d = av_pix_fmt_desc_get(f->format);
    if (!d || d->nb_components < 1 || d->comp[0].depth > 16 || d->flags & (AV_PIX_FMT_FLAG_RGB | AV_PIX_FMT_FLAG_HWACCEL | AV_PIX_FMT_FLAG_BE | AV_PIX_FMT_FLAG_PAL) || !(d->flags & AV_PIX_FMT_FLAG_PLANAR) || f->width < 16 || f->height < 16) goto done;
    double wide = f->width; if (f->sample_aspect_ratio.num > 0 && f->sample_aspect_ratio.den > 0) wide = wide * f->sample_aspect_ratio.num / f->sample_aspect_ratio.den;
    int w = wide < most ? (int)wide : most, h = (int)(w * f->height / wide + 0.5);
    if (h > most * 2) { w = w * (most * 2) / h; h = most * 2; }
    if (w < 2 || h < 2 || !(out = malloc((size_t)w * h * sizeof *out))) goto done;
    Colours q = colours(f, d->comp[0].depth); int grey = d->nb_components < 3, lw = d->log2_chroma_w, lh = d->log2_chroma_h, cw = AV_CEIL_RSHIFT(f->width, lw), ch = AV_CEIL_RSHIFT(f->height, lh);
    for (int y = 0; y < h; y++) {
        int y0 = (int)((int64_t)y * f->height / h), y1 = (int)((int64_t)(y + 1) * f->height / h); if (y1 <= y0) y1 = y0 + 1;
        for (int x = 0; x < w; x++) {
            int x0 = (int)((int64_t)x * f->width / w), x1 = (int)((int64_t)(x + 1) * f->width / w); if (x1 <= x0) x1 = x0 + 1;
            float l = (mean(f, 0, x0, x1, y0, y1, q.shift) - q.y0) * q.yk / 255, u = 0, v = 0;
            if (!grey) {
                int cx0 = x0 >> lw, cx1 = AV_CEIL_RSHIFT(x1, lw), cy0 = y0 >> lh, cy1 = AV_CEIL_RSHIFT(y1, lh);
                cx1 = cx1 > cw ? cw : cx1; cy1 = cy1 > ch ? ch : cy1; cx0 = cx0 >= cx1 ? cx1 - 1 : cx0; cy0 = cy0 >= cy1 ? cy1 - 1 : cy0;
                u = (mean(f, 1, cx0, cx1, cy0, cy1, q.shift) - 128) / 255; v = (mean(f, 2, cx0, cx1, cy0, cy1, q.shift) - 128) / 255;
            }
            float rgb[3] = { l + q.rv * v, l + q.gu * u + q.gv * v, l + q.bu * u };
            if (q.beyond) calm(rgb, q.beyond);
            out[(size_t)y * w + x] = (jint)(0xFF000000u | (uint32_t)byte(rgb[0]) << 16 | (uint32_t)byte(rgb[1]) << 8 | (uint32_t)byte(rgb[2]));
        }
    }
    if ((result = (*env)->NewIntArray(env, w * h))) { (*env)->SetIntArrayRegion(env, result, 0, w * h, out); jint s[2] = { w, h }; (*env)->SetIntArrayRegion(env, size, 0, 2, s); }
done:
    free(out); avcodec_free_context(&c); av_packet_free(&p); av_frame_free(&f);
    return result;
}
