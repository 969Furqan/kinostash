// Tries styled.c on a computer: feeds it an .ass file the way a player does, and writes what's to be seen as pictures.
//   try file.ass font.ttf w h out ms...      writes out-<ms>.ppm over a plain background, says how long each took
//                                            (CUT=top,bottom,left,right: the film reaches so far beyond the picture; SCALE=1.5: bigger lines; HD=1)
//   try file.ass font.ttf w h time from to   how long each frame takes, 24 a second
//   try file.ass font.ttf w h torture seed   anything goes, in any order (for a build with -fsanitize=address,undefined)
#include "../styled.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1e3 + t.tv_nsec / 1e6; }
static char *load(const char *f, size_t *n) { FILE *i = fopen(f, "rb"); if (!i) exit(2); fseek(i, 0, SEEK_END); *n = (size_t)ftell(i); rewind(i); char *b = malloc(*n + 1); if (fread(b, 1, *n, i) != *n) exit(2); b[*n] = 0; fclose(i); return b; }
static int64_t clock_ms(const char *s) { int h, m, x, c; if (sscanf(s, "%d:%d:%d.%d", &h, &m, &x, &c) != 4) return -1; return ((h * 60LL + m) * 60 + x) * 1000 + c * 10; }

static char *text; static size_t text_size, header_size;
static struct { char *line; int64_t start, length; } lines[5000]; static int count;

static void split(void) {
    char *e = strstr(text, "[Events]"); char *first = strstr(e, "Dialogue:"); header_size = (size_t)(first - text);
    for (char *p = first; p && count < 5000; p = strstr(p + 1, "\nDialogue:")) {
        if (*p == '\n') p++;
        char *end = strchr(p, '\n'); size_t n = end ? (size_t)(end - p) : strlen(p); char *l = strndup(p + 10, n - 10); char *a = strchr(l, ','), *b = strchr(a + 1, ','), *c = strchr(b + 1, ',');
        lines[count].start = clock_ms(a + 1); lines[count].length = clock_ms(b + 1) - lines[count].start; *a = 0;
        char *out = malloc(n + 40); sprintf(out, "%d,%d,%s", count, atoi(l), c + 1); lines[count++].line = out; free(l);
    }
}
static void feed(Styled *s, int from, int to) { for (int i = from; i < to; i++) styled_line(s, lines[i].line, strlen(lines[i].line), lines[i].start, lines[i].length); }

static void picture(const char *name, uint32_t *d, int w, int h) {
    FILE *o = fopen(name, "wb"); fprintf(o, "P6\n%d %d\n255\n", w, h);
    for (int i = 0; i < w * h; i++) { uint32_t p = d[i], left = 255 - (p >> 24); uint8_t c[3] = {(uint8_t)((p & 255) + 0x20 * left / 255), (uint8_t)((p >> 8 & 255) + 0x30 * left / 255), (uint8_t)((p >> 16 & 255) + 0x40 * left / 255)}; fwrite(c, 1, 3, o); }
    fclose(o);
}

