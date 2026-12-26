/*
 * The port's sensor fusion: what the port's own sensors are made of.
 * The header has the contract; this file has the math.
 */

#include "sensor_fusion.h"

#include <cmath>

namespace aopc {
namespace {

// The gravity filter's time constant, seconds. A tenth of a second is what
// a phone's own filter uses: quick enough that a step shows up, slow enough
// that the gravity does not wobble with every sample.
constexpr float kGravityTauSeconds = 0.1f;

// The magnetometer's pull on the heading, seconds. Slow: the magnetometer
// knows the heading badly and noisily, and the gyroscope knows it well and
// only for a while.
constexpr float kHeadingTauSeconds = 5.0f;

// The movement the motion detector sees, m/s^2.
constexpr float kMotionThreshold = 0.5f;

// The movement the significant motion detector sees, m/s^2.
constexpr float kSignificantMotionThreshold = 2.0f;

// The weight below which the device is being lifted, m/s^2. A tablet
// that is off the table, or in the air for a moment, reads less than its
// own weight.
constexpr float kLiftGravity = 8.0f;

// The weight it has to come back to for the pick-up to count as done.
constexpr float kSettledGravity = 9.2f;

// The tilt the tilt detector sees, degrees.
constexpr float kTiltDegrees = 35.0f;

// The movement a step makes, m/s^2.
constexpr float kStepThreshold = 1.5f;

// The up direction of a device lying flat: its Z axis is up, so the up
// direction is nearly the Z axis.
constexpr float kFlatUpZ = 0.7f;

float length(const Vec3& v) {
    return std::sqrt(v.x * v.x + v.y * v.y + v.z * v.z);
}

Vec3 normalized(const Vec3& v) {
    const float len = length(v);
    if (len < 1e-6f) {
        return Vec3{0.0f, 0.0f, 1.0f};
    }
    return Vec3{v.x / len, v.y / len, v.z / len};
}

Vec3 cross(const Vec3& a, const Vec3& b) {
    return Vec3{a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x};
}

float clampUnit(float value) {
    if (value > 1.0f) {
        return 1.0f;
    }
    if (value < -1.0f) {
        return -1.0f;
    }
    return value;
}

// An angle in (-pi, pi].
float wrapAngle(float radians) {
    constexpr float kTwoPi = 6.2831853f;
    while (radians > 3.14159265f) {
        radians -= kTwoPi;
    }
    while (radians <= -3.14159265f) {
        radians += kTwoPi;
    }
    return radians;
}

// Two quaternions, multiplied. The scalar part is w, the vector part is
// (x, y, z).
Quat multiply(const Quat& a, const Quat& b) {
    Quat result;
    result.w = a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z;
    result.x = a.w * b.x + b.w * a.x + a.y * b.z - a.z * b.y;
    result.y = a.w * b.y + b.w * a.y + a.z * b.x - a.x * b.z;
    result.z = a.w * b.z + b.w * a.z + a.x * b.y - a.y * b.x;
    return result;
}

// A rotation of the given angle about the given axis.
Quat rotationAbout(float ax, float ay, float az, float radians) {
    const float half = radians * 0.5f;
    const float s = std::sin(half);
    Quat q;
    q.x = ax * s;
    q.y = ay * s;
    q.z = az * s;
    q.w = std::cos(half);
    return q;
}

// The rotation that turns a vector in the device's coordinates into a vector
// in the earth's: the heading about the earth's up axis, then the tilt about
// the device's own axes.
//
// The signs are the Android ones, taken from the framework's own
// SensorManager.getOrientation: the pitch is the rotation about the X axis
// and the roll the rotation about the Y axis, and the heading of a device
// that is turned clockwise, seen from above, goes down.
Quat quatFromEuler(float azimuth, float pitch, float roll) {
    Quat q = rotationAbout(0.0f, 0.0f, 1.0f, -azimuth);
    q = multiply(q, rotationAbout(1.0f, 0.0f, 0.0f, -pitch));
    q = multiply(q, rotationAbout(0.0f, 1.0f, 0.0f, roll));
    return q;
}

// Which way up the device lies: 0 = portrait, 1 = landscape, 2 = reverse
// portrait, 3 = reverse landscape. The device's own axes: X to the right,
// Y to the top of the screen, Z out of the screen.
int orientationFor(const Vec3& up) {
    if (std::fabs(up.z) > kFlatUpZ) {
        // Lying flat: the screen faces up or down and the question has no
        // answer. Portrait is what the phones say.
        return 0;
    }
    if (up.y > 0.5f) {
        return 0;
    }
    if (up.x > 0.5f) {
        return 1;
    }
    if (up.y < -0.5f) {
        return 2;
    }
    return 3;
}

}  // namespace

void Fusion::update(const Vec3& accelerometer, const Vec3& gyroscope, const Vec3& magnetometer,
                    float dtSeconds, Attitude* attitude, Conditions* conditions) {
    if (dtSeconds <= 0.0f) {
        return;
    }

    // The gravity: the accelerometer, low-pass filtered. The filter has a
    // time constant rather than a factor, so the answer does not depend on
    // how often the samples come.
    const float alpha = 1.0f - std::exp(-dtSeconds / kGravityTauSeconds);
    mGravity.x += alpha * (accelerometer.x - mGravity.x);
    mGravity.y += alpha * (accelerometer.y - mGravity.y);
    mGravity.z += alpha * (accelerometer.z - mGravity.z);

    attitude->gravity = mGravity;
    attitude->linearAcceleration = Vec3{accelerometer.x - mGravity.x,
                                        accelerometer.y - mGravity.y,
                                        accelerometer.z - mGravity.z};

    // The up direction in the device's own coordinates: the accelerometer
    // reads the force that holds the device up, so that is the up.
    const Vec3 up = normalized(mGravity);

    // The tilt, in the framework's conventions.
    const float pitch = std::asin(clampUnit(-up.y));
    const float roll = std::atan2(-up.x, up.z);

    // The heading. A positive rate about the screen's normal turns the
    // device anticlockwise seen from above, and the compass heading counts
    // clockwise, so the heading goes down.
    mGyroAzimuth = wrapAngle(mGyroAzimuth - gyroscope.z * dtSeconds);
    mAzimuth = wrapAngle(mAzimuth - gyroscope.z * dtSeconds);

    // The magnetometer's heading, with the tilt taken out of it: the east
    // and north directions in the device's coordinates, the way the
    // framework's own getRotationMatrix finds them.
    const Vec3 east = cross(magnetometer, up);
    const float eastLength = length(east);
    float magnetometerAzimuth = mAzimuth;
    if (eastLength > 1e-3f) {
        const Vec3 eastUnit{east.x / eastLength, east.y / eastLength, east.z / eastLength};
        const Vec3 north = cross(up, eastUnit);
        magnetometerAzimuth = std::atan2(eastUnit.y, north.y);
    }

    // The heading we believe: the gyroscope's, pulled slowly towards the
    // magnetometer's.
    const float pull = 1.0f - std::exp(-dtSeconds / kHeadingTauSeconds);
    mAzimuth = wrapAngle(mAzimuth + wrapAngle(magnetometerAzimuth - mAzimuth) * pull);

    attitude->azimuth = mAzimuth;
    attitude->pitch = pitch;
    attitude->roll = roll;

    // The two rotation vectors, each with the heading it is entitled to.
    attitude->rotationVector = quatFromEuler(mAzimuth, pitch, roll);
    attitude->gameRotationVector = quatFromEuler(mGyroAzimuth, pitch, roll);

    // The triggers.
    const float deviation = length(attitude->linearAcceleration);
    conditions->significantMotion = deviation > kSignificantMotionThreshold;
    conditions->motion = deviation > kMotionThreshold;

    const float tiltDegrees = std::acos(clampUnit(up.z)) * 180.0f / 3.14159265f;
    conditions->tilt = tiltDegrees > kTiltDegrees;

    // A step is a peak in the acceleration, with a moment between two steps
    // so that one step is not counted as three.
    mSinceStepSeconds += dtSeconds;
    conditions->step = false;
    if (deviation > kStepThreshold && mSinceStepSeconds >= kStepRefractorySeconds) {
        mSinceStepSeconds = 0.0f;
        ++mStepCount;
        conditions->step = true;
    }
    conditions->stepCount = mStepCount;

    // The pick-up gesture: the device's weight drops -- it is in the air,
    // or the hand has lifted it -- and then comes back. That is what a
    // tablet being picked up looks like, and it is counted rather than
    // latched, because it happens between two samples.
    const float magnitude = length(accelerometer);
    if (magnitude < kLiftGravity) {
        mLifted = true;
    } else if (mLifted && magnitude > kSettledGravity) {
        mLifted = false;
        ++mPickUpCount;
    }
    conditions->pickUpCount = mPickUpCount;

    conditions->deviceOrientation = orientationFor(up);
}

}  // namespace aopc
