#include "styled.h"
#include <ass/ass.h>
#include <stdarg.h>
#include <stdlib.h>
#include <string.h>

struct Styled {
    ASS_Library *lib;
    ASS_Renderer *ren;
    ASS_Track *track;
    ASS_Image *found;     // libass's own, until the next look
    char *conf, *fallback;
    int new_fonts;        // some came in since libass was told
    int hd;
    int w, h;
};

static void quiet(int level, const char *fmt, va_list args, void *data) { (void)level; (void)fmt; (void)args; (void)data; }

Styled *styled_open(void) {
    Styled *s = calloc(1, sizeof *s);
    if (!s) return NULL;
    s->lib = ass_library_init();
    if (s->lib) { ass_set_message_cb(s->lib, quiet, NULL); ass_set_extract_fonts(s->lib, 1); s->ren = ass_renderer_init(s->lib); }
    if (!s->ren) { styled_close(s); return NULL; }
    ass_set_hinting(s->ren, ASS_HINTING_NONE);
    ass_set_use_margins(s->ren, 1); // (ordinary lines stay within what's shown of the film)
    ass_set_selective_style_override_enabled(s->ren, ASS_OVERRIDE_BIT_SELECTIVE_FONT_SCALE);
    // (Glyphs and pictures it keeps for the next frame. By itself that's up to 500 MB.)
    ass_set_cache_limits(s->ren, 2000, 48);
    s->new_fonts = 1;
    return s;
}

void styled_close(Styled *s) {
    if (!s) return;
    if (s->track) ass_free_track(s->track);
    if (s->ren) ass_renderer_done(s->ren);
    if (s->lib) ass_library_done(s->lib);
    free(s->conf); free(s->fallback); free(s);
}

void styled_system_fonts(Styled *s, const char *conf, const char *fallback) {
    free(s->conf); free(s->fallback);
    s->conf = conf ? strdup(conf) : NULL; s->fallback = fallback ? strdup(fallback) : NULL;
    s->new_fonts = 1;
}

// (Also looks through the fonts that came with the film.)
static void tell_fonts(Styled *s) {
    ass_set_fonts(s->ren, s->fallback, "sans-serif", s->conf ? ASS_FONTPROVIDER_FONTCONFIG : ASS_FONTPROVIDER_NONE, s->conf, 1);
    s->new_fonts = 0;
}

void styled_look_through_fonts(const char *conf) {
    Styled *s = styled_open();
    if (!s) return;
    styled_system_fonts(s, conf, NULL); tell_fonts(s);
    styled_close(s);
}

void styled_font(Styled *s, const char *name, const void *data, size_t size) {
    if (size == 0 || size > (size_t)INT32_MAX) return;
    ass_add_font(s->lib, name, data, (int)size); // (takes a copy)
    s->new_fonts = 1;
}

static void forget(Styled *s) {
    if (s->track) ass_free_track(s->track);
    s->track = NULL; s->found = NULL;
}

int styled_begin(Styled *s, const void *header, size_t size) {
    forget(s);
    s->track = ass_new_track(s->lib);
    if (!s->track) return 0;
    if (size && size <= (size_t)INT32_MAX) ass_process_codec_private(s->track, (char *)header, (int)size); // (only reads it)
    s->new_fonts = 1; // (the header can have fonts in it)
    return 1;
}

void styled_line(Styled *s, const void *line, size_t size, int64_t start_ms, int64_t length_ms) {
    if (s->track && size && size <= (size_t)INT32_MAX && length_ms > 0) ass_process_chunk(s->track, (char *)line, (int)size, start_ms, length_ms);
}

int styled_whole(Styled *s, const void *script, size_t size) {
    forget(s);
    if (!size || size > (size_t)INT32_MAX) return 0;
    char *copy = malloc(size + 1); // (libass writes into it)
    if (!copy) return 0;
    memcpy(copy, script, size); copy[size] = 0;
    s->track = ass_read_memory(s->lib, copy, size, NULL);
    free(copy);
    s->new_fonts = 1;
    return s->track != NULL;
}

void styled_place(Styled *s, int w, int h, int video_w, int video_h, int top, int bottom, int left, int right, double scale) {
    s->w = w; s->h = h;
    ass_set_frame_size(s->ren, w, h);
    ass_set_storage_size(s->ren, video_w, video_h);
    ass_set_margins(s->ren, -top, -bottom, -left, -right);
    ass_set_font_scale(s->ren, scale);
}

void styled_hd(Styled *s, int hd) { s->hd = hd; }

