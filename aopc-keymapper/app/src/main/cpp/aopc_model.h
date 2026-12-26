// The mapper's model, in the app's own native library.
//
// WHAT THIS IS. The layout model and the arithmetic that goes with it: the wire format the
// engine reads, the sensitivity model, the geometry the overlay and the look share. It lives
// in the app's own .so and not in the framework, because a change to any of it must not cost
// an Android build and a reboot -- the mapper is iterated on every day, and the tree is not.
//
// WHY IT IS C. An app's native library cannot use the C++ runtime on this tree: the NDK
// sysroot Soong generates carries a stub of it and no libc++, and an app's linker namespace
// cannot see the platform's own libc++.so. So the library is C99 with no dependency beyond
// libc, and the JNI bridge is C as well. It costs a little and it removes a whole class of
// "the APK will not load" failures.
//
// WHY IT IS TEXT. The model crosses the JNI boundary as text: one record per line, the fields
// in the order the model has. A binary layout would be faster and would be one more thing to
// get wrong in two languages; a text record can be read in a logcat line, and the engine's
// own parser reads text of exactly this shape.
//
// The core here is plain C with no Android and no JNI in it, so it can be built and run on
// the host: tools/test-keymapper-native.sh compiles it and checks what it computes. Only
// jni_bridge.c knows what a JNIEnv is.
//
// THE RULES OF THE HOUSE. Nothing here touches the input thread, nothing here holds state
// between calls, and nothing here touches the engine's own copy of the model: this is the
// app's arithmetic, and the engine still owns the injection.

#ifndef AOPC_AOPC_MODEL_H
#define AOPC_AOPC_MODEL_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/** How many records a layout may carry. A layout with more is refused, not truncated. */
#define AOPC_MAX_RECORDS 1024

/** One binding: the fields the model carries.
 *
 * The order is the wire format's order, with the system sensitivity added: the writer folds
 * it into the two sensitivities and drops it, so the record the engine reads has the wire
 * format's fifteen fields and the model has sixteen.
 */
typedef struct {
    int32_t code;
    int32_t type;
    double x;
    double y;
    double r;
    double dx;
    double dy;
    double sens_x;
    int32_t ms;
    int32_t stick;
    double sens_y;
    /** The system sensitivity: the multiplier over both axes, folded in at write time. */
    double sens_system;
    int32_t modifier;
    int32_t script_id;
    int32_t param_id;
    int32_t control_id;
    /**
     * The area the look may pan inside, as a fraction of the screen.
     *
     * <p>It is the width and the height and not the four edges, because the area is
     * centred on the anchor: the edges are worked out at write time, and they are what the
     * engine reads. See {@link aopc_pan_rect}.
     */
    double pan_w;
    double pan_h;
    /**
     * The second axis of an analog stick, packed the way the axis codes are packed.
     *
     * <p>It is zero for a record that is not an analog stick, and the code itself
     * carries the first axis.
     */
    int32_t axis_y_code;
    /**
     * The dead zone of an analog stick: the radius the axes have to leave before the
     * stick moves at all.
     *
     * <p>It is Panda's own number, and it is a radius and not a pair of squares: a
     * stick pushed diagonally has to travel further to leave the zone than one pushed
     * straight.
     */
    double deadzone;
} aopc_record;

/**
 * The Order: a control that taps its points in sequence, one press.
 *
 * <p>It is a timeline the app has already expanded, like the Multiply: the engine never
 * sees a point or a delay, only the steps the library writes out.
 */
#define AOPC_TYPE_ORDER 12

/**
 * The analog stick: a stick whose direction comes from a gamepad's axes.
 *
 * <p>The number is the engine's own: the type is read as a number, and this is the
 * number after the precise aim's.
 */
#define AOPC_TYPE_ANALOG_STICK 15

/**
 * The dead zone of an analog stick, as a fraction of the axes' full travel.
 *
 * <p>It is Panda's own number.
 */
#define AOPC_AXIS_DEADZONE_DEFAULT 0.18

/**
 * How many points an Order may have.
 *
 * <p>Panda Mouse Pro's Order is a group of sub-controls, and ten is as many as the sheet
 * can show and the player can place.
 */
#define AOPC_ORDER_MAX_POINTS 10

/**
 * How many points an Order has when the record does not say.
 *
 * <p>Two: a sequence of one point is a tap, and the Multiply is the control that taps.
 */
#define AOPC_ORDER_DEFAULT_POINTS 2

/**
 * The delay before a point fires, in milliseconds, when the record does not say.
 *
 * <p>It is Panda Mouse Pro's own: its Order waits 200 ms between its points.
 */
#define AOPC_ORDER_DEFAULT_INTERVAL_MS 200

