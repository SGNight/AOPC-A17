// The model's own test, on the host.
//
// The core is plain C, so it can be built and run without Android: this is the check that
// the app's native library computes what it is supposed to compute. Run it with
//
//     tools/test-keymapper-native.sh
//
// which compiles this file with the host compiler and runs it.
//
// The expectations are the app's own: the numbers the wire format used to write, the
// sensitivity the sliders used to offer, and the geometry the engine's look clamps to. If
// one of them moves, the engine sees a different layout and the player sees a different
// game -- so this is the test that has to fail first.

#include <cmath>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include "../../src/main/cpp/aopc_model.h"

namespace {

int g_failures = 0;

void check(bool ok, const std::string& what) {
    if (!ok) {
        std::printf("FAIL %s\n", what.c_str());
        ++g_failures;
    }
}

void checkEq(const std::string& got, const std::string& want, const std::string& what) {
    if (got != want) {
        std::printf("FAIL %s\n  got:  %s\n  want: %s\n", what.c_str(), got.c_str(), want.c_str());
        ++g_failures;
    }
}

void checkNear(double got, double want, const std::string& what) {
    if (std::fabs(got - want) > 0.0001) {
        std::printf("FAIL %s\n  got:  %f\n  want: %f\n", what.c_str(), got, want);
        ++g_failures;
    }
}

// The fields of a line, split on a separator.
std::vector<std::string> split(char sep, const std::string& line) {
    std::vector<std::string> fields;
    size_t at = 0;
    while (at <= line.size()) {
        const size_t end = line.find(sep, at);
        if (end == std::string::npos) {
            fields.push_back(line.substr(at));
            break;
        }
        fields.push_back(line.substr(at, end - at));
        at = end + 1;
    }
    return fields;
}

// The spec of a set of records, as the engine reads it.
std::string spec(const std::vector<aopc_record>& records) {
    const size_t needed = aopc_write_spec(records.data(), records.size(), nullptr, 0, nullptr, 0);
    // The buffer is deliberately NOT zeroed. A writer that forgets the NUL at the end
    // hands the reader whatever was in the buffer after the last record, and a zeroed
    // buffer hides that: this is how the spec the app pushes to the engine used to carry
    // a tail of heap garbage behind the last record.
    std::vector<char> buffer(needed, 'x');
    aopc_write_spec(records.data(), records.size(), nullptr, 0, buffer.data(), buffer.size());
    return std::string(buffer.data());
}

aopc_record record(int32_t code, int32_t type, double x, double y) {
    aopc_record r;
    std::memset(&r, 0, sizeof(r));
    r.code = code;
    r.type = type;
    r.x = x;
    r.y = y;
    r.r = 0.07;
    r.sens_x = 1.0;
    r.sens_y = 1.0;
    r.sens_system = 1.0;
    r.ms = 60;
    r.stick = 0;
    r.modifier = 0;
    r.script_id = 0;
    r.param_id = 0;
    r.control_id = 0;
    return r;
}

/**
 * The folded sensitivity is capped in magnitude.
 *
 * <p>The system sensitivity is a multiplier the player drags, and the app's own ranges
 * let the product reach 25 (5 times 5) or -10. The engine uses the value raw: a
 * sensitivity of 25 moves the look 25 screen pixels for every mouse pixel, and the
 * engine's own re-seat fires every few pixels, so the look snaps back to the anchor
 * continuously. A negative value runs the look backwards.
 *
 * <p>The sign is kept -- the system slider is a signed axis, and a player who drags it
 * left wants an inverted look, not a broken one -- and the magnitude is capped at the
 * app's own maximum, which is what the slider's range was designed around.
 */
void testTheFoldedSensitivityIsCapped() {
    checkNear(aopc_sensitivity_signed_clamp(25.0), 5.0, "25 is capped at 5");
    checkNear(aopc_sensitivity_signed_clamp(-10.0), -5.0, "minus 10 is capped at minus 5");
    checkNear(aopc_sensitivity_signed_clamp(1.0), 1.0, "one is left alone");
    checkNear(aopc_sensitivity_signed_clamp(0.0), 0.0, "zero is left alone");
    checkNear(aopc_sensitivity_signed_clamp(-1.5), -1.5, "a small negative is left alone");
    checkNear(aopc_sensitivity_signed_clamp(5.0), 5.0, "the cap itself is left alone");
    checkNear(aopc_sensitivity_signed_clamp(-5.0), -5.0, "the negative cap is left alone");
}

/**
 * The ordinary sensitivities do not move.
 *
 * <p>The cap is for the values the sliders can reach; a layout the player made with the
 * sliders where they are has to push the same wire it pushed before.
 */
void theOrdinarySensitivityIsUnchanged() {
    std::vector<aopc_record> records = {record(51, 7, 0.5, 0.25)};
    records[0].sens_x = 1.0;
    records[0].sens_y = 1.0;
    records[0].sens_system = 1.0;
    checkEq(spec(records),
            "AOPCKEYMAP6 1 0\n51 7 0.5 0.25 0.07 0 0 1 60 0 1 0 0 0 0 0.3 0 0.7 0.65\n",
            "a sensitivity of one is written as one");

    records[0].sens_x = 2.0;
    records[0].sens_y = 2.0;
    records[0].sens_system = 0.5;
    checkEq(spec(records),
            "AOPCKEYMAP6 1 0\n51 7 0.5 0.25 0.07 0 0 1 60 0 1 0 0 0 0 0.3 0 0.7 0.65\n",
            "a sensitivity of two times a half is written as one");
}

/**
 * The cap is on the wire, not only in the helper.
 *
 * <p>The engine reads the wire, so the cap has to be where the number is written: a
 * helper that exists but is not called is not a cap.
 */
void theCapIsOnTheWire() {
    std::vector<aopc_record> records = {record(51, 7, 0.5, 0.25)};
    records[0].sens_x = 5.0;
    records[0].sens_y = 5.0;
    records[0].sens_system = 5.0;
    const std::vector<std::string> fields = split(' ', spec(records));
    /* The header is two words and the record's fields follow: the code, the type, the x,
     * the y, the r, the dx, the dy and then the folded sensitivity. The header's newline
     * joins the record's first field, so the sensitivity is the ninth field and not the
     * tenth. */
    checkEq(fields[9], "5", "the wire carries the capped sensitivity");
    checkEq(fields[12], "5", "the wire carries the capped vertical sensitivity");
}

/**
 * A NULL points array counts the points without keeping them.
 *
 * <p>The header says so: "It may be NULL when the layout holds no Order, and then the
 * points are counted and not kept." The code did not do it -- it wrote through the
 * pointer -- and the other use, a NULL array with no room at all, quietly set the
 * record's own point count to zero, which empties the Order's timeline and the engine
 * drops the binding.
 *
 * <p>The line is an Order: the type is 12, the parameter slot carries the number of
 * points, and the two points follow the eighteen numbers.
 */
void testANullPointsArrayCountsThePointsWithoutKeepingThem() {
    /* An Order with two points: the count is in the parameter slot, and the points are
     * the six numbers after the eighteen. */
    const char* order = "51 12 0.5 0.5 0.07 0 0 1 60 0 1 1 0 0 2 0 0.4 0.8 0.1 0.2 200 0.3 0.4 300\n";
    aopc_record back[4];

    /* The other use first: no array at all, and no room. The count must survive it.
     * This one does not crash -- it just loses the count -- so the failure below is
     * the assertion and not the death of the test run. */
    size_t count = aopc_parse_model(order, strlen(order), back, 4, nullptr, 0, nullptr, nullptr);
    checkEq(std::to_string(count), "1", "the record reads back with no room either");
    checkEq(std::to_string(back[0].param_id), "2", "the point count survives no room");

    /* The documented use: the array is NULL, and there is room for the points. Before
     * the fix this wrote through the NULL pointer and the process died. */
    count = aopc_parse_model(order, strlen(order), back, 4, nullptr,
                             AOPC_ORDER_MAX_POINTS, nullptr, nullptr);
    checkEq(std::to_string(count), "1", "the record reads back");
    checkEq(std::to_string(back[0].param_id), "2", "the record keeps its own point count");
    checkEq(std::to_string(back[0].type), "12", "the record is an Order");
}

/**
 * The points are still kept when there is an array for them.
 *
 * <p>The NULL case is the one that was broken, and a fix that made every Order lose its
 * points would pass that case and break the app. This is the other side of it.
 */
void testThePointsAreKeptWhenThereIsAnArray() {
    const char* order = "51 12 0.5 0.5 0.07 0 0 1 60 0 1 1 0 0 2 0 0.4 0.8 0.1 0.2 200 0.3 0.4 300\n";
    aopc_record back[4];
    aopc_point points[AOPC_ORDER_MAX_POINTS];
    size_t point_count = 0;
    const size_t count = aopc_parse_model(order, strlen(order), back, 4, points,
                                          AOPC_ORDER_MAX_POINTS, &point_count, nullptr);
    checkEq(std::to_string(count), "1", "the record reads back");
    checkEq(std::to_string(point_count), "2", "both points were kept");
    checkNear(points[0].x, 0.1, "the first point's x");
    checkNear(points[0].y, 0.2, "the first point's y");
    checkEq(std::to_string(points[0].ms), "200", "the first point's delay");
    checkNear(points[1].x, 0.3, "the second point's x");
    checkNear(points[1].y, 0.4, "the second point's y");
    checkEq(std::to_string(points[1].ms), "300", "the second point's delay");
}

/**
 * The anchor is clamped before the area is worked out.
 *
 * <p>The engine clamps it itself (GameKeyMapper.cpp: `clampf(binding.x, 0, 1)`) and then
 * ignores a rectangle that does not hold the anchor. The library did not clamp, so an
 * anchor of -0.5 produced a rectangle whose left edge is 0 and whose right edge is
 * -0.3: the engine discarded it, the look could not pan at all, and the app's own
 * readout -- which is this same arithmetic -- said the room was negative.
 */
void testTheAnchorIsClampedBeforeTheAreaIsWorkedOut() {
    checkNear(aopc_pan_room_x(-0.5), 0.0, "a negative anchor has no room to the left");
    checkNear(aopc_pan_room_x(1.5), 0.0, "an anchor past the right edge has no room either");
    checkNear(aopc_pan_room_y(-0.5), 0.0, "a negative anchor has no room up");
    checkNear(aopc_pan_room_y(1.5), 0.0, "an anchor past the bottom has no room either");

    /* The room of an anchor on the screen does not move. */
    checkNear(aopc_pan_room_x(0.5), 0.5, "the room across, in the middle");
    checkNear(aopc_pan_room_x(0.2), 0.2, "the room across, near the left");
    checkNear(aopc_pan_room_y(0.2), 0.2, "the room up");

    double left = 0.0, top = 0.0, right = 0.0, bottom = 0.0;
    aopc_pan_rect(-0.5, 0.5, 0.4, 0.8, &left, &top, &right, &bottom);
    check(right >= left, "the rectangle's edges are ordered");
    check(left >= 0.0 && right <= 1.0, "the rectangle is on the screen");

    aopc_pan_rect(1.5, 1.5, 0.4, 0.8, &left, &top, &right, &bottom);
    check(right >= left, "the rectangle's edges are ordered at the far corner too");
    check(left >= 0.0 && right <= 1.0, "the rectangle is on the screen at the far corner");
}

/**
 * The system sensitivity's position is a slider position.
 *
 * <p>It was the one conversion in the file that was not range-checked: a double outside
 * the int range cast to an int is undefined behaviour, and the position it produced was
 * off the slider the app's own sheet uses.
 */
void testTheSystemPositionIsClampedToTheSlider() {
    checkEq(std::to_string(aopc_system_position(1e300)), "80", "a huge value is the top");
    checkEq(std::to_string(aopc_system_position(-1e300)), "0", "a tiny value is the bottom");
    checkEq(std::to_string(aopc_system_position(4.0)), "80", "a value past the top is the top");
    checkEq(std::to_string(aopc_system_position(-2.0)), "0", "a value past the bottom is the bottom");
    /* Zero is a quarter of the way along the signed axis: the range runs from -1 to +3. */
    checkEq(std::to_string(aopc_system_position(0.0)), "20", "zero is a quarter along");
    checkEq(std::to_string(aopc_system_position(-1.0)), "0", "the bottom is the bottom");
    checkEq(std::to_string(aopc_system_position(3.0)), "80", "the top is the top");
}

/**
 * The sensitivity's own position is clamped to the slider, like the system's.
 *
 * <p>The system's conversion was range-checked and this one was not, so a double outside
 * the int range cast to an int was undefined behaviour -- and what it produced on this
 * compiler was the smallest int there is, which the clamp turned into the BOTTOM of the
 * slider. A huge value came back as 0.1 instead of 5.0.
 */
void testTheSensitivityPositionIsClampedToTheSlider() {
    checkEq(std::to_string(aopc_sensitivity_position(1e300)), "98", "a huge value is the top");
    checkEq(std::to_string(aopc_sensitivity_position(-1e300)), "0", "a tiny value is the bottom");
    checkEq(std::to_string(aopc_sensitivity_position(1e21)), "98", "a big value is the top");
    checkEq(std::to_string(aopc_sensitivity_position(0.1)), "0", "the bottom is the bottom");
    checkEq(std::to_string(aopc_sensitivity_position(5.0)), "98", "the top is the top");
}

/**
 * The pan area's position is clamped to the slider too, for the same reason.
 */
void testThePanPositionIsClampedToTheSlider() {
    checkEq(std::to_string(aopc_pan_w_position(1e300)), "18", "a huge value is the widest");
    checkEq(std::to_string(aopc_pan_w_position(-1e300)), "0", "a tiny value is the narrowest");
    checkEq(std::to_string(aopc_pan_h_position(1e300)), "18", "a huge value is the tallest");
    checkEq(std::to_string(aopc_pan_h_position(-1e300)), "0", "a tiny value is the smallest");
}

/**
 * The pan area's step count is the library's, and the app reads it.
 *
 * <p>The app's slider is built from this number, so a copy of it in the app is a copy
 * that drifts: the slider would keep eighteen positions while the library's own grid
 * moved.
 */
void testThePanStepCountIsTheLibrarys() {
    checkEq(std::to_string(aopc_pan_steps()), "18", "the step count");
    check(aopc_pan_steps() == AOPC_PAN_STEPS, "the step count is the grid's own");
}

/**
 * The system's grid is a multiplier's grid, and the neutral is on it.
 *
 * <p>The grid used to be Panda's own: the offset from -10 to +5 in steps of 0.15, which
 * is the shape of the system's pointer speed and not the shape of a multiplier. One was
 * not on that grid -- the nearest points were 0.95 and 1.10 -- so the panel said 0.95
 * while the engine ran 1.00, and the middle of the slider was an inverted look at two
 * and a half times the speed.
 */
void testTheSystemSliderHoldsTheNeutralExactly() {
    checkEq(std::to_string(aopc_system_steps()), "80", "the slider's own length");
    checkNear(aopc_system_value(0), -1.0, "the lowest system sensitivity");
    checkNear(aopc_system_value(80), 3.0, "the highest system sensitivity");
    checkNear(aopc_system_value(40), 1.0, "the middle of the slider is exactly one");
    check(aopc_system_position(1.0) == 40, "one is the middle of the slider");
    check(aopc_system_position(0.0) == 20, "zero is a quarter along");
    /* Every position the slider has is a value it can give back: the round trip is what
     * makes the panel's number and the engine's number the same number. */
    for (int p = 0; p <= aopc_system_steps(); ++p) {
        check(aopc_system_position(aopc_system_value(p)) == p,
              "every position comes back to itself");
    }
}

/**
 * Panda's pointer-speed offset, as the multiplier it means.
 *
 * <p>Panda's third number is the system's pointer speed and not a multiplier, and Panda
 * converts it with its own curve before it sends it: the offset 0 is the multiplier 1.0,
 * the offset -10 is 0.177 and the offset +5 is 2.378.
 *
 * <p>A layout written before the port's multiplier grid carries that offset, and reading
 * it as a multiplier is what inverted the look: the offset -8.8 is a slow pointer speed,
 * and a multiplier of -8.8 is a look that runs backwards at nine times the speed.
 */
void testTheLegacyOffsetBecomesTheMultiplierItMeant() {
    checkNear(aopc_panda_system_multiplier(0.0), 1.0,
              "the neutral offset is the neutral multiplier");
    checkNear(aopc_panda_system_multiplier(-10.0), 0.176776695,
              "the slowest pointer speed");
    checkNear(aopc_panda_system_multiplier(5.0), 2.378414230,
              "the fastest pointer speed");
    checkNear(aopc_panda_system_multiplier(-8.8), 0.217637641,
              "the offset the call of duty layout carried");
    checkNear(aopc_panda_system_multiplier(-0.15), 0.974259758,
              "the offset the other layout carried");
    /* An offset outside Android's own pointer-speed scale is not a pointer speed, and it
     * is brought back onto the scale before the curve is applied. */
    checkNear(aopc_panda_system_multiplier(-100.0), 0.176776695,
              "a tiny offset is the slowest pointer speed");
    checkNear(aopc_panda_system_multiplier(100.0), 2.378414230,
              "a huge offset is the fastest pointer speed");
    /* The result is a multiplier and not an offset: it is never negative, so the look it
     * drives cannot run backwards. */
    check(aopc_panda_system_multiplier(-10.0) > 0.0, "the result is a positive multiplier");
    check(aopc_panda_system_multiplier(-8.8) < 1.0, "a slow pointer speed is a slow look");
}

void theHeaderAndTheCount() {
    const std::vector<aopc_record> records = {record(-5, 9, 0.5, 0.5)};
    checkEq(spec(records), "AOPCKEYMAP6 1 0\n-5 9 0.5 0.5 0.07 0 0 1 60 0 1 0 0 0 0 0.3 0.1 0.7 0.9\n",
            "the header, the count and one record");
}

/**
 * The text ends where it says it does.
 *
 * <p>The size the writer returns is the size of the text and the NUL after it, and the
 * writer puts the NUL there. A buffer that is not terminated hands the reader whatever
 * follows it: the app's own spec used to arrive at the engine with a tail of heap
 * garbage behind the last record, and the engine reads the layout by counting records,
 * so a garbage tail is a layout that can be refused.
 */
void theTextIsTerminated() {
    const std::vector<aopc_record> records = {record(-5, 9, 0.5, 0.5)};
    const size_t needed = aopc_write_spec(records.data(), records.size(), nullptr, 0, nullptr, 0);
    std::vector<char> buffer(needed, 'x');
    aopc_write_spec(records.data(), records.size(), nullptr, 0, buffer.data(), buffer.size());
    if (buffer[needed - 1] != '\0') {
        std::printf("FAIL the text is not terminated\n  the last byte is '%c'\n",
                    buffer[needed - 1]);
        ++g_failures;
        return;
    }
    /* Everything before the NUL is the text, and nothing of the buffer's own contents
     * is in it. */
    const std::string text(buffer.data());
    const std::string want =
            "AOPCKEYMAP6 1 0\n-5 9 0.5 0.5 0.07 0 0 1 60 0 1 0 0 0 0 0.3 0.1 0.7 0.9\n";
    if (text != want) {
        std::printf("FAIL the text carries what the buffer had\n  got:  %s\n  want: %s\n",
                    text.c_str(), want.c_str());
        ++g_failures;
    }
}

void theNumbersAreRoundedAndWhole() {
    // A whole number is written without the ".0", and the rest keeps three decimals.
    std::vector<aopc_record> records = {record(51, 7, 0.5, 0.25)};
    records[0].sens_x = 2.0;
    records[0].sens_y = 1.5;
    records[0].sens_system = 0.5;
    records[0].x = 0.1234567;
    const std::string out = spec(records);
    check(out.find(" 0.123 ") != std::string::npos, "the x is rounded to three decimals");
    check(out.find(" 1 ") != std::string::npos, "the folded sensitivity is a whole number");
    check(out.find(" 0.75 ") != std::string::npos, "the folded vertical sensitivity");
}

void theSystemSensitivityIsFoldedIn() {
    std::vector<aopc_record> records = {record(51, 7, 0.5, 0.5)};
    records[0].sens_x = 2.0;
    records[0].sens_y = 3.0;
    records[0].sens_system = 0.5;
    const std::string out = spec(records);
    // The record carries the product; the stored values stay as the user set them.
    check(out.find(" 1 60 0 1.5 ") != std::string::npos, "the system sensitivity is folded in");
}

void theModelIsReadBack() {
    // The model's fields: the wire format's, plus the system sensitivity the writer folds in.
    const std::string model =
            "-5 9 0.5 0.5 0.07 0 0 1 60 0 1 1 0 0 0 3\n"
            "51 7 0.62 0.62 0.07 0 0 2 30 0 1.5 1 0 0 0 7\n";
    aopc_record records[AOPC_MAX_RECORDS];
    int truncated = 0;
    const size_t count = aopc_parse_model(model.data(), model.size(), records, AOPC_MAX_RECORDS,
                                          nullptr, 0, nullptr, &truncated);
    check(count == 2, "two records are read");
    check(truncated == 0, "a layout that fits is not truncated");
    if (count != 2) {
        return;
    }
    check(records[0].code == -5, "the code is read");
    check(records[0].type == 9, "the type is read");
    check(records[1].ms == 30, "the duration is read");
    check(records[1].control_id == 7, "the control id is read");
    checkNear(records[1].sens_y, 1.5, "the vertical sensitivity is read");
    const std::vector<aopc_record> asVector(records, records + count);
    checkEq(spec(asVector),
            "AOPCKEYMAP6 2 0\n"
            "-5 9 0.5 0.5 0.07 0 0 1 60 0 1 0 0 0 3 0.3 0.1 0.7 0.9\n"
            "51 7 0.62 0.62 0.07 0 0 2 30 0 1.5 0 0 0 7 0.42 0.22 0.82 1\n",
            "the model survives the round trip");
}

void aBrokenLineDoesNotTakeTheLayoutWithIt() {
    const std::string model = "not a record\n-5 9 0.5 0.5 0.07 0 0 1 60 0 1 1 0 0 0 0\n";
    aopc_record records[AOPC_MAX_RECORDS];
    int truncated = 0;
    const size_t count = aopc_parse_model(model.data(), model.size(), records, AOPC_MAX_RECORDS,
                                          nullptr, 0, nullptr, &truncated);
    check(count == 1, "the broken line is skipped and the good one is kept");
}

/**
 * A short line is filled with the defaults.
 *
 * <p>A line with fewer numbers than the record has fields used to be filled with whatever
 * the stack held: the fields past the numbers that were there were read out of an
 * uninitialised array. The engine refuses a layout whose type it does not know, so one
 * short line could take every control of the layout with it -- and the garbage was
 * different on every run.
 */
void aShortLineIsFilledWithTheDefaults() {
    /* The full record comes first on purpose: the short line is read into the same place in
     * the same frame, so an array that is not zeroed keeps the values of the line before it
     * and the test sees them. */
    const std::string model =
            "-5 9 0.5 0.5 0.07 0 0 1 60 0 1 1 0 0 0 3\n"
            "51 7 0.5\n";
    aopc_record records[AOPC_MAX_RECORDS];
    int truncated = 0;
    const size_t count = aopc_parse_model(model.data(), model.size(), records, AOPC_MAX_RECORDS,
                                          nullptr, 0, nullptr, &truncated);
    check(count == 2, "both lines are read");
    if (count != 2) {
        return;
    }
    check(records[1].code == 51, "the code is read");
    check(records[1].type == 7, "the type is read");
    checkNear(records[1].x, 0.5, "the x is read");
    checkNear(records[1].y, 0.0, "the y past the numbers is the default");
    checkNear(records[1].sens_x, 0.0, "the sensitivity past the numbers is the default");
    check(records[1].ms == 0, "the duration past the numbers is the default");
    check(records[1].control_id == 0, "the control id past the numbers is the default");
}

/**
 * A layout of exactly as many records as the buffer holds is not refused.
 *
 * <p>The count alone cannot tell a layout that fits from one that does not: refusing the
 * first refused a layout the format can carry.
 */
void aLayoutThatFitsIsNotRefused() {
    std::string model;
    for (int i = 0; i < 4; ++i) {
        model += "51 7 0.5 0.5 0.07 0 0 1 60 0 1 1 0 0 0 0\n";
    }
    aopc_record records[4];
    int truncated = 0;
    const size_t count = aopc_parse_model(model.data(), model.size(), records, 4,
                                          nullptr, 0, nullptr, &truncated);
    check(count == 4, "every record is read");
    check(truncated == 0, "a layout of exactly max records fits");

    /* One more, and the layout does not fit. */
    model += "51 7 0.5 0.5 0.07 0 0 1 60 0 1 1 0 0 0 0\n";
    truncated = 0;
    aopc_parse_model(model.data(), model.size(), records, 4,
                                          nullptr, 0, nullptr, &truncated);
    check(truncated == 1, "a layout with one record too many is refused");
}

/**
 * A number too big for a long long is written without the undefined cast.
 *
 * <p>The cast of a double outside the range of a long long is undefined behaviour, and what
 * it produced was a number that reads back as -9223372036854775808: a sensitivity of 1e60
 * became a nonsense one that the engine accepted. The number written must be a number the
 * engine can read, and the record must still have all its fields.
 */
void aNumberTooBigForAnIntegerIsStillANumber() {
    std::vector<aopc_record> records = {record(51, 7, 0.5, 0.5)};
    records[0].sens_x = 1e60;
    const std::string out = spec(records);
    check(out.find("-9223372036854775808") == std::string::npos,
          "an out of range number is not written as the overflow");
    check(out.find("inf") == std::string::npos, "an out of range number is not written as inf");
    check(out.find("nan") == std::string::npos, "an out of range number is not written as nan");
    /* The record still has all fifteen fields: a number that does not fit must not eat the
     * fields after it. */
    const std::string line = out.substr(out.find('\n') + 1);
    int fields = 1;
    for (size_t i = 0; i < line.size(); ++i) {
        if (line[i] == ' ') {
            ++fields;
        }
    }
    check(fields == 19, "the record still has nineteen fields");
}

void theSensitivityModel() {
    checkNear(aopc_sensitivity_value(0), 0.1, "the lowest sensitivity");
    checkNear(aopc_sensitivity_value(98), 5.0, "the highest sensitivity");
    check(aopc_sensitivity_position(5.0) == 98, "the position of the highest sensitivity");
    check(aopc_sensitivity_position(0.0) == 0, "the position of a sensitivity below the range");
    check(aopc_sensitivity_position(100.0) == 98, "the position of a sensitivity above the range");
    checkNear(aopc_sensitivity_clamp(0.01), 0.1, "a sensitivity below the range is clamped");
    checkNear(aopc_sensitivity_clamp(9.0), 5.0, "a sensitivity above the range is clamped");

    // The system slider is a grid of multipliers: -1 to 3 in steps of 0.05, with 1 in
    // the middle of it and exactly on it.
    checkNear(aopc_system_value(0), -1.0, "the lowest system sensitivity");
    checkNear(aopc_system_value(80), 3.0, "the highest system sensitivity");
    checkNear(aopc_system_value(40), 1.0, "the system sensitivity at the middle");
    check(aopc_system_position(1.0) == 40, "the position of a system sensitivity of 1");
    check(aopc_system_position(-1.0) == 0, "the position of the lowest system sensitivity");
    check(aopc_system_position(3.0) == 80, "the position of the highest system sensitivity");

    // The physical sensitivity: the screen's density over the mouse's own.
    checkNear(aopc_physical(160.0, 800), 0.2, "the physical sensitivity");
    checkNear(aopc_physical(0.0, 800), 1.0, "no screen density, no change");
}

void theGeometry() {
    checkNear(aopc_clamp(-1.0, 0.0, 0.9), 0.0, "a number below the range");
    checkNear(aopc_clamp(2.0, 0.0, 0.9), 0.9, "a number above the range");
    checkNear(aopc_clamp(0.5, 0.0, 0.9), 0.5, "a number inside the range");

    // The pan area is the largest box around the anchor that fits on the screen: the engine
    // clamps the look to exactly this, so the number the player tunes against is this one.
    checkNear(aopc_pan_room_x(0.62), 0.38, "the pan room across");
    checkNear(aopc_pan_room_x(0.5), 0.5, "the pan room across, in the middle");
    checkNear(aopc_pan_room_y(0.2), 0.2, "the pan room up");

    // The radius: the size in dp turned into a fraction of the screen's short side.
    checkNear(aopc_radius_for(48.0, 1.0, 1080.0), 48.0 / 2160.0, "the radius");
    checkNear(aopc_radius_for(48.0, 1.0, 0.0), 0.0, "no screen, no radius");
}

/**
 * The look's pan area: the player's own, and the engine's.
 *
 * <p>The area is the width and the height of a box centred on the anchor, and the engine
 * reads the four edges of that box. The two must agree: the app says how far the look may
 * travel and the engine says the same, or the number the player tunes the sensitivity
 * against is a number the engine ignores.
 */
void thePanArea() {
    double left = 0.0;
    double top = 0.0;
    double right = 0.0;
    double bottom = 0.0;

    // Panda's own area: the anchor plus or minus 0.2 across and 0.1 to 0.9 up.
    aopc_pan_rect(0.5, 0.5, AOPC_PAN_W_DEFAULT, AOPC_PAN_H_DEFAULT, &left, &top, &right,
            &bottom);
    checkNear(left, 0.3, "the area's left edge");
    checkNear(right, 0.7, "the area's right edge");
    checkNear(top, 0.1, "the area's top edge");
    checkNear(bottom, 0.9, "the area's bottom edge");

    // An edge that would fall off the screen is pulled back onto it.
    aopc_pan_rect(0.1, 0.05, 0.4, 0.8, &left, &top, &right, &bottom);
    checkNear(left, 0.0, "the area's left edge, on the screen");
    checkNear(top, 0.0, "the area's top edge, on the screen");
    checkNear(right, 0.3, "the area's right edge");
    checkNear(bottom, 0.45, "the area's bottom edge");

    // The room is the area's half and the automatic room, whichever is smaller.
    checkNear(aopc_pan_room_x_area(0.5, 0.4), 0.2, "the room across, with the area");
    checkNear(aopc_pan_room_y_area(0.5, 0.8), 0.4, "the room up, with the area");
    checkNear(aopc_pan_room_x_area(0.1, 0.4), 0.1, "the room across, near the edge");
    checkNear(aopc_pan_room_x_area(0.5, 1.0), 0.5, "the room across, with the whole screen");

    // The room the app reports and the room the engine works out from the edges have to be
    // the same number: the engine's is min(x - left, right - x).
    for (double x = 0.05; x < 1.0; x += 0.05) {
        for (double w = 0.1; w <= 1.0; w += 0.05) {
            aopc_pan_rect(x, 0.5, w, 0.8, &left, &top, &right, &bottom);
            double engine = x - left;
            double other = right - x;
            if (other < engine) {
                engine = other;
            }
            checkNear(aopc_pan_room_x_area(x, w), engine,
                    "the app's room and the engine's room are the same");
        }
    }

    // The slider: every position in the range survives the round trip.
    check(aopc_pan_w_position(AOPC_PAN_W_DEFAULT) == 6, "the position of the default width");
    check(aopc_pan_h_position(AOPC_PAN_H_DEFAULT) == 14, "the position of the default height");
    checkNear(aopc_pan_w_value(6), AOPC_PAN_W_DEFAULT, "the default width reads back");
    checkNear(aopc_pan_h_value(14), AOPC_PAN_H_DEFAULT, "the default height reads back");
    check(aopc_pan_w_value(0) == AOPC_PAN_MIN, "the narrowest area");
    check(aopc_pan_w_value(AOPC_PAN_STEPS) == AOPC_PAN_MAX, "the widest area");
    check(aopc_pan_w_position(-1.0) == 0, "an area below the range is clamped");
    check(aopc_pan_w_position(9.0) == AOPC_PAN_STEPS, "an area above the range is clamped");
}

/**
 * The record carries the area, and the edges are worked out at write time.
 *
 * <p>The engine reads nineteen fields and the header says which version it is, so the
 * writer has to write both: a record in the old shape under the new header is a layout the
 * engine refuses, and the refusal is silent as far as the player is concerned.
 */
void theAreaIsInTheRecord() {
    aopc_record r;
    memset(&r, 0, sizeof(r));
    r.code = 51;
    r.type = 7;  // the POV
    r.x = 0.5;
    r.y = 0.5;
    r.sens_x = 1.0;
    r.sens_y = 1.0;
    r.sens_system = 1.0;
    r.pan_w = AOPC_PAN_W_DEFAULT;
    r.pan_h = AOPC_PAN_H_DEFAULT;

    char spec[512];
    size_t needed = aopc_write_spec(&r, 1, nullptr, 0, spec, sizeof(spec));
    check(needed <= sizeof(spec), "the spec fits");
    check(strncmp(spec, "AOPCKEYMAP6 1 0\n", 15) == 0, "the header says the version");

    // Nineteen numbers in the record: the count is the fields the engine reads. The header
    // is not part of it, so it is not counted.
    const std::string written(spec);
    const std::string line = written.substr(written.find('\n') + 1);
    int numbers = 1;
    for (size_t i = 0; i < line.size(); ++i) {
        if (line[i] == ' ') {
            ++numbers;
        }
    }
    check(numbers == 19, "the record carries nineteen numbers");

    // And the four edges are the ones the area works out to: 0.5 plus or minus 0.2 across
    // and 0.5 plus or minus 0.4 up.
    check(line.find("0.3 0.1 0.7 0.9") != std::string::npos,
          "the record carries the area's four edges");

    // The model's own text carries the area as a width and a height, and the model and the
    // wire are different shapes: the model has the system sensitivity and the wire has the
    // four edges instead. So the model's text is what is read back, and not the wire.
    const char* model = "51 7 0.5 0.5 0.08 0 0 1 60 0 1 1 0 0 0 1 0.4 0.8\n";
    aopc_record back[4];
    size_t count = aopc_parse_model(model, strlen(model), back, 4, nullptr, 0, nullptr, nullptr);
    check(count == 1, "the record reads back");
    checkNear(back[0].pan_w, AOPC_PAN_W_DEFAULT, "the width reads back");
    checkNear(back[0].pan_h, AOPC_PAN_H_DEFAULT, "the height reads back");

    // An older layout, with no area at all, gets Panda's area and not the port's
    // automatic box: the area the player sees is the area the engine clamps to.
    const char* old = "51 7 0.5 0.5 0.08 0 0 1 60 0 1 0 0 0 1\n";
    count = aopc_parse_model(old, strlen(old), back, 4, nullptr, 0, nullptr, nullptr);
    check(count == 1, "the older record reads back");
    checkNear(back[0].pan_w, AOPC_PAN_W_DEFAULT, "an older layout gets the default width");
    checkNear(back[0].pan_h, AOPC_PAN_H_DEFAULT, "an older layout gets the default height");
}

/**
 * A Multiply expands into taps.
 *
 * <p>A Multiply of three is six steps: a press, a lift 40 ms later, and the next pair one
 * interval on. The steps carry the point, because a tap is a tap where the control is.
 */
void testMultiplyExpandsIntoTaps() {
    aopc_step steps[16];
    const size_t n = aopc_expand_multiply(3, 60, 0.5f, 0.25f, steps, 16);
    checkEq(std::to_string(n), "6", "a Multiply of three is six steps");
    checkEq(std::to_string(steps[0].offset_ms), "0", "the first tap is at once");
    checkEq(std::to_string(steps[0].action), "0", "the first step is a press");
    checkEq(std::to_string(steps[1].offset_ms), "40", "the tap lasts 40 ms");
    checkEq(std::to_string(steps[1].action), "1", "the second step is the lift");
    checkEq(std::to_string(steps[2].offset_ms), "60", "the second tap is one interval on");
    checkEq(std::to_string(steps[5].offset_ms), "160", "the third tap lifts two intervals on");
    check(std::fabs(steps[0].x - 0.5f) < 0.0001f, "the step keeps the point");
    check(std::fabs(steps[0].y - 0.25f) < 0.0001f, "the step keeps the point");
}

/**
 * Two taps never overlap.
 *
 * <p>An interval shorter than the tap would put the next finger down while the first is
 * still down, and the engine turns that into a move rather than a press: "three taps"
 * would be one tap and a drag.
 */
void testMultiplyNeverOverlapsItsOwnTaps() {
    aopc_step steps[16];
    // An interval shorter than the tap would put the next finger down while the first is
    // still down, and the engine turns that into a move rather than a press.
    const size_t n = aopc_expand_multiply(2, 16, 0.5f, 0.5f, steps, 16);
    checkEq(std::to_string(n), "4", "two taps are four steps");
    check(steps[2].offset_ms >= steps[1].offset_ms,
          "the second tap starts after the first one has lifted");
}

/**
 * A Multiply with no count is three taps.
 *
 * <p>Zero is the default and not a count of nothing: a control that swallows the key and
 * does nothing is worse than no control at all.
 */
void testAMultiplyWithNoCountIsThreeTaps() {
    aopc_step steps[16];
    const size_t n = aopc_expand_multiply(0, 60, 0.5f, 0.25f, steps, 16);
    checkEq(std::to_string(n), "6", "a count of zero means the default of three");
}

/**
 * A count the library cannot carry is refused.
 *
 * <p>A record that claims a hundred thousand taps must not become a timeline of two
 * hundred thousand steps: nothing is written, and the caller is told so.
 */
void testMultiplyRefusesACountItCannotCarry() {
    aopc_step steps[8];
    const size_t n = aopc_expand_multiply(100000, 60, 0.5f, 0.5f, steps, 8);
    checkEq(std::to_string(n), "0", "a count that does not fit writes nothing");
}

/**
 * Steps that do not fit are not written either.
 *
 * <p>The count bound is not the only way an expansion can be refused: the buffer is too
 * small for the steps as well, and then nothing is written and the caller is told so.
 * A half-written timeline is worse than none -- the engine would play the steps that
 * arrived and never the ones that did not.
 */
void testMultiplyWritesNothingWhenTheStepsDoNotFit() {
    /* The buffer is bigger than the count the caller allows, so a write that happened can
     * be seen without running off the end: the offsets would not still read as -1. */
    aopc_step steps[16];
    std::memset(steps, 0xff, sizeof(steps));
    const size_t n = aopc_expand_multiply(3, 60, 0.5f, 0.25f, steps, 4);
    checkEq(std::to_string(n), "0", "six steps in a buffer of four writes nothing");
    checkEq(std::to_string(steps[0].offset_ms), "-1", "the buffer is left alone");
}

/**
 * The count's boundary.
 *
 * <p>Fifty taps are a hundred steps -- exactly what the writer's own buffer holds -- and
 * fifty-one is refused. The refusal is the only thing between a bad count and an overflow
 * of that buffer, so the edge is pinned here.
 */
void testTheCountIsBoundedAtFifty() {
    aopc_step steps[200];
    /* Fifty taps are a hundred steps: exactly what the writer's own buffer holds. */
    checkEq(std::to_string(aopc_expand_multiply(50, 60, 0.5f, 0.25f, steps, 100)), "100",
            "fifty taps are a hundred steps");
    checkEq(std::to_string(steps[99].offset_ms), "2980", "the last lift is at its own offset");
    /* And one more is refused. The buffer here is big enough for the steps, so the count's
     * own bound is the only thing that can refuse it. */
    checkEq(std::to_string(aopc_expand_multiply(51, 60, 0.5f, 0.25f, steps, 200)), "0",
            "one tap more than the bound is refused");
}

/**
 * The spec carries the timeline.
 *
 * <p>The header says the new version and how many timelines come behind the bindings, and
 * a Multiply's binding points at its own timeline: the timeline's id is the binding's
 * 13th field -- the slot the wire has kept for the script id -- and the count is its
 * 14th. The engine reads the two at the same offsets, so the two sides agree.
 */
void testTheSpecCarriesTheTimeline() {
    aopc_record r{};
    r.code = 51;
    r.type = AOPC_TYPE_MULTIPLY;
    r.x = 0.5f;
    r.y = 0.25f;
    r.r = 0.07f;
    r.ms = 60;
    r.param_id = 3;
    char out[4096];
    const size_t n = aopc_write_spec(&r, 1, nullptr, 0, out, sizeof(out));
    const std::string spec(out, n - 1);
    check(spec.rfind("AOPCKEYMAP6 1 1\n", 0) == 0, "the spec says the new version and one timeline");
    // The binding's own line, and its thirteenth field: the header's three tokens are not
    // the binding's fields.
    const std::string binding_line = spec.substr(spec.find('\n') + 1,
                                                 spec.find('\n', spec.find('\n') + 1) - spec.find('\n') - 1);
    const std::vector<std::string> fields = split(' ', binding_line);
    checkEq(fields[12], "1", "the binding points at its timeline");
    checkEq(fields[13], "3", "the binding carries the count");
    // And the timeline itself: the id, the down count, the up count, then the steps.
    check(spec.find("\n1 6 0\n") != std::string::npos, "the timeline has six down steps and no up steps");
}

/**
 * The whole spec of a layout with a Multiply, checked as a whole.
 *
 * <p>The buffer is the size the writer asked for and not one byte more, so the two passes
 * -- the one that sizes the text and the one that writes it -- have to agree exactly: a
 * writer that counts one timeline and writes another leaves the engine with a text it
 * cannot read, and it is the engine that refuses the whole layout.
 *
 * <p>The text is pinned here because the engine reads it: the header's two counts, the
 * bindings, and the timeline behind them.
 */
void theSpecOfAMultiplyIsTheTimelineItSays() {
    std::vector<aopc_record> records = {record(-5, 9, 0.5, 0.5), record(51, 11, 0.5, 0.25),
                                         record(52, 11, 0.75, 0.5)};
    records[1].param_id = 3;
    records[2].param_id = 2;
    checkEq(spec(records),
            "AOPCKEYMAP6 3 2\n"
            "-5 9 0.5 0.5 0.07 0 0 1 60 0 1 0 0 0 0 0.3 0.1 0.7 0.9\n"
            "51 11 0.5 0.25 0.07 0 0 1 60 0 1 0 1 3 0 0.3 0 0.7 0.65\n"
            "52 11 0.75 0.5 0.07 0 0 1 60 0 1 0 2 2 0 0.55 0.1 0.95 0.9\n"
            "1 6 0\n"
            "0 0 0.5 0.25 0\n"
            "40 1 0.5 0.25 0\n"
            "60 0 0.5 0.25 0\n"
            "100 1 0.5 0.25 0\n"
            "120 0 0.5 0.25 0\n"
            "160 1 0.5 0.25 0\n"
            "2 4 0\n"
            "0 0 0.75 0.5 0\n"
            "40 1 0.75 0.5 0\n"
            "60 0 0.75 0.5 0\n"
            "100 1 0.75 0.5 0\n",
            "the whole spec of a layout with two Multiplies");
}

/**
 * A count the library refuses leaves a timeline with nothing in it.
 *
 * <p>The record keeps its place in the table -- the header's count is the number of
 * Multiply records and the ids are the order they appear in -- but the timeline carries no
 * steps and the binding carries no count. The engine drops a binding whose timeline is
 * empty, so a record that claims a hundred thousand taps takes nothing down with it.
 */
void aMultiplyWithACountItCannotCarryHasNoSteps() {
    std::vector<aopc_record> records = {record(51, 11, 0.5, 0.25)};
    records[0].param_id = 100000;
    checkEq(spec(records),
            "AOPCKEYMAP6 1 1\n"
            "51 11 0.5 0.25 0.07 0 0 1 60 0 1 0 1 0 0 0.3 0 0.7 0.65\n"
            "1 0 0\n",
            "a refused count leaves an empty timeline and no count");
}

// -------------------------------------------------------------------------------------------
// The Order
// -------------------------------------------------------------------------------------------

/**
 * An Order expands into its points, in the order it was given them.
 *
 * <p>An Order of three points is six steps: a press, a lift 40 ms later, and the next pair
 * after the delay the point itself carries. The order is the point of an Order, so the steps
 * come out in the order the points were given and not in the order they were placed.
 */
void testAnOrderExpandsIntoItsPointsInOrder() {
    aopc_point points[3];
    points[0].x = 0.1f; points[0].y = 0.2f; points[0].ms = 200;
    points[1].x = 0.3f; points[1].y = 0.4f; points[1].ms = 200;
    points[2].x = 0.5f; points[2].y = 0.6f; points[2].ms = 200;
    aopc_step steps[16];
    const size_t n = aopc_expand_order(points, 3, steps, 16);
    checkEq(std::to_string(n), "6", "an Order of three points is six steps");
    checkEq(std::to_string(steps[0].offset_ms), "200", "the first point waits its own delay");
    checkEq(std::to_string(steps[0].action), "0", "the first step is a press");
    checkEq(std::to_string(steps[1].offset_ms), "240", "the point's tap lasts 40 ms");
    checkEq(std::to_string(steps[1].action), "1", "the second step is the lift");
    checkEq(std::to_string(steps[2].offset_ms), "440",
            "the second point waits its delay after the first one's lift");
    check(std::fabs(steps[2].x - 0.3f) < 0.0001f, "the second step is at the second point");
    check(std::fabs(steps[2].y - 0.4f) < 0.0001f, "the second step is at the second point");
    checkEq(std::to_string(steps[4].offset_ms), "680",
            "the third point waits its delay after the second one's lift");
    check(std::fabs(steps[4].x - 0.5f) < 0.0001f, "the third step is at the third point");
}

/**
 * Two points never overlap.
 *
 * <p>A delay shorter than the tap's own length would put the next finger down while the
 * first one is still down, and the engine turns that into a move rather than a press: an
 * Order of three would be one tap and a drag.
 */
void testAnOrderNeverOverlapsItsOwnPoints() {
    aopc_point points[2];
    points[0].x = 0.5f; points[0].y = 0.5f; points[0].ms = 1;
    points[1].x = 0.6f; points[1].y = 0.6f; points[1].ms = 1;
    aopc_step steps[8];
    const size_t n = aopc_expand_order(points, 2, steps, 8);
    checkEq(std::to_string(n), "4", "two points are four steps");
    checkEq(std::to_string(steps[0].offset_ms), "40", "a delay below the floor is raised to it");
    check(steps[2].offset_ms >= steps[1].offset_ms,
          "the second point starts after the first one has lifted");
}

/**
 * A delay above the ceiling is brought back to it.
 *
 * <p>A point that waits a minute is a control that does nothing for a minute, and the
 * ceiling is Panda's own: a second.
 */
void testAnOrderClampsItsDelay() {
    aopc_point points[2];
    points[0].x = 0.5f; points[0].y = 0.5f; points[0].ms = 100000;
    points[1].x = 0.6f; points[1].y = 0.6f; points[1].ms = 100000;
    aopc_step steps[8];
    aopc_expand_order(points, 2, steps, 8);
    checkEq(std::to_string(steps[0].offset_ms), "1000", "the delay is capped at a second");
}

/**
 * A count of points the library cannot carry is refused.
 *
 * <p>An Order of a thousand points must not become a timeline of two thousand steps:
 * nothing is written, and the caller is told so.
 */
void testAnOrderRefusesACountItCannotCarry() {
    aopc_point points[2];
    points[0].x = 0.5f; points[0].y = 0.5f; points[0].ms = 200;
    points[1].x = 0.6f; points[1].y = 0.6f; points[1].ms = 200;
    aopc_step steps[8];
    checkEq(std::to_string(aopc_expand_order(points, AOPC_ORDER_MAX_POINTS + 1, steps, 8)), "0",
            "one point more than the bound is refused");
}

/**
 * The count's boundary.
 *
 * <p>Ten points are twenty steps and eleven is refused. The bound is the only thing between
 * a bad count and an overflow of the writer's own buffer, so the edge is pinned here.
 */
void testThePointCountIsBoundedAtTen() {
    aopc_point points[AOPC_ORDER_MAX_POINTS];
    for (size_t i = 0; i < AOPC_ORDER_MAX_POINTS; ++i) {
        points[i].x = 0.5f;
        points[i].y = 0.5f;
        points[i].ms = 200;
    }
    aopc_step steps[64];
    checkEq(std::to_string(aopc_expand_order(points, AOPC_ORDER_MAX_POINTS, steps, 64)), "20",
            "ten points are twenty steps");
}

/**
 * The points travel on their own record's line.
 *
 * <p>The model's line is eighteen numbers, and an Order's line continues with its own
 * parameter block: the count, then each point's x, y and delay. The count is the slot the
 * Multiply's count is in, and the type says which shape the block has.
 */
void testAnOrdersPointsTravelOnItsOwnLine() {
    /* Two points: the count, then each point's x, y and delay. */
    const std::string model =
        "51 12 0.5 0.5 0.07 0 0 1 60 0 1 0 0 0 2 0 0.3 0.7 0.1 0.2 200 0.3 0.4 300\n";
    aopc_record records[4];
    aopc_point points[8];
    size_t point_count = 0;
    const size_t count = aopc_parse_model(model.data(), model.size(), records, 4,
                                          points, 8, &point_count, nullptr);
    check(count == 1, "the record is read");
    checkEq(std::to_string(point_count), "2", "both points are read");
    if (count != 1 || point_count != 2) {
        return;
    }
    checkEq(std::to_string(records[0].type), "12", "the type is the Order's");
    checkEq(std::to_string(records[0].param_id), "2", "the record carries the count it really read");
    checkNear(points[0].x, 0.1, "the first point's place");
    checkNear(points[0].y, 0.2, "the first point's place");
    checkEq(std::to_string(points[0].ms), "200", "the first point's delay");
    checkNear(points[1].x, 0.3, "the second point's place");
    checkNear(points[1].y, 0.4, "the second point's place");
    checkEq(std::to_string(points[1].ms), "300", "the second point's delay");
}

/**
 * A line that runs out half way through its points carries the points it has.
 *
 * <p>A corrupt file must not take the whole layout with it, and a record that says it has
 * three points when it has one is a record that says how many it really read.
 */
void testAnOrderWithTooFewPointsCarriesTheOnesItHas() {
    const std::string model =
        "51 12 0.5 0.5 0.07 0 0 1 60 0 1 0 0 0 3 0 0.3 0.7 0.1 0.2 200\n";
    aopc_record records[4];
    aopc_point points[8];
    size_t point_count = 0;
    const size_t count = aopc_parse_model(model.data(), model.size(), records, 4,
                                          points, 8, &point_count, nullptr);
    check(count == 1, "the record is read");
    checkEq(std::to_string(point_count), "1", "only the point that is there is read");
    if (count != 1) {
        return;
    }
    checkEq(std::to_string(records[0].param_id), "1", "the record carries the count it really read");
}

/**
 * A count above the bound is cut down to it.
 *
 * <p>A record that claims a thousand points is a corrupt record, and the bound is what
 * keeps it from becoming a timeline of two thousand steps: the count is cut down to ten and
 * the ten points that are there are the ones that are read.
 */
void testAnOrdersCountIsCutDownToTheBound() {
    std::string model = "51 12 0.5 0.5 0.07 0 0 1 60 0 1 0 0 0 1000 0 0.3 0.7";
    /* Twelve points on the line: the bound says ten of them are read. */
    for (int i = 0; i < 12; ++i) {
        model += " 0.1 0.2 200";
    }
    model += "\n";
    aopc_record records[4];
    aopc_point points[16];
    size_t point_count = 0;
    const size_t count = aopc_parse_model(model.data(), model.size(), records, 4,
                                          points, 16, &point_count, nullptr);
    check(count == 1, "the record is read");
    checkEq(std::to_string(point_count), "10", "only ten points are read");
    if (count != 1) {
        return;
    }
    checkEq(std::to_string(records[0].param_id), "10", "the record carries the count it really read");
}

/**
 * A layout with no Order reads no points at all.
 *
 * <p>The points are the Orders', and a layout with none has none: the array stays empty and
 * the count says so.
 */
void testALayoutWithNoOrderCarriesNoPoints() {
    const std::string model = "51 7 0.5 0.5 0.07 0 0 1 60 0 1 0 0 0 0 0.3 0.1 0.7 0.9\n";
    aopc_record records[4];
    aopc_point points[8];
    size_t point_count = 0;
    aopc_parse_model(model.data(), model.size(), records, 4, points, 8, &point_count, nullptr);
    checkEq(std::to_string(point_count), "0", "a layout with no Order has no points");
}

/**
 * The whole spec of a layout with an Order, checked as a whole.
 *
 * <p>The Order's binding points at its own timeline, the timeline's steps are the points in
 * the order they were given, and the two passes -- the one that sizes the text and the one
 * that writes it -- agree exactly. The text is pinned here because the engine reads it.
 */
void theSpecOfAnOrderIsTheTimelineItSays() {
    std::vector<aopc_record> records = {record(51, AOPC_TYPE_ORDER, 0.5f, 0.25f)};
    records[0].param_id = 2;
    aopc_point points[2];
    points[0].x = 0.1f; points[0].y = 0.2f; points[0].ms = 200;
    points[1].x = 0.3f; points[1].y = 0.4f; points[1].ms = 100;
    const size_t needed = aopc_write_spec(&records[0], 1, points, 2, nullptr, 0);
    std::vector<char> buffer(needed, 'x');
    aopc_write_spec(&records[0], 1, points, 2, buffer.data(), buffer.size());
    const std::string text(buffer.data());
    checkEq(text,
            "AOPCKEYMAP6 1 1\n"
            "51 12 0.5 0.25 0.07 0 0 1 60 0 1 0 1 2 0 0.3 0 0.7 0.65\n"
            "1 4 0\n"
            "200 0 0.1 0.2 0\n"
            "240 1 0.1 0.2 0\n"
            "340 0 0.3 0.4 0\n"
            "380 1 0.3 0.4 0\n",
            "the whole spec of a layout with an Order");
}

/**
 * The Order's points are written behind the bindings, and the ids are in order.
 *
 * <p>Two Orders in one layout: each has its own timeline, the ids are the order the
 * records appear in, and the points of each are the ones that record names.
 */
void twoOrdersGetTwoTimelinesAndTheirOwnPoints() {
    std::vector<aopc_record> records = {record(51, AOPC_TYPE_ORDER, 0.5f, 0.25f),
                                         record(52, AOPC_TYPE_ORDER, 0.5f, 0.25f)};
    records[0].param_id = 1;
    records[1].param_id = 1;
    aopc_point points[2];
    points[0].x = 0.1f; points[0].y = 0.2f; points[0].ms = 200;
    points[1].x = 0.3f; points[1].y = 0.4f; points[1].ms = 200;
    const size_t needed = aopc_write_spec(&records[0], 2, points, 2, nullptr, 0);
    std::vector<char> buffer(needed, 'x');
    aopc_write_spec(&records[0], 2, points, 2, buffer.data(), buffer.size());
    const std::string text(buffer.data());
    check(text.rfind("AOPCKEYMAP6 2 2\n", 0) == 0, "the header says two bindings and two timelines");
    check(text.find("\n1 2 0\n") != std::string::npos, "the first timeline is the first Order's");
    check(text.find("\n2 2 0\n") != std::string::npos, "the second timeline is the second Order's");
    /* Each timeline holds its own point: the first one's steps are at the first point and
     * the second one's at the second. */
    check(text.find("\n200 0 0.1 0.2 0\n") != std::string::npos,
          "the first timeline taps the first point");
    check(text.find("\n200 0 0.3 0.4 0\n") != std::string::npos,
          "the second timeline taps the second point");
}

/**
 * An Order with no points has no timeline, and the engine drops it.
 *
 * <p>A record that names no points is a record that taps nothing: the timeline is empty and
 * the binding carries no count, exactly as a Multiply with a count it cannot carry does.
 */
void anOrderWithNoPointsHasNoSteps() {
    std::vector<aopc_record> records = {record(51, AOPC_TYPE_ORDER, 0.5f, 0.25f)};
    records[0].param_id = 0;
    const size_t needed = aopc_write_spec(&records[0], 1, nullptr, 0, nullptr, 0);
    std::vector<char> buffer(needed, 'x');
    aopc_write_spec(&records[0], 1, nullptr, 0, buffer.data(), buffer.size());
    const std::string text(buffer.data());
    checkEq(text,
            "AOPCKEYMAP6 1 1\n"
            "51 12 0.5 0.25 0.07 0 0 1 60 0 1 0 1 0 0 0.3 0 0.7 0.65\n"
            "1 0 0\n",
            "an Order with no points leaves an empty timeline and no count");
}

}  // namespace

