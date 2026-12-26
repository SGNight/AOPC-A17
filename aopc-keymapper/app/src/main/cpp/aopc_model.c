// The mapper's model: the wire format, the sensitivity model and the shared geometry.
//
// The implementation is plain C so that it can be built and run on the host, which is how
// tools/test-keymapper-native.sh checks it, and so that the library an app loads needs
// nothing but libc: an app cannot use the C++ runtime on this tree. Nothing here is
// Android's and nothing here is JNI's: the bridge in jni_bridge.c is the only file that
// knows about either.

#include "aopc_model.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

/* The number as the record writes it: rounded to three decimals, and a whole number without
 * the ".0" a double carries.
 *
 * The rounding is Java's Math.round -- a floor of the value plus a half -- and not C's
 * round(), which rounds a half away from zero: the two disagree about -0.5, and the
 * stick's direction is a number that can be negative.
 */
static double round3(double v) {
    return floor(v * 1000.0 + 0.5) / 1000.0;
}

/* The whole-number test is Java's Math.rint: a half is rounded to the even neighbour. */
static int is_whole(double v) {
    return v == rint(v);
}

/* The number as an int32, inside the range an int32 can hold.
 *
 * The cast of a double outside the range is undefined behaviour, and what it produced on
 * this compiler was a number that reads back as the smallest int there is -- so a code of
 * 1e21 became a code of -2147483648, which is a key the engine does not know.
 */
static int32_t to_int32(double v) {
    if (isnan(v)) {
        return 0; /* not a number at all, and zero is the default every field has */
    }
    if (v >= 2147483647.0) {
        return INT32_MAX;
    }
    if (v <= -2147483648.0) {
        return INT32_MIN;
    }
    return (int32_t)v;
}

/* Writes one number into the buffer, without the NUL, and returns its length.
 *
 * A whole number is written as an integer, and the rest with three decimals and the zeros
 * shaved off: "0.500" is "0.5" and "0.070" is "0.07", which is what the app's own writer
 * produced and what the engine's parser reads the same way.
 */
static size_t format_number(char* buf, size_t cap, double v) {
    const double r = round3(v);
    int n;
    if (!isfinite(r)) {
        /* A number that is not a number is not a number. The engine reads this with strtof,
         * and "nan" or "inf" in a layout is a layout the engine cannot make sense of. Zero
         * is the default every field already has. A value this large is beyond rounding
         * as well, so it lands here too. */
        n = snprintf(buf, cap, "0");
    } else if (is_whole(r) && r >= -9223372036854775808.0 && r < 9223372036854775808.0) {
        /* Inside the range of a long long. Outside it the cast is undefined behaviour, and
         * what it produced on this compiler was a number that reads back as
         * -9223372036854775808: a sensitivity of 1e60 became a nonsense one that the engine
         * accepted. */
        n = snprintf(buf, cap, "%lld", (long long)r);
    } else {
        n = snprintf(buf, cap, "%.3f", r);
        if (n > 0 && (size_t)n < cap) {
            /* Shave the zeros the fixed form leaves behind: the last digit that is not a
             * zero, and the point if it is the last one. */
            int end = n - 1;
            while (end > 0 && buf[end] == '0') {
                --end;
            }
            if (end > 0 && buf[end] == '.') {
                --end;
            }
            buf[end + 1] = '\0';
            n = end + 1;
        } else if (n > 0) {
            /* The fixed form does not fit: the number has more digits than the buffer has
             * room for, and cutting the digits changes the number -- a 1e63 came out as a
             * 1e62. The engine reads this with strtof, and strtof reads the exponent form,
             * which is short and keeps the number. */
            n = snprintf(buf, cap, "%.9g", r);
        }
    }
    if (n < 0) {
        return 0;
    }
    if ((size_t)n >= cap) {
        /* snprintf wrote what fitted and returned what it wanted. The length that goes back
         * must be the length that was written: a caller that copies more than the buffer
         * holds reads past its end. */
        return cap - 1;
    }
    return (size_t)n;
}

/* Writes one number and the separator after it. Returns the bytes written.
 *
 * The buffer may be NULL, which is how the size of the whole record is worked out before
 * anything is written.
 */
static size_t put_number(char* out, size_t cap, size_t at, double v, char sep) {
    char buf[64];
    const size_t len = format_number(buf, sizeof(buf), v);
    if (out != NULL && at + len + 1 <= cap) {
        memcpy(out + at, buf, len);
        out[at + len] = sep;
    }
    return len + 1;
}

/* The next number in a line of whitespace-separated numbers. The cursor is relative to the
 * line's own frame. */
