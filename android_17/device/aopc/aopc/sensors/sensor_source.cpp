/*
 * The port's sensor sources: where a sensor's value comes from.
 * The header has the contract; this file has the mechanism.
 */

#include "sensor_source.h"

#include <dirent.h>
#include <fnmatch.h>
#include <stdio.h>
#include <stdlib.h>

#include <algorithm>
#include <cctype>
#include <chrono>
#include <cmath>
#include <utility>

namespace aopc {
namespace {

// The modelled device: a tablet held in a hand.
//
// The port's PC has no accelerometer, no gyroscope and no magnetometer, so
// what those three read comes from the model. The model is not "a tablet
// lying on a desk": a device in a hand is never still. It sways a little, its
// weight moves as the hand breathes, and now and then the hand shifts its
// grip and the tablet is lifted for a moment.
//
// The numbers are small, because a tablet in a hand moves slowly:
//
//   - the face tilts by a degree or so, over seconds;
//   - the gyroscope reads the rate of that tilt: a few hundredths of a
//     radian per second, which is what a hand's tremor really is;
//   - the accelerometer reads the weight, tilted with the face, plus what
//     the hand's own motion adds to it: about a tenth of a m/s^2 for the
//     sway, and a couple of m/s^2 while the grip is shifting.
//
// The magnetometer reads a plausible local field: 50 uT at an inclination of
// -60 degrees, which is somewhere in the temperate latitudes, pointing north
// and down. It turns with the tablet, because the field does not move and
// the tablet does.
//
// The light sensor is the port's own: the PC has an ACPI ambient light
// sensor and the HAL reads it. The modelled light is the answer for a PC
// without one.
constexpr double kGravity = 9.80665;   // m/s^2
constexpr double kEarthField = 50.0;    // uT
constexpr double kInclinationDeg = -60.0;
constexpr float kModeledLux = 250.0f;

// The sway: how far the tablet's face tilts, in degrees, and how long one
// full sway takes, in seconds. Three of them, one per axis, so that no two
// of them come back at the same time.
constexpr double kSwayDegreesX = 1.4;
constexpr double kSwayDegreesY = 1.1;
constexpr double kSwayDegreesZ = 0.5;
constexpr double kSwayPeriodX = 7.3;
constexpr double kSwayPeriodY = 5.1;
constexpr double kSwayPeriodZ = 11.7;

// The grip shift: now and then the hand moves and the tablet moves with it.
// The lift is quick and short -- the tablet is up for a moment -- and it
// happens once every kGripPeriod seconds.
constexpr double kGripPeriod = 67.0;
constexpr double kGripLift = 2.6;         // m/s^2
constexpr double kGripLiftWidth = 0.18;   // s
constexpr double kGripTurnDegrees = 0.7;  // the wrist turns a little
constexpr double kGripTurnPeriod = 1.5;   // s

// The hand's own bob: the linear acceleration a held tablet sees.
constexpr double kBobAmplitude = 0.14;  // m/s^2
constexpr double kBobPeriod = 3.9;       // s

// The jitter, per sensor: what the sensor's own noise is.
constexpr float kAccelNoise = 0.05f;   // m/s^2
constexpr float kGyroNoise = 0.008f;   // rad/s
constexpr float kMagNoise = 0.2f;      // uT
constexpr float kLightNoise = 3.0f;    // lux

// The degrees to radians.
constexpr double kDegToRad = 3.14159265358979323846 / 180.0;

// The noise itself: xorshift32, a few lines and no dependency. The state is
// global because the model is read from the sampling thread and nowhere
// else.
uint32_t gNoiseState = 0x2545f491u;

// A number in [-amplitude, amplitude].
float noise(float amplitude) {
    gNoiseState ^= gNoiseState << 13;
    gNoiseState ^= gNoiseState >> 17;
    gNoiseState ^= gNoiseState << 5;
    const float unit = static_cast<float>(gNoiseState % 20001u) / 10000.0f - 1.0f;
    return unit * amplitude;
}

// The IIO channel prefix for a kind: "in_accel", "in_anglvel", "in_magn",
// "in_illuminance" (the kernel IIO ABI names).
const char* channelPrefix(SensorKind kind) {
    switch (kind) {
        case SensorKind::None:
            return "in_none";
        case SensorKind::Accelerometer:
            return "in_accel";
        case SensorKind::Gyroscope:
            return "in_anglvel";
        case SensorKind::Magnetometer:
            return "in_magn";
        case SensorKind::Light:
            return "in_illuminance";
    }
    return "in_none";
}

// The monotonic clock, in nanoseconds.
int64_t monotonicNs() {
    return std::chrono::duration_cast<std::chrono::nanoseconds>(
                   std::chrono::steady_clock::now().time_since_epoch())
            .count();
}

// Reads a whole (small) file. Returns false when it cannot be read.
// hwdb files are tens of KiB, so keep reading until EOF, capped at 1 MiB.
bool readFile(const std::string& path, std::string* out) {
    FILE* file = fopen(path.c_str(), "r");
    if (file == nullptr) {
        return false;
    }
    out->clear();
    char buffer[4096];
    size_t got;
    while ((got = fread(buffer, 1, sizeof(buffer), file)) > 0) {
        const size_t room = (1u << 20) - out->size();
        const size_t take = std::min(got, room);
        out->append(buffer, take);
        if (take < got) {
            break;
        }
    }
    fclose(file);
    return true;
}

void stripWhitespace(std::string* text) {
    while (!text->empty() && std::isspace(static_cast<unsigned char>(text->front()))) {
        text->erase(text->begin());
    }
    while (!text->empty() && std::isspace(static_cast<unsigned char>(text->back()))) {
        text->pop_back();
    }
}

// udev's substitution sanitising: characters outside the allowed set become
// '_'. Modalias and DMI strings are ASCII in practice.
std::string udevSanitize(const std::string& in) {
    const std::string allowed = "#+-.:=@_/$%?,";
    std::string out;
    out.reserve(in.size());
    for (unsigned char c : in) {
        if (std::isalnum(c) || allowed.find(static_cast<char>(c)) != std::string::npos) {
            out.push_back(static_cast<char>(c));
        } else {
            out.push_back('_');
        }
    }
    return out;
}

// Reads the modalias of the IIO device or its nearest parent that has one.
std::string readSensorModalias(const std::string& dir) {
    std::string path = dir;
    for (int depth = 0; depth < 5; ++depth) {
        std::string value;
        if (readFile(path + "/modalias", &value)) {
            stripWhitespace(&value);
            if (!value.empty()) {
                return value;
            }
        }
        path += "/..";
    }
    return "";
}

// The entries of a directory, without "." and "..", sorted so that the log
// and the tests see the same order every time.
std::vector<std::string> listDir(const std::string& path) {
    std::vector<std::string> names;
    DIR* dir = opendir(path.c_str());
    if (dir == nullptr) {
        return names;
    }
    struct dirent* entry;
    while ((entry = readdir(dir)) != nullptr) {
        std::string name(entry->d_name);
        if (name == "." || name == "..") {
            continue;
        }
        names.push_back(name);
    }
    closedir(dir);
    std::sort(names.begin(), names.end());
    return names;
}

bool hasFile(const std::vector<std::string>& files, const std::string& name) {
    return std::find(files.begin(), files.end(), name) != files.end();
}

}  // namespace

// Parses the systemd hwdb format (the subset 60-sensor.hwdb uses): unindented
// match patterns, then lines starting with a single space holding key=value,
// with records separated by blank lines and '#' starting comments.
void IioSource::parseHwdb(const std::string& content, std::vector<HwdbEntry>* entries) {
    enum class State { kNone, kMatch, kData };
    State state = State::kNone;
    HwdbEntry entry;
    auto finish = [&]() {
        if (!entry.patterns.empty() && !entry.properties.empty()) {
            entries->push_back(entry);
        }
        entry = HwdbEntry{};
    };
    size_t pos = 0;
    while (pos <= content.size()) {
        size_t nl = content.find('\n', pos);
        std::string line = content.substr(pos, nl == std::string::npos ? std::string::npos : nl - pos);
        if (nl == std::string::npos) {
            pos = content.size() + 1;
        } else {
            pos = nl + 1;
        }
        if (!line.empty() && line[0] == '#') {
            continue;
        }
        const size_t hash = line.find('#');
        if (hash != std::string::npos) {
            line.resize(hash);
        }
        while (!line.empty() && std::isspace(static_cast<unsigned char>(line.back()))) {
            line.pop_back();
        }

        auto insertProperty = [&](const std::string& property) {
            const size_t eq = property.find('=');
            if (eq == std::string::npos) {
                return;
            }
            size_t keyStart = 0;
            while (keyStart + 1 < eq && property[keyStart] == ' ' &&
                   property[keyStart + 1] == ' ') {
                keyStart++;
            }
            keyStart++;
            if (keyStart >= eq) {
                return;
            }
            entry.properties.emplace_back(property.substr(keyStart, eq - keyStart),
                                          property.substr(eq + 1));
        };

        switch (state) {
            case State::kNone:
                if (line.empty()) {
                    break;
                }
                if (line[0] == ' ') {
                    break;
                }
                state = State::kMatch;
                entry.patterns.push_back(line);
                break;
            case State::kMatch:
                if (line.empty()) {
                    entry = HwdbEntry{};
                    state = State::kNone;
                    break;
                }
                if (line[0] != ' ') {
                    entry.patterns.push_back(line);
                    break;
                }
                state = State::kData;
                insertProperty(line);
                break;
            case State::kData:
                if (line.empty()) {
                    finish();
                    state = State::kNone;
                    break;
                }
                if (line[0] != ' ') {
                    finish();
                    state = State::kMatch;
                    entry.patterns.push_back(line);
                    break;
                }
                insertProperty(line);
                break;
        }
    }
    if (state == State::kData) {
        finish();
    }
}

// The udev lookup key for a query; returns false when no record has the key.
bool IioSource::hwdbLookup(const std::vector<HwdbEntry>& entries, const std::string& query,
                           const char* key, std::string* value) {
    bool found = false;
    for (const HwdbEntry& entry : entries) {
        bool matched = false;
        for (const std::string& pattern : entry.patterns) {
            if (fnmatch(pattern.c_str(), query.c_str(), 0) == 0) {
                matched = true;
                break;
            }
        }
        if (!matched) {
            continue;
        }
        for (const auto& [name, propertyValue] : entry.properties) {
            if (name == key) {
                *value = propertyValue;
                found = true;
            }
        }
    }
    return found;
}

bool parseMountMatrix(const std::string& text, MountMatrix* out) {
    int values[9];
    int count = 0;
    const char* p = text.c_str();
    while (count < 9) {
        while (*p == ' ' || *p == '\t' || *p == '\n' || *p == '\r' || *p == ',' || *p == ';') {
            ++p;
        }
        if (*p == '\0') {
            return false;
        }
        char* end = nullptr;
        const long value = strtol(p, &end, 10);
        if (end == p || value < -1000 || value > 1000) {
            return false;
        }
        values[count++] = static_cast<int>(value);
        p = end;
    }
    while (*p != '\0') {
        if (*p != ' ' && *p != '\t' && *p != '\n' && *p != '\r' && *p != ',' && *p != ';') {
            return false;
        }
        ++p;
    }
    for (int row = 0; row < 3; ++row) {
        for (int col = 0; col < 3; ++col) {
            out->m[row][col] = values[row * 3 + col];
        }
    }
    return true;
}

Vec3 applyMountMatrix(const MountMatrix& matrix, const Vec3& in) {
    return Vec3{
            static_cast<float>(matrix.m[0][0] * in.x + matrix.m[0][1] * in.y +
                               matrix.m[0][2] * in.z),
            static_cast<float>(matrix.m[1][0] * in.x + matrix.m[1][1] * in.y +
                               matrix.m[1][2] * in.z),
            static_cast<float>(matrix.m[2][0] * in.x + matrix.m[2][1] * in.y +
                               matrix.m[2][2] * in.z),
    };
}

const char* sensorKindName(SensorKind kind) {
    switch (kind) {
        case SensorKind::None:
            return "none";
        case SensorKind::Accelerometer:
            return "accelerometer";
        case SensorKind::Gyroscope:
            return "gyroscope";
        case SensorKind::Magnetometer:
            return "magnetometer";
        case SensorKind::Light:
            return "light";
    }
    return "unknown";
}

bool classifyIioDevice(const std::vector<std::string>& files, SensorKind* kind) {
    // The channel names are the kernel's own and do not change with the
    // driver: the type of the channel decides the prefix. A device with an
    // accelerometer's channels is an accelerometer, whatever it calls itself.
    if (hasFile(files, "in_accel_x_raw")) {
        *kind = SensorKind::Accelerometer;
        return true;
    }
    if (hasFile(files, "in_anglvel_x_raw")) {
        *kind = SensorKind::Gyroscope;
        return true;
    }
    if (hasFile(files, "in_magn_x_raw")) {
        *kind = SensorKind::Magnetometer;
        return true;
    }
    if (hasFile(files, "in_illuminance_raw")) {
        *kind = SensorKind::Light;
        return true;
    }
    return false;
}

namespace {

// A smooth bump: 1 at the centre, 0 at the edges, and nothing outside.
double bump(double phase, double centre, double width) {
    const double d = (phase - centre) / width;
    if (d <= -1.0 || d >= 1.0) {
        return 0.0;
    }
    const double c = std::cos(d * M_PI * 0.5);
    return c * c;
}

// The tilt of the tablet's face, in radians: the sway, and the wrist's turn
// while the grip is shifting.
struct Tilt {
    double x = 0.0;
    double y = 0.0;
    double z = 0.0;
};

Tilt tiltAt(double seconds) {
    Tilt tilt;
    tilt.x = kSwayDegreesX * kDegToRad * std::sin(2.0 * M_PI * seconds / kSwayPeriodX + 0.4);
    tilt.y = kSwayDegreesY * kDegToRad * std::sin(2.0 * M_PI * seconds / kSwayPeriodY + 2.1);
    tilt.z = kSwayDegreesZ * kDegToRad * std::sin(2.0 * M_PI * seconds / kSwayPeriodZ + 3.7);
    // The grip shift: the wrist turns the tablet a little, once every
    // kGripPeriod seconds.
    const double phase = std::fmod(seconds, kGripPeriod);
    const double turn = bump(phase, kGripPeriod * 0.5, kGripTurnPeriod);
    if (turn > 0.0) {
        const double angle = kGripTurnDegrees * kDegToRad *
                             std::sin(2.0 * M_PI * (phase - kGripPeriod * 0.5) / kGripTurnPeriod);
        tilt.x += turn * angle;
        tilt.y += turn * angle * 0.6;
    }
    return tilt;
}

// The rate the tilt is changing at, in radians per second. It is taken from
// the tilt itself, so the gyroscope and the accelerometer always agree.
Vec3 tiltRateAt(double seconds) {
    constexpr double kStep = 0.02;
    const Tilt before = tiltAt(seconds - kStep);
    const Tilt after = tiltAt(seconds + kStep);
    return Vec3{static_cast<float>((after.x - before.x) / (2.0 * kStep)),
                static_cast<float>((after.y - before.y) / (2.0 * kStep)),
                static_cast<float>((after.z - before.z) / (2.0 * kStep))};
}

// The hand's own bob: the linear acceleration a held tablet sees.
Vec3 bobAt(double seconds) {
    const double w = 2.0 * M_PI / kBobPeriod;
    return Vec3{static_cast<float>(kBobAmplitude * std::sin(w * seconds)),
                static_cast<float>(kBobAmplitude * 0.6 * std::sin(w * seconds + 1.3)), 0.0f};
}

// The lift: the tablet is up for a moment while the hand shifts its grip.
double liftAt(double seconds) {
    const double phase = std::fmod(seconds, kGripPeriod);
    return bump(phase, kGripPeriod * 0.5, kGripLiftWidth);
}

}  // namespace

void modelReading(SensorKind kind, double seconds, Reading* out) {
    switch (kind) {
        case SensorKind::None:
            break;
        case SensorKind::Accelerometer: {
            const Tilt tilt = tiltAt(seconds);
            const Vec3 bob = bobAt(seconds);
            // The weight, in the tablet's own frame: the face is tilted, so
            // the weight is not straight down any more. The lift takes some
            // of it away, which is what being lifted looks like.
            const float g = static_cast<float>(kGravity);
            out->vector = Vec3{
                    -static_cast<float>(tilt.y) * g + bob.x + noise(kAccelNoise),
                    static_cast<float>(tilt.x) * g + bob.y + noise(kAccelNoise),
                    g * static_cast<float>(std::cos(tilt.x) * std::cos(tilt.y)) -
                            static_cast<float>(liftAt(seconds) * kGripLift) + noise(kAccelNoise),
            };
            break;
        }
        case SensorKind::Gyroscope: {
            // The rate the tablet is turning at: the sway, the wrist's turn
            // and the jitter of the sensor itself.
            const Vec3 rate = tiltRateAt(seconds);
            out->vector = Vec3{rate.x + noise(kGyroNoise), rate.y + noise(kGyroNoise),
                               rate.z + noise(kGyroNoise)};
            break;
        }
        case SensorKind::Magnetometer: {
            const double inclination = kInclinationDeg * M_PI / 180.0;
            const double fx = 0.0;
            const double fy = kEarthField * std::cos(inclination);
            const double fz = kEarthField * std::sin(inclination);
            // The field does not move, the tablet does: the field in the
            // tablet's own frame is the world's field turned back by the
            // tilt.
            const Tilt tilt = tiltAt(seconds);
            out->vector = Vec3{
                    static_cast<float>(fx - (tilt.y * fz - tilt.z * fy)) + noise(kMagNoise),
                    static_cast<float>(fy - (tilt.z * fx - tilt.x * fz)) + noise(kMagNoise),
                    static_cast<float>(fz - (tilt.x * fy - tilt.y * fx)) + noise(kMagNoise),
            };
            break;
        }
        case SensorKind::Light:
            // A lit room, with the light sensor's own noise on top: the
            // light does not change, but the reading does.
            out->scalar = kModeledLux + noise(kLightNoise);
            break;
    }
}

IioSource::IioSource(SensorKind kind, const std::string& root, double rescanSeconds,
                     const std::string& hwdbDir, const std::string& dmiModaliasPath)
    : mKind(kind),
      mRoot(root),
      mHwdbDir(hwdbDir),
      mDmiModaliasPath(dmiModaliasPath),
      mRescanSeconds(rescanSeconds) {}

void IioSource::loadHwdb() {
    if (mHwdbLoaded) {
        return;
    }
    mHwdbLoaded = true;
    for (const std::string& name : listDir(mHwdbDir)) {
        if (name.size() < 5 || name.compare(name.size() - 5, 5, ".hwdb") != 0) {
            continue;
        }
        std::string content;
        if (readFile(mHwdbDir + "/" + name, &content)) {
            parseHwdb(content, &mHwdb);
        }
    }
    if (mHwdbDir == "/vendor/etc/sensors/hwdb.d") {
        std::string content;
        if (readFile("/vendor/etc/hwdb.d/60-sensor.hwdb", &content)) {
            parseHwdb(content, &mHwdb);
        }
    }
}

void IioSource::resolveMountMatrix(const std::string& dir) {
    mMountMatrix = MountMatrix{};
    if (mKind == SensorKind::Light) {
        return;
    }

    // The kernel's own mount matrix for this sensor kind.
    MountMatrix kernelMatrix;
    bool haveKernel = false;
    const std::string prefix(channelPrefix(mKind));
    const std::vector<std::string> candidates = {
            dir + "/" + prefix + "_mount_matrix",
            dir + "/in_mount_matrix",
            dir + "/mount_matrix",
    };
    for (const std::string& path : candidates) {
        std::string value;
        MountMatrix parsed;
        if (readFile(path, &value) && parseMountMatrix(value, &parsed)) {
            kernelMatrix = parsed;
            haveKernel = true;
            break;
        }
    }

    // The hwdb's ACCEL_MOUNT_MATRIX is the accelerometer's matrix. Other
    // kinds prefer their own kernel matrix and use it only as a fallback.
    MountMatrix hwdbMatrix;
    bool haveHwdb = false;
    const std::string modalias = readSensorModalias(dir);
    if (!modalias.empty()) {
        std::string dmi;
        if (readFile(mDmiModaliasPath, &dmi)) {
            stripWhitespace(&dmi);
        }
        loadHwdb();
        std::string label;
        if (readFile(dir + "/label", &label)) {
            stripWhitespace(&label);
        }
        const std::string sensor = udevSanitize(modalias);
        const std::string dmiSanitized = udevSanitize(dmi);
        std::string value;
        bool found = false;
        if (!label.empty()) {
            const std::string query = "sensor:" + udevSanitize(label) + ":modalias:" + sensor +
                                      ":" + dmiSanitized;
            found = hwdbLookup(mHwdb, query, "ACCEL_MOUNT_MATRIX", &value);
        }
        if (!found) {
            const std::string query = "sensor:modalias:" + sensor + ":" + dmiSanitized;
            found = hwdbLookup(mHwdb, query, "ACCEL_MOUNT_MATRIX", &value);
        }
        if (found) {
            MountMatrix parsed;
            if (parseMountMatrix(value, &parsed)) {
                hwdbMatrix = parsed;
                haveHwdb = true;
            }
        }
    }

    if (mKind == SensorKind::Accelerometer) {
        if (haveHwdb) {
            mMountMatrix = hwdbMatrix;
        } else if (haveKernel) {
            mMountMatrix = kernelMatrix;
        }
    } else if (haveKernel) {
        mMountMatrix = kernelMatrix;
    } else if (haveHwdb) {
        mMountMatrix = hwdbMatrix;
    }
}

bool IioSource::discover() {
    // Whatever was found before is gone: the device may have been unplugged.
    mFound = false;
    mDir.clear();
    mDeviceName.clear();
    mScale = 1.0;
    mMountMatrix = MountMatrix{};

    const std::string prefix(channelPrefix(mKind));
    const bool vector = mKind != SensorKind::Light;

    for (const std::string& entry : listDir(mRoot)) {
        const std::string dir = mRoot + "/" + entry;
        const std::vector<std::string> files = listDir(dir);
        if (files.empty()) {
            continue;
        }
        SensorKind found;
        if (!classifyIioDevice(files, &found) || found != mKind) {
            continue;
        }

        mDir = dir;

        std::string deviceName;
        if (readFile(dir + "/name", &deviceName)) {
            while (!deviceName.empty() &&
                   (deviceName.back() == '\n' || deviceName.back() == '\r')) {
                deviceName.pop_back();
            }
        }
        mDeviceName = deviceName.empty() ? entry : deviceName;

        // The scale: the kernel publishes it either once for the whole type
        // ("in_accel_scale") or per channel ("in_accel_x_scale"). A sensor
        // with no scale attribute counts in SI units already, which is what
        // the ACPI light sensor does.
        std::string scale;
        if (readFile(dir + "/" + prefix + "_scale", &scale) ||
            (vector && readFile(dir + "/" + prefix + "_x_scale", &scale))) {
            char* end = nullptr;
            const double parsed = strtod(scale.c_str(), &end);
            if (end != scale.c_str() && parsed > 0.0) {
                mScale = parsed;
            }
        }

        mFound = true;
        resolveMountMatrix(dir);
        return true;
    }
    return false;
}

bool IioSource::bind() {
    // Look the device up, and look it up again now and then: a sensor that is
    // plugged in after the HAL has started has to be found.
    const int64_t now = monotonicNs();
    const bool due =
            !mScanned || mRescanSeconds <= 0.0 ||
            (now - mLastScanNs) >= static_cast<int64_t>(mRescanSeconds * 1e9);
    if (due) {
        mScanned = true;
        mLastScanNs = now;
        discover();
    }
    return mFound;
}

bool IioSource::readChannel(const std::string& channel, double* out) const {
    std::string raw;
    if (!readFile(mDir + "/" + channel + "_raw", &raw)) {
        return false;
    }
    char* end = nullptr;
    const double value = strtod(raw.c_str(), &end);
    if (end == raw.c_str()) {
        return false;
    }
    *out = value * mScale;
    return true;
}

void IioSource::read(Reading* out, double seconds) {
    const std::string prefix(channelPrefix(mKind));

    if (bind()) {
        if (mKind == SensorKind::Light) {
            double lux = 0.0;
            if (readChannel(prefix, &lux)) {
                mHardwareAnswered = true;
                out->scalar = static_cast<float>(lux);
                mLastReading = *out;
                return;
            }
        } else {
            double x = 0.0;
            double y = 0.0;
            double z = 0.0;
            if (readChannel(prefix + "_x", &x) && readChannel(prefix + "_y", &y) &&
                readChannel(prefix + "_z", &z)) {
                mHardwareAnswered = true;
                out->vector = applyMountMatrix(
                        mMountMatrix, Vec3{static_cast<float>(x), static_cast<float>(y),
                                           static_cast<float>(z)});
                mLastReading = *out;
                return;
            }
        }
        // The PC has this sensor, so do not invent a value: repeat the last
        // real sample (zero before the first answer).
        *out = mLastReading;
        return;
    }

    // The PC has no such sensor: the model answers.
    modelReading(mKind, seconds, out);
}

}  // namespace aopc