/**
 * The interval: the slider's own numbers.
 *
 * <p>One position per millisecond, so the position IS the interval above the floor, and
 * the two must be each other's inverse: a slider that writes a number the position does
 * not read back is a slider that lies.
 */
void theIntervalModel() {
    check(aopc_interval_min() == 16, "the shortest interval the engine honours");
    check(aopc_interval_steps() == 484, "the slider's steps between the limits");
    check(aopc_interval_value(0) == 16, "the lowest interval");
    check(aopc_interval_value(484) == 500, "the highest interval");
    check(aopc_interval_position(16) == 0, "the position of the lowest interval");
    check(aopc_interval_position(500) == 484, "the position of the highest interval");
    check(aopc_interval_position(60) == 44, "the position of the default interval");
    check(aopc_interval_value(44) == 60, "the default interval reads back");
    /* Out of range on both sides: the engine raises anything below its tick, so the
     * slider must not offer a number the engine will ignore. */
    check(aopc_interval_position(0) == 0, "an interval below the range is clamped");
    check(aopc_interval_position(9000) == 484, "an interval above the range is clamped");
    check(aopc_interval_value(-5) == 16, "a position below the range is clamped");
    check(aopc_interval_value(9000) == 500, "a position above the range is clamped");
    /* Every millisecond in the range survives the round trip. */
    bool roundTrip = true;
    for (int ms = aopc_interval_min(); ms <= 500; ++ms) {
        if (aopc_interval_value(aopc_interval_position(ms)) != ms) {
            roundTrip = false;
            break;
        }
    }
    check(roundTrip, "every interval in the range survives the round trip");
}