/**
 * The delay's floor, in milliseconds.
 *
 * <p>It is the tap's length, for the Multiply's reason: the engine turns a press onto a
 * live finger into a move and not into a press, so a point that fires before the previous
 * one's finger has lifted is not a tap at all.
 */
#define AOPC_ORDER_MIN_INTERVAL_MS 40

/** The delay's ceiling, in milliseconds: Panda Mouse Pro's own. */
#define AOPC_ORDER_MAX_INTERVAL_MS 1000

/**
 * One point of an Order: where it taps and how long it waits before it does.
 */
typedef struct {
    /** The place, a fraction of the screen, like a binding's own x and y. */
    float x;
    float y;
    /** The wait before the point fires, in milliseconds. */
    int32_t ms;
} aopc_point;

/**
 * How many points a layout may carry in all.
 *
 * <p>It is the most records a layout can hold times the most points an Order can have: the
 * points of every Order, and the array they are read into.
 */
#define AOPC_MAX_POINTS (AOPC_MAX_RECORDS * AOPC_ORDER_MAX_POINTS)

/**
 * Reads the model text: one record per line, the fields in the order above.
 *
 * A line that does not parse is skipped, and a line that is short is filled with the
 * defaults: a malformed record must not take the whole layout with it.
 *
 * <p>An Order's line carries its points after the eighteen numbers: the count, then each
 * point's x, y and delay. The points are read into their own array, in the order the
 * records appear, and the record's count says how many of them are its own. A count that
 * is above the bound is cut down to it, and the record carries the count that was really
 * read.
 *
 * @param points the points, at most @p points_max of them. It may be NULL when the layout
 *        holds no Order, and then the points are counted and not kept.
 * @param point_count set to how many points were read. It may be NULL.
 * @param truncated set to 1 when the text holds more records than @p max, and to 0
 *        otherwise. It may be NULL. A layout of exactly @p max records fits and is not
 *        truncated: the count alone cannot say that, and refusing a layout the format can
 *        carry is a bug of its own.
 * @return how many records were read. It is the number of lines that parsed, and it is
 *         never more than @p max: a layout that does not fit is refused by the caller.
 */
size_t aopc_parse_model(const char* text, size_t len, aopc_record* out, size_t max,
                         aopc_point* points, size_t points_max, size_t* point_count, int* truncated);

/**
 * The wire format the engine reads: the header, the records and the timelines.
 *
 * The numbers are rounded to three decimals -- finer than a screen pixel -- and a whole
 * number is written without the ".0" a double carries. The engine reads the fields with
 * strtof, so "1" and "1.0" mean the same thing.
 *
 * <p>The points are the Orders', in the order the records that name them appear: a record's
 * own count says how many of them are its own.
 *
 * @return the number of bytes the text needs, the NUL included. A buffer that is too small
 *         is left alone, so the caller can ask again with a big enough one.
 */
size_t aopc_write_spec(const aopc_record* records, size_t count, const aopc_point* points,
                        size_t point_count, char* out, size_t cap);

/**
 * The Multiply: a control that taps its point while its key is held.
 *
 * <p>The app expands it and the engine plays it. The engine never sees a count, an
 * interval or a Multiply -- it sees the steps the library writes out -- so the count and
 * the interval are the model's numbers and the timeline is the wire's.
 */
#define AOPC_TYPE_MULTIPLY 11

/** How many times a Multiply taps its point when the record does not say. */
#define AOPC_MULTIPLY_DEFAULT_COUNT 3

/**
 * How many taps a Multiply may make.
 *
 * <p>A count above this is refused and not carried: a record that claims fifty thousand
 * taps must not become a timeline of a hundred thousand steps.
 */
#define AOPC_MULTIPLY_MAX_COUNT 50

/**
 * How long a tap is, in milliseconds.
 *
 * <p>It is the interval's floor as well, because the engine turns a press onto a live
 * finger into a move and not into a press: two taps that overlap are one tap and a drag.
 */
#define AOPC_MULTIPLY_TAP_MS 40

/**
 * One step of a timeline: when it runs, what it does and where.
 *
 * <p>The action is 0 for a press, 1 for a lift and 2 for a move -- the numbers the engine
 * reads. The point is a fraction of the screen, like a binding's own x and y.
 */
typedef struct {
    int32_t offset_ms;
    int32_t action;
    float x;
    float y;
    int32_t param;
} aopc_step;

/**
 * Expands a Multiply into the steps a timeline is made of.
 *
 * <p>Every tap is a press at the tap's own offset and a lift AOPC_MULTIPLY_TAP_MS later,
 * both at the point. A count of zero or less is the default of three, and a count above
 * AOPC_MULTIPLY_MAX_COUNT is refused: nothing is written and zero is returned.
 *
 * <p>An interval below the tap's length is raised to it, so two taps never overlap.
 *
 * @param out the steps, at most @p max of them. It may be NULL, and then nothing is
 *        written.
 * @return how many steps were written: two for every tap.
 */
