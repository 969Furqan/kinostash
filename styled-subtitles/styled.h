// Subtitles as they were made (ASS): from libass's many small pictures to one, in a buffer that's shown over the film.
#ifndef STYLED_H
#define STYLED_H
#include <stddef.h>
#include <stdint.h>

typedef struct Styled Styled;
typedef struct { int x0, y0, x1, y1; } Area; // (x1 and y1 are the first ones outside)

// One is used by one thread at a time. NULL when there's no memory for it.
Styled *styled_open(void);
void styled_close(Styled *s);

// Where fonts come from that the film doesn't bring. [conf]: a fontconfig file that says where the system's are, or NULL to do without
// those. [fallback]: a font file for text that none of the others has. (Looks through all of them: that takes a while the first time.)
void styled_system_fonts(Styled *s, const char *conf, const char *fallback);
// Only that: what's found is kept in the folder [conf] names, and the next one is quick.
void styled_look_through_fonts(const char *conf);
// A font that comes with the film.
void styled_font(Styled *s, const char *name, const void *data, size_t size);

// What the film's subtitles look like (the part before their lines). Forgets the lines there were.
int styled_begin(Styled *s, const void *header, size_t size);
// One line of them, as it is in a Matroska file ("order,layer,style,...,text"). One that's there already is left out.
void styled_line(Styled *s, const void *line, size_t size, int64_t start_ms, int64_t length_ms);
// Or a whole .ass file.
int styled_whole(Styled *s, const void *script, size_t size);

// They're drawn w x h big. The film's picture (video_w x video_h) reaches so far beyond that at the top, bottom, left and right (0 mostly).
// [scale]: how big ordinary lines are, 1 as they were made (what has its place in the picture keeps its size).
void styled_place(Styled *s, int w, int h, int video_w, int video_h, int top, int bottom, int left, int right, double scale);
// The film's colours are as in HD (BT.709). Scripts that don't say otherwise were made for the older ones.
void styled_hd(Styled *s, int hd);

// Finds out what's to be seen at [ms]. 0: the same as last time. 1: something else, and [area] is what it covers (empty: nothing).
int styled_look(Styled *s, int64_t ms, Area *area);
// Draws what styled_look has found: the part of it that begins at (x, y) and is w x h big. 32 bits for each dot (red first, already
// multiplied by how solid it is), [stride] dots a line.
void styled_draw(Styled *s, uint32_t *dots, int stride, int x, int y, int w, int h);
#endif