/**
 * A number too big for an int is not a number the engine can use.
 *
 * <p>The cast of a double outside the range of an int32 is undefined behaviour, and what it
 * produced was the smallest int there is: a code of 1e21 became a code of -2147483648,
 * which is a key the engine does not know. The reader has to keep the number inside the
 * range.
 */
void aNumberTooBigForAnIntIsClamped() {
    const std::string model = "999999999999999999999 7 0.5 0.5 0.07 0 0 1 999999999999999999999 0 1 1 0 0 0 0\n";
    aopc_record records[AOPC_MAX_RECORDS];
    int truncated = 0;
    const size_t count = aopc_parse_model(model.data(), model.size(), records, AOPC_MAX_RECORDS,
                                          nullptr, 0, nullptr, &truncated);
    check(count == 1, "the record is read");
    if (count != 1) {
        return;
    }
    check(records[0].code == 2147483647, "the code is kept inside the range of an int");
    check(records[0].ms == 2147483647, "the duration is kept inside the range of an int");
    check(records[0].type == 7, "the type is read");
}

/**
 * A number too big for the fixed form keeps its magnitude.
 *
 * <p>The fixed form of a number with sixty digits does not fit in the buffer, and cutting
 * the digits changes the number: a 1e63 came out as a 1e62. The engine reads the record
 * with strtof, and strtof reads the exponent form.
 */
