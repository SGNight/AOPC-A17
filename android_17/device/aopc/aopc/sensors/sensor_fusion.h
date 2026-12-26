/*
 * The port's sensor fusion: what the port's own sensors are made of.
 *
 * The tablet the port claims to be has nineteen sensors, and only three of
 * them are the silicon: the accelerometer, the gyroscope and the
 * magnetometer. The light sensor is the PC's own. The rest are worked out
 * of those, and this file is the working-out.
 *
 * WHAT IS HERE
 *
 * - The gravity: the accelerometer, low-pass filtered.
 * - The linear acceleration: the accelerometer without the gravity.
 * - The attitude: the tilt from the gravity, the heading from the gyroscope
 *   and the magnetometer. The rotation vector carries all three, and the game
 *   rotation vector carries the gyroscope's heading alone -- which is the
 *   difference between them.
 * - The triggers: the significant motion, the motion, the tilt, the steps,
 *   the pick-up gesture and the device's orientation. These are conditions,
 *   not events: the HAL latches them, because a one-shot sensor reports
 *   once.
 *
 * Nothing here knows about Android, so the same file is compiled for the
 * host by tools/host-tests/sensors-model-test.sh.
 *
 * THE CONVENTIONS
 *
 * The Android sensor API's conventions, taken from the framework's own
 * SensorManager: the rotation vector is a quaternion with the scalar part
 * last (x, y, z, w), and it turns a vector in the device's coordinates into
 * a vector in the earth's. The pitch is the rotation about the device's X
 * axis and the roll the rotation about its Y axis, and the azimuth is the
 * compass heading of the device's top edge.
 */

#ifndef AOPC_SENSORS_SENSOR_FUSION_H
#define AOPC_SENSORS_SENSOR_FUSION_H

#include <cstdint>

#include "sensor_source.h"

namespace aopc {

// A quaternion in the order the Android sensor API uses it: x, y, z and the
// scalar part w last.
struct Quat {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
    float w = 1.0f;
};

// What the fusion knows about the device's pose.
struct Attitude {
    // m/s^2.
    Vec3 gravity;
    Vec3 linearAcceleration;
    // Radians.
    float azimuth = 0.0f;
    float pitch = 0.0f;
    float roll = 0.0f;
    // The rotation vectors. Each is a quaternion, x, y, z, w.
    Quat rotationVector;
    Quat gameRotationVector;
};

// The trigger sensors' conditions. These are levels, not events: the HAL
// latches them, because a one-shot sensor reports once.
struct Conditions {
    bool significantMotion = false;
    bool motion = false;
    bool tilt = false;
    bool step = false;
    uint64_t stepCount = 0;
    // How many times the device has been picked up. It is a count and not a
    // level, because the gesture happens between two samples and a level
    // would be missed.
    uint64_t pickUpCount = 0;
    // 0 = portrait, 1 = landscape, 2 = reverse portrait, 3 = reverse
    // landscape.
    int deviceOrientation = 0;
};

// The fusion itself: it keeps the state between the samples and works out
// the rest.
class Fusion {
  public:
    // The shortest time between two steps, seconds.
    static constexpr float kStepRefractorySeconds = 0.25f;

    // Folds one sample of the raw sensors into the attitude and the
    // conditions. dtSeconds is the time since the last sample.
    void update(const Vec3& accelerometer, const Vec3& gyroscope, const Vec3& magnetometer,
                float dtSeconds, Attitude* attitude, Conditions* conditions);

  private:
    // The filtered gravity, m/s^2.
    Vec3 mGravity{0.0f, 0.0f, 9.80665f};
    // The heading the gyroscope alone says, and the heading the gyroscope
    // says once the magnetometer has pulled it into place.
    float mGyroAzimuth = 0.0f;
    float mAzimuth = 0.0f;
    // How long since the last step.
    float mSinceStepSeconds = kStepRefractorySeconds;
    uint64_t mStepCount = 0;
    // Whether the device is being lifted right now, and how many times it
    // has been picked up.
    bool mLifted = false;
    uint64_t mPickUpCount = 0;
};

}  // namespace aopc

#endif  // AOPC_SENSORS_SENSOR_FUSION_H