size_t aopc_expand_multiply(int32_t count, int32_t interval_ms, float x, float y, aopc_step* out,
                             size_t max);

/**
 * Expands an Order into the steps a timeline is made of.
 *
 * <p>Every point is a press at its own place and a lift AOPC_MULTIPLY_TAP_MS later, and the
 * points come in the order they are given: an Order is a sequence, and the order is the
 * point of it.
 *
 * <p>A point fires after its own delay: the first one after the press, and every one after
 * that after the previous point's finger has lifted. A delay below the tap's length is
 * raised to it, so two points never overlap.
 *
 * @param points the points, in the order they are tapped.
 * @param count how many there are. Zero or less is the default of two, and a count above
 *        AOPC_ORDER_MAX_POINTS is refused: nothing is written and zero is returned.
 * @param out the steps, at most @p max of them. It may be NULL, and then nothing is
 *        written.
 * @return how many steps were written: two for every point.
 */
size_t aopc_expand_order(const aopc_point* points, size_t count, aopc_step* out, size_t max);

/**
 * The sensitivity model.
 *
 * A sensitivity is the number of screen pixels the touch moves for every mouse pixel the
 * mouse moves: 1.0 tracks the mouse one to one, 0.5 is half as fast. The vertical is a
 * number of its own, because a 16:9 desktop is not square.
 *
 * The system sensitivity is a multiplier over both axes, not an offset: 1 leaves the look as
 * it is and 0.5 halves it.
 *
 * Its slider is a grid of multipliers, and the neutral is ON the grid and in the middle of
 * it: one step is 0.05, the range is -1 to 3, and 1.0 is the fortieth step. The grid used
 * to be Panda's own -- the offset from -10 to +5 in steps of 0.15, which is the shape of
 * the system's pointer speed and NOT the shape of a multiplier -- and 1.0 was not on it:
 * the nearest points were 0.95 and 1.10, so the panel said 0.95 while the engine ran 1.00,
 * and the middle of the slider was -2.5, which is an INVERTED look at two and a half times
 * the speed. Measured on the port before the change: the engine's own record held
 * "0.62 0.62 0.053 0 0 -2.8" for the look. A multiplier's own grid is the fix.
 */
#define AOPC_SENS_MIN 0.1
#define AOPC_SENS_MAX 5.0
#define AOPC_SENS_STEP 0.05
#define AOPC_SENS_STEPS 98
#define AOPC_SYSTEM_STEPS 80
#define AOPC_SYSTEM_MIN -1.0
#define AOPC_SYSTEM_MAX 3.0
#define AOPC_SYSTEM_STEP 0.05

/** A sensitivity the slider can actually show. */
double aopc_sensitivity_clamp(double value);

/**
 * A sensitivity, capped in magnitude and with its sign kept.
 *
 * <p>The engine uses the sensitivity raw: it clamps the position, the radius and the
 * interval, and not the sensitivity, and then it multiplies the mouse's movement by it.
 * A value of 25 moves the look twenty-five screen pixels for every mouse pixel, and the
 * engine's own re-seat then fires every few pixels, so the view snaps back to the anchor
 * continuously.
 *
 * <p>The sign is kept. The system sensitivity is a signed axis -- a player who drags it
 * left wants an inverted look and not a broken one -- so only the magnitude is capped,
 * and the cap is the app's own maximum.
 */
double aopc_sensitivity_signed_clamp(double value);

/** The slider position for a sensitivity, and the sensitivity a position means. */
int aopc_sensitivity_position(double value);
double aopc_sensitivity_value(int position);

/** The system sensitivity's own slider. */
double aopc_system_value(int position);
int aopc_system_position(double value);

/** How many positions the system sensitivity's slider has. */
int aopc_system_steps(void);

/**
 * Android's own pointer-speed scale: -10 is the slowest pointer speed the system has
 * and +5 the fastest.
 *
 * <p>It is the scale Panda Mouse Pro's third number is on, and it is not the scale the
 * port's own multiplier is on.
 */
#define AOPC_PANDA_SYSTEM_MIN -10.0
#define AOPC_PANDA_SYSTEM_MAX 5.0

/**
 * Panda's pointer-speed offset, as the multiplier it means.
 *
 * <p>Panda's third number is not a multiplier: it is the system's pointer speed, an
 * offset from -10 to +5, and Panda converts it before it sends it, with its own curve --
 * 2^(offset/4). The offset 0 is the multiplier 1.0, the offset -10 is 0.177 and the
 * offset +5 is 2.378.
 *
 * <p>A layout written before the port's own multiplier grid carries that offset, and
 * reading it as a multiplier turns a slow look into an INVERTED one: -8.8 read as a
 * multiplier is eight times too fast and backwards, which is what the player saw.
 *
 * <p>The offset is clamped to Android's own scale first: an offset outside it is not a
 * pointer speed, and the result is then always a multiplier the slider can show.
 */