static int next_number(const char* line, size_t len, size_t* at, double* out) {
    while (*at < len && (line[*at] == ' ' || line[*at] == '\t' || line[*at] == '\r')) {
        ++*at;
    }
    if (*at >= len) {
        return 0;
    }
    {
        char buf[64];
        char* end = NULL;
        size_t n = len - *at;
        double v;
        if (n >= sizeof(buf)) {
            n = sizeof(buf) - 1;
        }
        memcpy(buf, line + *at, n);
        buf[n] = '\0';
        v = strtod(buf, &end);
        if (end == buf) {
            return 0;
        }
        if (!isfinite(v)) {
            /* strtod reads "nan" and "inf" as numbers. A layout that carries one is
             * corrupt, and the number does not go into the record: the line ends there
             * and the fields past it keep the defaults. */
            return 0;
        }
        *at += (size_t)(end - buf);
        *out = v;
        return 1;
    }
}

size_t aopc_parse_model(const char* text, size_t len, aopc_record* out, size_t max,
                         aopc_point* points, size_t points_max, size_t* point_count,
                         int* truncated) {
    size_t count = 0;
    size_t at = 0;
    size_t read_points = 0;
    if (truncated != NULL) {
        *truncated = 0;
    }
    if (point_count != NULL) {
        *point_count = 0;
    }
    if (text == NULL || out == NULL) {
        return 0;
    }
    while (at < len) {
        /* One line, copied out so that the numbers can be read from it. */
        size_t end = at;
        size_t cursor = 0;
        /* Zeroed, so that a line with fewer than eighteen numbers is filled with the
         * defaults and not with whatever the stack held: the fields past the numbers that
         * were there are assigned from here, so an uninitialised array hands the engine a
         * garbage type -- and a garbage type makes the engine refuse the whole layout. */
        double f[20] = {0};
        int read = 0;
        char line[1024];
        size_t line_len;
        int i;
        while (end < len && text[end] != '\n') {
            ++end;
        }
        line_len = end - at;
        if (line_len >= sizeof(line)) {
            line_len = sizeof(line) - 1;
        }
        memcpy(line, text + at, line_len);
        line[line_len] = '\0';
        for (i = 0; i < 18; ++i) {
            if (!next_number(line, line_len, &cursor, &f[i])) {
                break;
            }
            read = i + 1;
        }
        if (read > 0) {
            if (count < max) {
                aopc_record* r = &out[count];
                memset(r, 0, sizeof(*r));
                r->code = to_int32(f[0]);
                r->type = to_int32(f[1]);
                r->x = f[2];
                r->y = f[3];
                r->r = f[4];
                r->dx = f[5];
                r->dy = f[6];
                r->sens_x = f[7];
                r->ms = to_int32(f[8]);
                r->stick = to_int32(f[9]);
                r->sens_y = f[10];
                r->sens_system = f[11];
                r->modifier = to_int32(f[12]);
                r->script_id = to_int32(f[13]);
                r->param_id = to_int32(f[14]);
                r->control_id = to_int32(f[15]);
                /* The pan area came after the control id, so a line that does not carry it
                 * is an older layout and gets Panda's area and not the port's automatic
                 * box: the area the player sees is the area the engine clamps to. */
                r->pan_w = read > 16 ? f[16] : AOPC_PAN_W_DEFAULT;
                r->pan_h = read > 17 ? f[17] : AOPC_PAN_H_DEFAULT;

                /* An Order's line carries its points after the eighteen numbers: the count,
                 * then each point's x, y and delay. The count is the slot the Multiply's
                 * count is in, and the type says which shape the block has. */
                if (r->type == AOPC_TYPE_ORDER) {
                    int32_t wanted = r->param_id;
                    int32_t kept = 0;
                    if (wanted < 0) {
                        wanted = 0;
                    }
                    if (wanted > AOPC_ORDER_MAX_POINTS) {
                        wanted = AOPC_ORDER_MAX_POINTS;
                    }
                    for (i = 0; i < wanted; ++i) {
                        double px = 0.0;
                        double py = 0.0;
                        double pms = 0.0;
                        if (points != NULL && read_points >= points_max) {
                            /* No room for any more: the record keeps the points it has, and
                             * the writer walks them in the same order, so a layout that does
                             * not fit is a layout with fewer points and not a layout that
                             * reads past the end of the array. */
                            break;
                        }
                        if (!next_number(line, line_len, &cursor, &px)
                                || !next_number(line, line_len, &cursor, &py)
                                || !next_number(line, line_len, &cursor, &pms)) {
                            break;
                        }
                        if (points != NULL) {
                            aopc_point* p = &points[read_points];
                            p->x = (float)px;
                            p->y = (float)py;
                            p->ms = to_int32(pms);
                            ++read_points;
                        }
                        /* The count is of the points the line really carries, and not of the
                         * ones that were kept: a NULL array counts them and does not keep
                         * them, and the record still says how many the Order has. */
                        ++kept;
                    }
                    /* The record carries the count that was really read: a line that runs
                     * out half way through its points has fewer of them, and the writer
                     * walks the points in the same order the records name them. */
                    r->param_id = kept;
                }
                /* The analog stick's own two fields are the last two of the line: the
                 * second axis, packed the way the axis codes are, and the dead zone
                 * around the centre. They come after an Order's points, because the
                 * points are the Order's own block and the line is read in the order
                 * it is written. A line that does not carry them is an older layout
                 * and gets the defaults. */
                r->deadzone = AOPC_AXIS_DEADZONE_DEFAULT;
                if (next_number(line, line_len, &cursor, &f[18])) {
                    r->axis_y_code = to_int32(f[18]);
                    if (next_number(line, line_len, &cursor, &f[19])) {
                        r->deadzone = f[19];
                    }
                }
                ++count;
            } else if (truncated != NULL) {
                /* The layout has a record the buffer cannot hold. The count alone cannot say
                 * this: a layout of exactly max records fits, and refusing it would refuse a
                 * layout the format can carry. */
                *truncated = 1;
            }
        }
        at = (end < len) ? end + 1 : len;
    }
    if (point_count != NULL) {
        *point_count = read_points;
    }
    return count;
}