int main(int n, char **v) {
    int w = atoi(v[3]), h = atoi(v[4]); size_t fs; char *font = load(v[2], &fs); text = load(v[1], &text_size); split();
    uint32_t *d = calloc((size_t)w * h, 4);
    if (!strcmp(v[5], "torture")) {
        srand((unsigned)atoi(v[6])); Styled *s = NULL; Area a = {0, 0, 0, 0}; int found = 0;
        for (int i = 0; i < 3000; i++) switch (rand() % 14) {
            case 0: styled_close(s); s = styled_open(); found = 0; if (s) { if (rand() % 2) styled_system_fonts(s, NULL, v[2]); styled_hd(s, rand() % 2); if (rand() % 5) styled_place(s, w, h, w, h, 0, 0, 0, 0, 1); } break;
            case 1: if (s) { size_t k = (size_t)(rand() % (int)fs); char *bad = malloc(fs); memcpy(bad, font, fs); for (int j = 0; j < 200; j++) bad[rand() % (int)fs] = (char)rand(); styled_font(s, "some font", rand() % 3 ? font : bad, rand() % 3 ? fs : k); free(bad); } break;
            case 2: if (s) { size_t k = rand() % 3 ? header_size : (size_t)(rand() % (int)header_size); char *bad = malloc(header_size); memcpy(bad, text, header_size); if (rand() % 3 == 0) for (int j = 0; j < 20; j++) bad[rand() % (int)header_size] = (char)rand(); if (rand() % 3) styled_begin(s, bad, k); else { size_t from = (size_t)(rand() % (int)text_size), to = from + (size_t)(rand() % (int)(text_size - from)); styled_whole(s, rand() % 2 ? text : text + from, rand() % 2 ? text_size - from : to - from); } free(bad); found = 0; } break;
            case 3: case 4: if (s) { int f = rand() % count; feed(s, f, f + rand() % (count - f)); } break;
            case 5: if (s) { char *l = strdup(lines[rand() % count].line); size_t k = strlen(l); for (int j = 0; j < 6; j++) l[rand() % (int)k] = (char)rand(); styled_line(s, l, (size_t)(rand() % (int)k), rand() % 40000, rand() % 9000 - 100); free(l); } break;
            case 6: if (s) styled_place(s, 1 + rand() % w, 1 + rand() % h, rand() % 4000, rand() % 3000, rand() % 200, rand() % 200, rand() % 300, rand() % 300, 0.5 + rand() % 200 / 100.0); found = 0; break;
            default: if (s) { styled_look(s, rand() % 42000, &a); found = 1; if (found) { int bw = 1 + rand() % w, bh = 1 + rand() % h; int x = a.x0, y = a.y0; if (rand() % 3 == 0) { x = rand() % 3000 - 1000; y = rand() % 3000 - 1000; } int more = rand() % 5; uint32_t *b = malloc((size_t)(bw + more) * bh * 4); styled_draw(s, b, bw + more, x, y, bw, bh); free(b); } }
        }
        styled_close(s); free(d); free(font); printf("still standing\n"); return 0;
    }
    int cut[4] = {0, 0, 0, 0}; if (getenv("CUT")) sscanf(getenv("CUT"), "%d,%d,%d,%d", cut, cut + 1, cut + 2, cut + 3);
    Styled *s = styled_open(); styled_system_fonts(s, getenv("CONF"), v[2]); styled_font(s, "own", font, fs); styled_hd(s, getenv("HD") != NULL);
    if (getenv("WHOLE")) styled_whole(s, text, text_size); else { styled_begin(s, text, header_size); feed(s, 0, count); }
    styled_place(s, w, h, 1280, 720, cut[0], cut[1], cut[2], cut[3], getenv("SCALE") ? atof(getenv("SCALE")) : 1);
    if (!strcmp(v[5], "time")) {
        double worst = 0, all = 0; int k = 0, drawn = 0; Area a;
        for (double t = atof(v[6]); t < atof(v[7]); t += 1000.0 / 24, k++) {
            double t0 = now(); if (styled_look(s, (int64_t)t, &a)) { styled_draw(s, d, a.x1 - a.x0, a.x0, a.y0, a.x1 - a.x0, a.y1 - a.y0); drawn++; }
            double dt = now() - t0; all += dt; if (dt > worst) worst = dt;
        }
        printf("%dx%d, %s to %s ms: %d frames, %d drawn anew, %.2f ms each, the longest %.1f\n", w, h, v[6], v[7], k, drawn, all / k, worst); return 0;
    }
    for (int i = 6; i < n; i++) { Area a; double t0 = now(); styled_look(s, atoll(v[i]), &a); styled_draw(s, d, w, 0, 0, w, h); char name[300]; snprintf(name, 300, "%s-%s.ppm", v[5], v[i]); picture(name, d, w, h); printf("%s ms: %d,%d to %d,%d in %.1f ms\n", v[i], a.x0, a.y0, a.x1, a.y1, now() - t0); }
    styled_close(s); free(d); free(font); return 0;
}