void aNumberTooBigForTheFixedFormKeepsItsMagnitude() {
    std::vector<aopc_record> records = {record(51, 7, 0.5, 0.5)};
    /* The number rides in the swipe's delta and not in the sensitivity: the sensitivity is
     * capped on the way out (aopc_sensitivity_signed_clamp), and a cap that a test could
     * carry a huge number past would not be a cap. The delta is handed to the wire as it
     * is, and it is the writer's number formatting that this test is about. */
    records[0].dx = 1e63;
    const std::string out = spec(records);
    check(out.find("1e+63") != std::string::npos,
          "a number with too many digits is written in the exponent form");
    check(out.find("100000000000000005785795994272696982739337868917504043817264742")
                  == std::string::npos,
          "the number is not cut into a smaller one");
}

/**
 * A number that is not a number does not go into the record.
 *
 * <p>strtod reads "nan" and "inf" as numbers, so a corrupt model text can carry one. The
 * cast of a NaN to an int is undefined behaviour, and the engine cannot make sense of a
 * record whose place is not a number.
 */
void aNumberThatIsNotANumberIsRefused() {
    const std::string model = "51 nan 0.5 0.5 0.07 0 0 1 60 0 1 1 0 0 0 0\n";
    aopc_record records[AOPC_MAX_RECORDS];
    int truncated = 0;
    const size_t count = aopc_parse_model(model.data(), model.size(), records, AOPC_MAX_RECORDS,
                                          nullptr, 0, nullptr, &truncated);
    check(count == 1, "the line is read");
    if (count != 1) {
        return;
    }
    check(records[0].code == 51, "the code is read");
    // The type was the number that was not a number: the fields past it keep the
    // defaults.
    check(records[0].type == 0, "the type past the bad number is the default");
    checkNear(records[0].x, 0.0, "the place past the bad number is the default");
}