/* The actions a step carries: a press, a lift and a move. The engine reads the same
 * numbers, and a step's action is what says which of them the step is. */
#define AOPC_STEP_DOWN 0
#define AOPC_STEP_UP 1

/* The steps a Multiply of the largest count can be: two for every tap. */
#define AOPC_MULTIPLY_MAX_STEPS (2 * AOPC_MULTIPLY_MAX_COUNT)

size_t aopc_expand_multiply(int32_t count, int32_t interval_ms, float x, float y, aopc_step* out,
                             size_t max) {
    int32_t k;
    int32_t taps;

    if (count <= 0) {
        /* Zero is the default and not a count of nothing: a control that swallows the key
         * and does nothing is worse than no control at all. */
        count = AOPC_MULTIPLY_DEFAULT_COUNT;
    }
    if (count > AOPC_MULTIPLY_MAX_COUNT) {
        /* Refused and not carried: a record that claims fifty thousand taps must not
         * become a timeline of a hundred thousand steps, so nothing is written and the
         * caller is told there is no timeline. */
        return 0;
    }
    if (interval_ms < AOPC_MULTIPLY_TAP_MS) {
        /* The floor is the tap's length: the engine turns a press onto a live finger into
         * a move and not into a press, so two taps that overlap are one tap and a drag. */
        interval_ms = AOPC_MULTIPLY_TAP_MS;
    }
    taps = count;
    if (out == NULL || max < (size_t)taps * 2u) {
        return 0;
    }
    for (k = 0; k < taps; ++k) {
        /* The offset is worked out in a long and kept inside the range an int32 can
         * hold: an interval of a corrupt record could carry the sum past the end of the
         * range, and the cast of a number outside it is undefined behaviour. */
        const int64_t at = (int64_t)k * (int64_t)interval_ms;
        aopc_step* down = &out[k * 2];
        aopc_step* up = &out[k * 2 + 1];
        down->offset_ms = to_int32((double)at);
        down->action = AOPC_STEP_DOWN;
        down->x = x;
        down->y = y;
        down->param = 0;
        up->offset_ms = to_int32((double)(at + AOPC_MULTIPLY_TAP_MS));
        up->action = AOPC_STEP_UP;
        up->x = x;
        up->y = y;
        up->param = 0;
    }
    return (size_t)taps * 2u;
}

/* The steps of a Multiply record, and the count they stand for.
 *
 * The count is the model's fifteenth number -- the slot the wire keeps for the parameter
 * block -- and zero means the default of three. A count the library refuses leaves no
 * steps and no count: the timeline is empty, and the engine drops a binding whose
 * timeline is empty.
 */
static size_t multiply_expand(const aopc_record* b, aopc_step* out, size_t max, int32_t* count) {
    const int32_t wanted = b->param_id > 0 ? b->param_id : AOPC_MULTIPLY_DEFAULT_COUNT;
    const size_t steps = aopc_expand_multiply(wanted, b->ms, (float)b->x, (float)b->y, out, max);
    if (count != NULL) {
        *count = steps > 0 ? wanted : 0;
    }
    return steps;
}