int styled_look(Styled *s, int64_t ms, Area *area) {
    int changed = 0; Area a = {INT32_MAX, INT32_MAX, 0, 0};
    *area = (Area){0, 0, 0, 0};
    if (!s->track || s->w <= 0 || s->h <= 0) { s->found = NULL; return 0; }
    if (s->new_fonts) { tell_fonts(s); changed = 1; }
    int c = 0;
    s->found = ass_render_frame(s->ren, s->track, ms, &c);
    for (ASS_Image *i = s->found; i; i = i->next) {
        if (i->w <= 0 || i->h <= 0 || (i->color & 255) == 255) continue;
        if (i->dst_x < a.x0) a.x0 = i->dst_x;
        if (i->dst_y < a.y0) a.y0 = i->dst_y;
        if (i->dst_x + i->w > a.x1) a.x1 = i->dst_x + i->w;
        if (i->dst_y + i->h > a.y1) a.y1 = i->dst_y + i->h;
    }
    if (a.x0 < 0) a.x0 = 0;
    if (a.y0 < 0) a.y0 = 0;
    if (a.x1 > s->w) a.x1 = s->w;
    if (a.y1 > s->h) a.y1 = s->h;
    if (a.x1 > a.x0 && a.y1 > a.y0) *area = a;
    return changed || c != 0;
}

static inline uint32_t div255(uint32_t x) { x += 128; return (x + (x >> 8)) >> 8; }
static inline uint32_t byte_of(double v) { return v <= 0 ? 0 : v >= 255 ? 255 : (uint32_t)(v + 0.5); }

// Colours were chosen while looking at them through VSFilter, which took every film for one with the colours of DVDs unless the script says
// otherwise. A sign that covers something in the picture only matches it when they come out the same here.
static uint32_t as_seen(uint32_t c) {
    double r = c >> 24, g = c >> 16 & 255, b = c >> 8 & 255;
    double y = 0.299 * r + 0.587 * g + 0.114 * b, u = (b - y) / 1.772, v = (r - y) / 1.402;            // to BT.601 ...
    double r2 = y + 1.5748 * v, g2 = y - 0.187324 * u - 0.468124 * v, b2 = y + 1.8556 * u;             // ... and back as BT.709
    return byte_of(r2) << 24 | byte_of(g2) << 16 | byte_of(b2) << 8 | (c & 255);
}

void styled_draw(Styled *s, uint32_t *dots, int stride, int x, int y, int w, int h) {
    if (w <= 0 || h <= 0 || stride < w) return;
    for (int i = 0; i < h; i++) memset(dots + (size_t)i * stride, 0, (size_t)w * 4);
    int older = s->hd && s->track && (s->track->YCbCrMatrix == YCBCR_DEFAULT || s->track->YCbCrMatrix == YCBCR_BT601_TV);
    for (ASS_Image *i = s->found; i; i = i->next) {
        uint32_t c = older ? as_seen(i->color) : i->color;
        uint32_t r = c >> 24, g = c >> 16 & 255, b = c >> 8 & 255, solid = 255 - (c & 255);
        if (!solid || i->w <= 0 || i->h <= 0) continue;
        int x0 = i->dst_x > x ? i->dst_x : x, x1 = i->dst_x + i->w < x + w ? i->dst_x + i->w : x + w;
        int y0 = i->dst_y > y ? i->dst_y : y, y1 = i->dst_y + i->h < y + h ? i->dst_y + i->h : y + h;
        if (x1 <= x0) continue;
        for (int row = y0; row < y1; row++) {
            const uint8_t *from = i->bitmap + (ptrdiff_t)(row - i->dst_y) * i->stride + (x0 - i->dst_x);
            uint32_t *to = dots + (size_t)(row - y) * stride + (x0 - x);
            for (int n = x1 - x0; n > 0; n--, from++, to++) {
                if (!*from) continue;
                uint32_t k = div255(*from * solid);
                if (!k) continue;
                uint32_t was = *to, left = 255 - k;
                // (Two of the four at a time: they don't get into each other's way.)
                uint32_t even = (was & 0xFF00FF) * left + ((r * k) | (b * k) << 16) + 0x800080, odd = (was >> 8 & 0xFF00FF) * left + ((g * k) | (255 * k) << 16) + 0x800080;
                even = (even + (even >> 8 & 0xFF00FF)) >> 8 & 0xFF00FF; odd = (odd + (odd >> 8 & 0xFF00FF)) & 0xFF00FF00;
                *to = even | odd;
            }
        }
    }
}