/**
 * The analog stick's own two fields, and the version they need.
 *
 * <p>A record with the second axis and the dead zone is a record the version before
 * cannot read, so a layout that holds one says so in its header. A layout without one
 * stays in the version the engine already reads: the app is also built and installed on
 * its own, and a layout the engine refuses is a mapping that has stopped working.
 */
void theAnalogStickIsInTheNewerVersion() {
    std::vector<aopc_record> records = {record(51, 7, 0.5, 0.25)};

    /* Without one: the version before, and the nineteen fields it reads. */
    checkEq(spec(records),
            "AOPCKEYMAP6 1 0\n51 7 0.5 0.25 0.07 0 0 1 60 0 1 0 0 0 0 0.3 0 0.7 0.65\n",
            "a layout without an analog stick stays in the old version");

    aopc_record stick = record(-1000, AOPC_TYPE_ANALOG_STICK, 0.5, 0.25);
    stick.axis_y_code = -1002;
    stick.deadzone = 0.18;
    records.clear();
    records.push_back(stick);

    checkEq(spec(records),
            "AOPCKEYMAP7 1 0\n-1000 15 0.5 0.25 0.07 0 0 1 60 0 1 0 0 0 0 0.3 0 0.7 0.65 -1002 0.18\n",
            "an analog stick is written in the newer version, with its own two fields");
}
int main() {
    theAnalogStickIsInTheNewerVersion();
    testTheFoldedSensitivityIsCapped();
    theOrdinarySensitivityIsUnchanged();
    theCapIsOnTheWire();
    testANullPointsArrayCountsThePointsWithoutKeepingThem();
    testThePointsAreKeptWhenThereIsAnArray();
    testTheAnchorIsClampedBeforeTheAreaIsWorkedOut();
    testTheSystemPositionIsClampedToTheSlider();
    testTheSensitivityPositionIsClampedToTheSlider();
    testThePanPositionIsClampedToTheSlider();
    testThePanStepCountIsTheLibrarys();
    testTheSystemSliderHoldsTheNeutralExactly();
    testTheLegacyOffsetBecomesTheMultiplierItMeant();
    theHeaderAndTheCount();
    theTextIsTerminated();
    theNumbersAreRoundedAndWhole();
    theSystemSensitivityIsFoldedIn();
    theModelIsReadBack();
    aBrokenLineDoesNotTakeTheLayoutWithIt();
    aShortLineIsFilledWithTheDefaults();
    aLayoutThatFitsIsNotRefused();
    aNumberTooBigForAnIntegerIsStillANumber();
    aNumberTooBigForAnIntIsClamped();
    aNumberTooBigForTheFixedFormKeepsItsMagnitude();
    aNumberThatIsNotANumberIsRefused();
    theSensitivityModel();
    theIntervalModel();
    theGeometry();
    thePanArea();
    theAreaIsInTheRecord();
    testMultiplyExpandsIntoTaps();
    testMultiplyNeverOverlapsItsOwnTaps();
    testAMultiplyWithNoCountIsThreeTaps();
    testMultiplyRefusesACountItCannotCarry();
    testMultiplyWritesNothingWhenTheStepsDoNotFit();
    testTheCountIsBoundedAtFifty();
    testTheSpecCarriesTheTimeline();
    theSpecOfAMultiplyIsTheTimelineItSays();
    aMultiplyWithACountItCannotCarryHasNoSteps();
    testAnOrderExpandsIntoItsPointsInOrder();
    testAnOrderNeverOverlapsItsOwnPoints();
    testAnOrderClampsItsDelay();
    testAnOrderRefusesACountItCannotCarry();
    testThePointCountIsBoundedAtTen();
    testAnOrdersPointsTravelOnItsOwnLine();
    testAnOrderWithTooFewPointsCarriesTheOnesItHas();
    testAnOrdersCountIsCutDownToTheBound();
    testALayoutWithNoOrderCarriesNoPoints();
    theSpecOfAnOrderIsTheTimelineItSays();
    twoOrdersGetTwoTimelinesAndTheirOwnPoints();
    anOrderWithNoPointsHasNoSteps();
    if (g_failures == 0) {
        std::printf("ok: the model computes what it should\n");
        return 0;
    }
    std::printf("%d failure(s)\n", g_failures);
    return 1;
}