size_t aopc_expand_order(const aopc_point* points, size_t count, aopc_step* out, size_t max) {
    size_t k;
    int64_t at = 0;

    if (count == 0) {
        /* Zero is the default and not a count of nothing: a control that swallows the key
         * and does nothing is worse than no control at all. */
        count = AOPC_ORDER_DEFAULT_POINTS;
    }
    if (count > AOPC_ORDER_MAX_POINTS) {
        /* Refused and not carried: a record that claims a thousand points must not become a
         * timeline of two thousand steps, so nothing is written and the caller is told
         * there is no timeline. */
        return 0;
    }
    if (points == NULL || out == NULL || max < count * 2u) {
        return 0;
    }
    for (k = 0; k < count; ++k) {
        int32_t wait = points[k].ms;
        aopc_step* down = &out[k * 2];
        aopc_step* up = &out[k * 2 + 1];
        if (wait < AOPC_ORDER_MIN_INTERVAL_MS) {
            /* The floor is the tap's length: the engine turns a press onto a live finger
             * into a move and not into a press, so a point that fires before the previous
             * one's finger has lifted is not a tap at all. */
            wait = AOPC_ORDER_MIN_INTERVAL_MS;
        }
        if (wait > AOPC_ORDER_MAX_INTERVAL_MS) {
            wait = AOPC_ORDER_MAX_INTERVAL_MS;
        }
        /* The first point waits its own delay from the press, and every one after that
         * waits its own delay from the previous point's lift. The offset is worked out in a
         * long and kept inside the range an int32 can hold: a delay of a corrupt record
         * could carry the sum past the end of the range, and the cast of a number outside
         * it is undefined behaviour. */
        at = (k == 0) ? (int64_t)wait : at + (int64_t)AOPC_MULTIPLY_TAP_MS + (int64_t)wait;
        down->offset_ms = to_int32((double)at);
        down->action = AOPC_STEP_DOWN;
        down->x = points[k].x;
        down->y = points[k].y;
        down->param = 0;
        up->offset_ms = to_int32((double)(at + AOPC_MULTIPLY_TAP_MS));
        up->action = AOPC_STEP_UP;
        up->x = points[k].x;
        up->y = points[k].y;
        up->param = 0;
    }
    return count * 2u;
}

/* The steps of an Order record, and the count of points they stand for.
 *
 * The points are the ones the record names, in the order the records appear: the writer
 * walks them the same way, so the record's count and the array agree.
 */
static size_t order_expand(const aopc_record* b, const aopc_point* points, size_t point_count,
                            aopc_step* out, size_t max, int32_t* count) {
    size_t steps;
    int32_t wanted = b->param_id;
    if (wanted < 0) {
        wanted = 0;
    }
    if ((size_t)wanted > point_count) {
        wanted = (int32_t)point_count;
    }
    if (wanted == 0) {
        /* An Order with no points has no timeline, and a binding whose timeline is empty
         * is one the engine drops. */
        if (count != NULL) {
            *count = 0;
        }
        return 0;
    }
    steps = aopc_expand_order(points, (size_t)wanted, out, max);
    if (count != NULL) {
        *count = steps > 0 ? wanted : 0;
    }
    return steps;
}

/* The timeline of a Multiply: its id, the two phase counts and the steps.
 *
 * The buffer may be NULL, which is how the size of the timeline is worked out before
 * anything is written -- the same two passes the rest of the spec uses, and the same
 * numbers, so the size and the text cannot disagree.
 */
static size_t put_timeline(char* out, size_t cap, size_t at, int32_t id, const aopc_step* steps,
                           size_t count) {
    size_t i;
    at += put_number(out, cap, at, (double)id, ' ');
    /* A Multiply's steps all play while the key is held, so they are the down phase and
     * the up phase is empty: the engine simply lets the finger go. */
    at += put_number(out, cap, at, (double)count, ' ');
    at += put_number(out, cap, at, 0.0, '\n');
    for (i = 0; i < count; ++i) {
        at += put_number(out, cap, at, (double)steps[i].offset_ms, ' ');
        at += put_number(out, cap, at, (double)steps[i].action, ' ');
        at += put_number(out, cap, at, (double)steps[i].x, ' ');
        at += put_number(out, cap, at, (double)steps[i].y, ' ');
        at += put_number(out, cap, at, (double)steps[i].param, '\n');
    }
    return at;
}

/* The timeline a record plays: its count and its steps.
 *
 * A Multiply and an Order both play a timeline, and the ids are handed out in the order
 * the records appear -- the same order the timelines are written behind them. The points
 * are the Order's, and the writer walks them the way the parser filled them: in the order
 * the records that name them appear.
 *
 * @param point_at the points the records before this one have used. It is moved on by the
 *        points this record takes.
 * @return true when the record plays a timeline, and false when it does not.
 */