double aopc_panda_system_multiplier(double offset);

/**
 * The interval: how long a control takes, in milliseconds.
 *
 * <p>The top is Panda Mouse Pro's own: its Interval slider runs from 2 to 500. The bottom
 * is the engine's: it raises any interval below its 16 ms tick to 16, so offering less
 * would be a number the engine ignores.
 */
#define AOPC_INTERVAL_MIN 16
#define AOPC_INTERVAL_MAX 500

/** The interval's slider: the position for an interval, and the interval a position means. */
int aopc_interval_position(int ms);
int aopc_interval_value(int position);

/** The interval's limits, and how many positions the slider has between them. */
int aopc_interval_min(void);
int aopc_interval_steps(void);

/**
 * The ranges the app and the library share: the sensitivity's own, the system
 * multiplier's, and the pan area's.
 *
 * <p>They are the library's numbers, and the app reads them here rather than keeping a
 * copy of its own: two copies of a range are two ranges that drift, and a drifted
 * sensitivity is a slider whose ends are not the ends the model has.
 */
double aopc_sens_min(void);
double aopc_sens_max(void);
double aopc_system_min(void);
double aopc_system_max(void);
double aopc_pan_min(void);
double aopc_pan_max(void);

/**
 * The pan area's own grid: how many positions the slider has.
 *
 * <p>The step count is the library's number and not a copy in the app: the app's slider
 * is built from it, so a grid that moved in the library and not in the app would leave
 * the slider's ends off the grid the library holds.
 */
int aopc_pan_steps(void);

/** The sensitivity that makes the touch travel the same physical distance as the mouse. */
double aopc_physical(double screen_dpi, int mouse_dpi);

/**
 * The geometry the overlay and the look share.
 *
 * The look's pan area is the box the player set, and the engine clamps the look to exactly
 * that box (GameKeyMapper.cpp, movePovLocked). The number the player tunes the sensitivity
 * against is therefore that box and not the key's vestigial radius: this is the one place
 * both sides agree on it.
 *
 * The area is the player's own, and it is Panda's own: the anchor plus or minus 0.2 across
 * and 0.1 to 0.9 up. The port's automatic box -- the largest box around the anchor that
 * still fits on the screen -- is twice as wide, so a sensitivity tuned in one behaves
 * differently in the other.
 */

/** A number inside a range. */
double aopc_clamp(double value, double low, double high);

/**
 * The pan area around an anchor when the player has not set one: the largest box around
 * the anchor that still fits on the screen.
 */
double aopc_pan_room_x(double x);
double aopc_pan_room_y(double y);

/**
 * The pan area's limits.
 *
 * <p>The area is a fraction of the screen's width and of its height, and the edges are
 * worked out from the anchor at write time. The smallest is a tenth of the screen, which is
 * as small as an area can be and still be a place to look around in.
 */
#define AOPC_PAN_MIN 0.1
#define AOPC_PAN_MAX 1.0
#define AOPC_PAN_STEP 0.05
#define AOPC_PAN_STEPS 18

/** Panda's own area: the anchor plus or minus 0.2 across, and 0.1 to 0.9 up. */
#define AOPC_PAN_W_DEFAULT 0.4
#define AOPC_PAN_H_DEFAULT 0.8

/** The slider position for an area, and the area a position means. */
int aopc_pan_w_position(double w);
double aopc_pan_w_value(int position);
int aopc_pan_h_position(double h);
double aopc_pan_h_value(int position);

/**
 * The pan area's four edges, from the anchor and the area's size.
 *
 * <p>The area is centred on the anchor, and an edge that would fall off the screen is
 * pulled back onto it. The edges are what the engine reads, so this is the one place they
 * are worked out.
 */
void aopc_pan_rect(double x, double y, double w, double h, double* left, double* top,
                   double* right, double* bottom);

/**
 * The room the look has, across and up, with the player's area.
 *
 * <p>It is the automatic room and the area's half, whichever is smaller: an area that is
 * bigger than the screen has no more room than the screen does.
 */
double aopc_pan_room_x_area(double x, double w);
double aopc_pan_room_y_area(double y, double h);

/**
 * The radius a binding is drawn and injected at.
 *
 * The radius is a fraction of the screen's short side, so the size in dp has to be turned
 * back into one: the dp is turned into pixels by the density, and the pixels are a fraction
 * of the screen's short side.
 */
double aopc_radius_for(double size_dp, double density, double screen_span);

#ifdef __cplusplus
}  // extern "C"
#endif

#endif  // AOPC_AOPC_MODEL_H