static int record_timeline(const aopc_record* b, const aopc_point* points, size_t point_count,
                           size_t* point_at, aopc_step* out, size_t max, size_t* step_count,
                           int32_t* param) {
    *param = b->param_id;
    *step_count = 0;
    if (b->type == AOPC_TYPE_MULTIPLY) {
        *step_count = multiply_expand(b, out, max, param);
        return 1;
    }
    if (b->type == AOPC_TYPE_ORDER) {
        const size_t used = *point_at;
        const size_t left = (used < point_count) ? (point_count - used) : 0;
        *step_count = order_expand(b, points != NULL ? points + used : NULL, left, out, max, param);
        *point_at = used + (size_t)(*param > 0 ? *param : 0);
        return 1;
    }
    return 0;
}

size_t aopc_write_spec(const aopc_record* records, size_t count, const aopc_point* points,
                        size_t point_count, char* out, size_t cap) {
    /* The size is worked out first, so a buffer that is too small is left alone and the
     * caller can ask again with a big enough one. The NUL is part of the size: the text
     * is a C string, and the caller reads it as one. */
    size_t needed = 0;
    size_t at = 0;
    size_t i;
    size_t timelines = 0;
    size_t timeline_id = 0;
    /* Whether the layout holds an analog stick. It decides the version of the wire:
     * the analog stick's own two fields are in the new version only, and a layout
     * without one is written in the version before -- so an app that is newer than the
     * engine still works with it. The two halves of the mapper are pushed together, but
     * the app is also built and installed on its own, and a layout the engine refuses
     * is a mapping that has stopped working. */
    int has_analog = 0;
    /* The points the records have used: they are named in the order the records appear,
     * and so they are walked. */
    size_t point_at = 0;
    char head[64];
    int head_len;
    aopc_step steps[AOPC_MULTIPLY_MAX_STEPS];

    /* The header carries two counts: the bindings, and the timelines that come behind
     * them. The engine reads the bindings first and the timelines after them, and a
     * count that does not match what follows is a layout it refuses. */
    for (i = 0; i < count; ++i) {
        if (records[i].type == AOPC_TYPE_MULTIPLY || records[i].type == AOPC_TYPE_ORDER) {
            ++timelines;
        }
        if (records[i].type == AOPC_TYPE_ANALOG_STICK) {
            has_analog = 1;
        }
    }
    if (has_analog) {
        head_len = snprintf(head, sizeof(head), "AOPCKEYMAP7 %zu %zu\n", count, timelines);
    } else {
        head_len = snprintf(head, sizeof(head), "AOPCKEYMAP6 %zu %zu\n", count, timelines);
    }
    needed += (size_t)head_len;

    for (i = 0; i < count; ++i) {
        const aopc_record* b = &records[i];
        double left = 0.0;
        double top = 0.0;
        double right = 1.0;
        double bottom = 1.0;
        /* The two slots the wire has kept for the macro engine. A Multiply and an Order use
         * them: the script's slot carries the id of the timeline the binding plays, and the
         * parameter block's the count. The writer is the translator between the model's
         * numbers and the wire's, and it is the only thing that knows both. */
        int32_t script = b->script_id;
        int32_t param = b->param_id;
        size_t step_count = 0;
        /* A record with no area -- an older one, or one built by hand -- gets Panda's area
         * and not a degenerate one: a rectangle with no width is not a place to look around
         * in, and the engine would refuse it and fall back to the automatic box. */
        aopc_pan_rect(b->x, b->y, b->pan_w > 0.0 ? b->pan_w : AOPC_PAN_W_DEFAULT,
                      b->pan_h > 0.0 ? b->pan_h : AOPC_PAN_H_DEFAULT, &left, &top, &right,
                      &bottom);
        /* The expander is what says whether the timeline can be built at all: a count above
         * the bound leaves no steps, and a binding whose timeline is empty is one the
         * engine drops. */
        if (record_timeline(b, points, point_count, &point_at, steps, AOPC_MULTIPLY_MAX_STEPS,
                            &step_count, &param)) {
            ++timeline_id;
            script = (int32_t)timeline_id;
        }
        needed += put_number(NULL, 0, 0, (double)b->code, ' ');
        needed += put_number(NULL, 0, 0, (double)b->type, ' ');
        needed += put_number(NULL, 0, 0, b->x, ' ');
        needed += put_number(NULL, 0, 0, b->y, ' ');
        needed += put_number(NULL, 0, 0, b->r, ' ');
        needed += put_number(NULL, 0, 0, b->dx, ' ');
        needed += put_number(NULL, 0, 0, b->dy, ' ');
        /* The system sensitivity is folded in here: the record carries the product, and the
         * stored values stay as the user set them. The product is capped, because the
         * engine reads the sensitivity raw and a product of 25 moves the look twenty-five
         * screen pixels for every mouse pixel. */
        needed += put_number(NULL, 0, 0, aopc_sensitivity_signed_clamp(b->sens_x * b->sens_system), ' ');
        needed += put_number(NULL, 0, 0, (double)b->ms, ' ');
        needed += put_number(NULL, 0, 0, (double)b->stick, ' ');
        needed += put_number(NULL, 0, 0, aopc_sensitivity_signed_clamp(b->sens_y * b->sens_system), ' ');
        needed += put_number(NULL, 0, 0, (double)b->modifier, ' ');
        /* The script and the parameter block are the macro engine's, and the macro engine
         * does not exist yet -- but a Multiply and an Order play a timeline, and they use
         * the two slots for the timeline's id and the count. The control id is what the
         * overlay's state comes back keyed on. */
        needed += put_number(NULL, 0, 0, (double)script, ' ');
        needed += put_number(NULL, 0, 0, (double)param, ' ');
        needed += put_number(NULL, 0, 0, (double)b->control_id, ' ');
        /* The pan area's four edges. The engine clamps the look to them. */
        needed += put_number(NULL, 0, 0, left, ' ');
        needed += put_number(NULL, 0, 0, top, ' ');
        needed += put_number(NULL, 0, 0, right, ' ');
        needed += put_number(NULL, 0, 0, bottom, has_analog ? ' ' : '\n');
        if (has_analog) {
            /* The analog stick's own two fields: the second axis and the dead zone. */
            needed += put_number(NULL, 0, 0, (double)b->axis_y_code, ' ');
            needed += put_number(NULL, 0, 0, b->deadzone, '\n');
        }
    }
    /* The timelines, behind the bindings: one for every Multiply and every Order, in the
     * order the bindings point at them. */
    timeline_id = 0;
    point_at = 0;
    for (i = 0; i < count; ++i) {
        const aopc_record* b = &records[i];
        size_t step_count = 0;
        int32_t param = 0;
        if (!record_timeline(b, points, point_count, &point_at, steps, AOPC_MULTIPLY_MAX_STEPS,
                             &step_count, &param)) {
            continue;
        }
        ++timeline_id;
        needed += put_timeline(NULL, 0, 0, (int32_t)timeline_id, steps, step_count);
    }
    if (out == NULL || cap < needed + 1) {
        return needed + 1;
    }

    memcpy(out, head, (size_t)head_len);
    at = (size_t)head_len;
    timeline_id = 0;
    point_at = 0;
    for (i = 0; i < count; ++i) {
        const aopc_record* b = &records[i];
        double left = 0.0;
        double top = 0.0;
        double right = 1.0;
        double bottom = 1.0;
        int32_t script = b->script_id;
        int32_t param = b->param_id;
        size_t step_count = 0;
        aopc_pan_rect(b->x, b->y, b->pan_w > 0.0 ? b->pan_w : AOPC_PAN_W_DEFAULT,
                      b->pan_h > 0.0 ? b->pan_h : AOPC_PAN_H_DEFAULT, &left, &top, &right,
                      &bottom);
        if (record_timeline(b, points, point_count, &point_at, steps, AOPC_MULTIPLY_MAX_STEPS,
                            &step_count, &param)) {
            ++timeline_id;
            script = (int32_t)timeline_id;
        }
        at += put_number(out, cap, at, (double)b->code, ' ');
        at += put_number(out, cap, at, (double)b->type, ' ');
        at += put_number(out, cap, at, b->x, ' ');
        at += put_number(out, cap, at, b->y, ' ');
        at += put_number(out, cap, at, b->r, ' ');
        at += put_number(out, cap, at, b->dx, ' ');
        at += put_number(out, cap, at, b->dy, ' ');
        /* The same cap as the sizing pass above: the engine reads the sensitivity raw. */
        at += put_number(out, cap, at, aopc_sensitivity_signed_clamp(b->sens_x * b->sens_system), ' ');
        at += put_number(out, cap, at, (double)b->ms, ' ');
        at += put_number(out, cap, at, (double)b->stick, ' ');
        at += put_number(out, cap, at, aopc_sensitivity_signed_clamp(b->sens_y * b->sens_system), ' ');
        at += put_number(out, cap, at, (double)b->modifier, ' ');
        at += put_number(out, cap, at, (double)script, ' ');
        at += put_number(out, cap, at, (double)param, ' ');
        at += put_number(out, cap, at, (double)b->control_id, ' ');
        at += put_number(out, cap, at, left, ' ');
        at += put_number(out, cap, at, top, ' ');
        at += put_number(out, cap, at, right, ' ');
        at += put_number(out, cap, at, bottom, has_analog ? ' ' : '\n');
        if (has_analog) {
            at += put_number(out, cap, at, (double)b->axis_y_code, ' ');
            at += put_number(out, cap, at, b->deadzone, '\n');
        }
    }
    timeline_id = 0;
    point_at = 0;
    for (i = 0; i < count; ++i) {
        const aopc_record* b = &records[i];
        size_t step_count = 0;
        int32_t param = 0;
        if (!record_timeline(b, points, point_count, &point_at, steps, AOPC_MULTIPLY_MAX_STEPS,
                             &step_count, &param)) {
            continue;
        }
        ++timeline_id;
        at = put_timeline(out, cap, at, (int32_t)timeline_id, steps, step_count);
    }
    /* The NUL after the last record: a buffer that is not zeroed and is not terminated here
     * hands the reader whatever was in the heap after it. */
    out[needed] = '\0';
    return needed + 1;
}

double aopc_sensitivity_clamp(double v) {
    if (v < AOPC_SENS_MIN) {
        return AOPC_SENS_MIN;
    }
    return v > AOPC_SENS_MAX ? AOPC_SENS_MAX : v;
}

double aopc_sensitivity_signed_clamp(double v) {
    /* The sign is the player's: the system slider is a signed axis, so a negative value
     * is an inverted look and not a mistake. Only the magnitude is capped, and the cap is
     * the app's own maximum -- the engine uses the number raw. */
    if (v < 0.0) {
        return v < -AOPC_SENS_MAX ? -AOPC_SENS_MAX : v;
    }
    return v > AOPC_SENS_MAX ? AOPC_SENS_MAX : v;
}

int aopc_sensitivity_position(double v) {
    /* The same shape as aopc_system_position, and the same two range checks: a double
     * outside the int range cast to an int is undefined behaviour, and what it produced
     * on this compiler was the smallest int there is -- so a value of 1e300 came back as
     * the BOTTOM of the slider instead of the top. */
    const int p = to_int32(floor((v - AOPC_SENS_MIN) / AOPC_SENS_STEP + 0.5));
    return p < 0 ? 0 : (p > AOPC_SENS_STEPS ? AOPC_SENS_STEPS : p);
}

double aopc_sensitivity_value(int p) {
    return AOPC_SENS_MIN + p * AOPC_SENS_STEP;
}

double aopc_system_value(int p) {
    /* A multiplier's own grid: the step is the step, so the middle of the slider is
     * exactly 1.0 and every value the slider can show is a value it can store. */
    return AOPC_SYSTEM_MIN + p * AOPC_SYSTEM_STEP;
}

int aopc_system_position(double v) {
    /* The same shape as aopc_sensitivity_position, and the two range checks that one
     * has are what this was missing: a double outside the int range cast to an int is
     * undefined behaviour, and the position it produced was off the slider the app's
     * own sheet uses. */
    const int p = to_int32(floor((v - AOPC_SYSTEM_MIN) / AOPC_SYSTEM_STEP + 0.5));
    return p < 0 ? 0 : (p > AOPC_SYSTEM_STEPS ? AOPC_SYSTEM_STEPS : p);
}

double aopc_panda_system_multiplier(double offset) {
    /* Android's own pointer-speed scale: -10 is the slowest pointer speed the system has
     * and +5 the fastest. An offset outside it is not a pointer speed, and it is brought
     * back onto the scale before the curve is applied -- so the result is always a
     * multiplier the slider can show. */
    const double v = offset < AOPC_PANDA_SYSTEM_MIN ? AOPC_PANDA_SYSTEM_MIN
                     : (offset > AOPC_PANDA_SYSTEM_MAX ? AOPC_PANDA_SYSTEM_MAX : offset);
    /* Panda's own curve, from its own code: 2^(offset/4). The offset 0 is the multiplier
     * 1.0, the offset -10 is 0.177 and the offset +5 is 2.378. */
    return exp2(v / 4.0);
}

int aopc_system_steps(void) {
    /* The slider's own length, so the app does not have to keep a copy of it: two
     * copies of a length are two lengths that drift, and a slider whose ends are not
     * the model's ends is a slider that lies at both ends. */
    return AOPC_SYSTEM_STEPS;
}

int aopc_interval_position(int ms) {
    /* One position per millisecond, so the position IS the interval above the floor. */
    int p = ms - AOPC_INTERVAL_MIN;
    if (p < 0) {
        p = 0;
    }
    if (p > AOPC_INTERVAL_MAX - AOPC_INTERVAL_MIN) {
        p = AOPC_INTERVAL_MAX - AOPC_INTERVAL_MIN;
    }
    return p;
}

int aopc_interval_value(int position) {
    int p = position;
    if (p < 0) {
        p = 0;
    }
    if (p > AOPC_INTERVAL_MAX - AOPC_INTERVAL_MIN) {
        p = AOPC_INTERVAL_MAX - AOPC_INTERVAL_MIN;
    }
    return AOPC_INTERVAL_MIN + p;
}

int aopc_interval_min(void) {
    return AOPC_INTERVAL_MIN;
}

int aopc_interval_steps(void) {
    return AOPC_INTERVAL_MAX - AOPC_INTERVAL_MIN;
}

double aopc_sens_min(void) {
    return AOPC_SENS_MIN;
}

double aopc_sens_max(void) {
    return AOPC_SENS_MAX;
}

double aopc_system_min(void) {
    return AOPC_SYSTEM_MIN;
}

double aopc_system_max(void) {
    return AOPC_SYSTEM_MAX;
}

double aopc_pan_min(void) {
    return AOPC_PAN_MIN;
}

double aopc_pan_max(void) {
    return AOPC_PAN_MAX;
}

int aopc_pan_steps(void) {
    return AOPC_PAN_STEPS;
}

double aopc_physical(double screen_dpi, int mouse_dpi) {
    if (screen_dpi <= 0.0 || mouse_dpi <= 0) {
        return 1.0;
    }
    return aopc_sensitivity_clamp(screen_dpi / (double)mouse_dpi);
}

double aopc_clamp(double v, double low, double high) {
    return v < low ? low : (v > high ? high : v);
}

double aopc_pan_room_x(double x) {
    /* The anchor is the engine's own, and the engine clamps it to the screen before it
     * reads the rectangle (GameKeyMapper.cpp: clampf(binding.x, 0, 1)). The library
     * clamps it the same way, so the room this reports is the room the engine gives. */
    const double a = x < 0.0 ? 0.0 : (x > 1.0 ? 1.0 : x);
    return a < 1.0 - a ? a : 1.0 - a;
}

double aopc_pan_room_y(double y) {
    const double a = y < 0.0 ? 0.0 : (y > 1.0 ? 1.0 : y);
    return a < 1.0 - a ? a : 1.0 - a;
}

int aopc_pan_w_position(double w) {
    /* The same range check as aopc_sensitivity_position: a double outside the int range
     * cast to an int is undefined behaviour, and it came back as the smallest int there
     * is -- so a value of 1e300 came back as the narrowest area instead of the widest. */
    int p = to_int32(floor((w - AOPC_PAN_MIN) / AOPC_PAN_STEP + 0.5));
    return p < 0 ? 0 : (p > AOPC_PAN_STEPS ? AOPC_PAN_STEPS : p);
}

double aopc_pan_w_value(int p) {
    if (p < 0) {
        p = 0;
    }
    if (p > AOPC_PAN_STEPS) {
        p = AOPC_PAN_STEPS;
    }
    return AOPC_PAN_MIN + p * AOPC_PAN_STEP;
}

int aopc_pan_h_position(double h) {
    return aopc_pan_w_position(h);
}

double aopc_pan_h_value(int p) {
    return aopc_pan_w_value(p);
}

void aopc_pan_rect(double x, double y, double w, double h, double* left, double* top,
                   double* right, double* bottom) {
    /* The area is centred on the anchor, and an edge that would fall off the screen is
     * pulled back onto it: an area that reaches past the screen is an area the screen
     * cuts, and the engine reads the edges as they are written here.
     *
     * The anchor is clamped first, the way the engine clamps it. An anchor off the
     * screen made the edges cross -- a left edge of 0 and a right edge of -0.3 -- and
     * the engine discards a rectangle that does not hold its own anchor. */
    const double ax = x < 0.0 ? 0.0 : (x > 1.0 ? 1.0 : x);
    const double ay = y < 0.0 ? 0.0 : (y > 1.0 ? 1.0 : y);
    double l = ax - w / 2.0;
    double r = ax + w / 2.0;
    double t = ay - h / 2.0;
    double b = ay + h / 2.0;
    if (l < 0.0) {
        l = 0.0;
    }
    if (t < 0.0) {
        t = 0.0;
    }
    if (r > 1.0) {
        r = 1.0;
    }
    if (b > 1.0) {
        b = 1.0;
    }
    if (left != NULL) {
        *left = l;
    }
    if (top != NULL) {
        *top = t;
    }
    if (right != NULL) {
        *right = r;
    }
    if (bottom != NULL) {
        *bottom = b;
    }
}

double aopc_pan_room_x_area(double x, double w) {
    /* The automatic room and the area's half, whichever is smaller: an area bigger than
     * the screen has no more room than the screen does. */
    double half = w / 2.0;
    double room = aopc_pan_room_x(x);
    if (half < room) {
        room = half;
    }
    return room;
}

double aopc_pan_room_y_area(double y, double h) {
    double half = h / 2.0;
    double room = aopc_pan_room_y(y);
    if (half < room) {
        room = half;
    }
    return room;
}

double aopc_radius_for(double size_dp, double density, double screen_span) {
    if (screen_span <= 0.0) {
        return 0.0;
    }
    return (size_dp * density) / (2.0 * screen_span);
}
