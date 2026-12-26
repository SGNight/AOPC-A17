/*
 * The port's sensors, tested on the host.
 *
 * Three pieces of logic can be wrong here without the device saying
 * anything: the classification (which IIO device is which sensor), the
 * model (what a tablet lying flat on a desk reads), and the fusion (what
 * the port's own sensors are made of). A mis-classified device reads the
 * wrong channels, a wrong model reads the wrong numbers for ever, and a
 * wrong fusion reads a wrong attitude -- with no error anywhere.
 *
 * The fusion's conventions are checked against the framework's own: the
 * matrix the legacy getRotationMatrix builds out of the gravity and the
 * magnetic field, and the quaternion it becomes.
 */

#include <cerrno>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

#include "sensor_fusion.h"
#include "sensor_source.h"

namespace {

int gFailures = 0;

// One directory per run, so a second run never meets its own leftovers.
std::string gRoot;

void check(bool ok, const std::string& what) {
    if (ok) {
        std::fprintf(stderr, "ok: %s\n", what.c_str());
    } else {
        ++gFailures;
        std::fprintf(stderr, "FAIL: %s\n", what.c_str());
    }
}

bool near(float a, float b, float epsilon) {
    return std::fabs(a - b) <= epsilon;
}

void writeFile(const std::string& path, const std::string& text) {
    FILE* file = std::fopen(path.c_str(), "w");
    if (file == nullptr) {
        std::fprintf(stderr, "FAIL: cannot write %s\n", path.c_str());
        ++gFailures;
        return;
    }
    std::fwrite(text.data(), 1, text.size(), file);
    std::fclose(file);
}

void makeDir(const std::string& path) {
    if (mkdir(path.c_str(), 0755) != 0 && errno != EEXIST) {
        std::fprintf(stderr, "FAIL: cannot create %s\n", path.c_str());
        ++gFailures;
    }
}

// A fake IIO device directory: a name and a set of channel files.
void makeDevice(const std::string& root, const std::string& device, const std::string& name,
                const std::vector<std::pair<std::string, std::string>>& channels) {
    const std::string dir = root + "/" + device;
    makeDir(dir);
    writeFile(dir + "/name", name + "\n");
    for (const auto& channel : channels) {
        writeFile(dir + "/" + channel.first, channel.second);
    }
}

void testClassification() {
    aopc::SensorKind kind = aopc::SensorKind::Light;

    check(aopc::classifyIioDevice({"name", "in_accel_x_raw", "in_accel_y_raw", "in_accel_z_raw",
                                    "in_accel_scale"},
                                   &kind) &&
                  kind == aopc::SensorKind::Accelerometer,
          "a device with in_accel_x_raw is the accelerometer");

    check(aopc::classifyIioDevice({"name", "in_gyro_x_raw", "in_gyro_y_raw", "in_gyro_z_raw"},
                                   &kind) &&
                  kind == aopc::SensorKind::Gyroscope,
          "a device with in_gyro_x_raw is the gyroscope");

    check(aopc::classifyIioDevice({"name", "in_mag_x_raw", "in_mag_y_raw", "in_mag_z_raw"}, &kind) &&
                  kind == aopc::SensorKind::Magnetometer,
          "a device with in_mag_x_raw is the magnetometer");

    check(aopc::classifyIioDevice({"name", "in_illuminance_raw"}, &kind) &&
                  kind == aopc::SensorKind::Light,
          "a device with in_illuminance_raw is the light sensor");

    check(!aopc::classifyIioDevice({"name", "in_voltage_raw", "scan_elements"}, &kind),
          "a device with no sensor channel is not a sensor this HAL knows");
}

void testModel() {
    aopc::Reading reading;

    // The model jitters, the way a real sensor does: the mean is right and
    // the noise is about what a real sensor's is.
    aopc::modelReading(aopc::SensorKind::Accelerometer, 0.0, &reading);
    check(near(reading.vector.z, 9.80665f, 0.5f) && std::fabs(reading.vector.x) < 0.5f &&
                  std::fabs(reading.vector.y) < 0.5f,
          "the modelled accelerometer reads its weight, with the noise of a real sensor");

    // The gyroscope reads a small motion: a tablet in a hand turns a
    // little, but not much. And the hand shifts its grip now and then,
    // which lifts the tablet for a moment.
    float peakRate = 0.0f;
    float lowestWeight = 1000.0f;
    for (int i = 0; i < 7000; ++i) {
        const double seconds = i * 0.01;
        aopc::modelReading(aopc::SensorKind::Gyroscope, seconds, &reading);
        const float rate = std::sqrt(reading.vector.x * reading.vector.x +
                                     reading.vector.y * reading.vector.y +
                                     reading.vector.z * reading.vector.z);
        if (rate > peakRate) {
            peakRate = rate;
        }
        aopc::modelReading(aopc::SensorKind::Accelerometer, seconds, &reading);
        const float weight = std::sqrt(reading.vector.x * reading.vector.x +
                                       reading.vector.y * reading.vector.y +
                                       reading.vector.z * reading.vector.z);
        if (weight < lowestWeight) {
            lowestWeight = weight;
        }
    }
    check(peakRate > 0.005f && peakRate < 0.12f,
          "the modelled gyroscope reads a small in-hand motion, and nothing wild");
    check(lowestWeight < 8.0f,
          "the modelled tablet is lifted now and then, the way a hand shifts its grip");

    aopc::modelReading(aopc::SensorKind::Magnetometer, 0.0, &reading);
    const float strength =
            std::sqrt(reading.vector.x * reading.vector.x + reading.vector.y * reading.vector.y +
                      reading.vector.z * reading.vector.z);
    check(near(strength, 50.0f, 1.0f), "the modelled magnetic field is 50 uT strong");
    check(reading.vector.y > 0.0f && reading.vector.z < 0.0f,
          "the modelled magnetic field points north and down");

    aopc::modelReading(aopc::SensorKind::Light, 0.0, &reading);
    check(near(reading.scalar, 250.0f, 5.0f), "the modelled light sensor reads a lit room");

    // Two readings in a row are not the same number: a sensor that never
    // changed would not be a sensor.
    aopc::Reading first;
    aopc::Reading second;
    aopc::modelReading(aopc::SensorKind::Accelerometer, 0.0, &first);
    aopc::modelReading(aopc::SensorKind::Accelerometer, 0.0, &second);
    check(first.vector.z != second.vector.z, "the model moves, the way a real sensor does");
}

void testIioSource() {
    const std::string root = gRoot + "/iio";
    makeDir(root);
    makeDevice(root, "iio:device0", "accel_3d",
               {{"in_accel_x_raw", "100\n"},
                {"in_accel_y_raw", "200\n"},
                {"in_accel_z_raw", "300\n"},
                {"in_accel_scale", "0.01\n"}});
    makeDevice(root, "iio:device1", "als", {{"in_illuminance_raw", "42\n"}});

    aopc::IioSource accel(aopc::SensorKind::Accelerometer, root);
    check(accel.bind(), "the accelerometer binds to the IIO device");
    check(accel.deviceName() == "accel_3d", "the device it bound is named");

    aopc::Reading reading;
    accel.read(&reading, 0.0);
    check(near(reading.vector.x, 1.0f, 0.0001f) && near(reading.vector.y, 2.0f, 0.0001f) &&
                  near(reading.vector.z, 3.0f, 0.0001f),
          "the raw values are scaled into SI units");
    check(accel.hardwareAnswered(), "the hardware answered");

    aopc::IioSource light(aopc::SensorKind::Light, root);
    check(light.bind(), "the light sensor binds");
    light.read(&reading, 0.0);
    check(near(reading.scalar, 42.0f, 0.01f),
          "the light sensor reads lux, with no scale of its own");

    aopc::IioSource gyro(aopc::SensorKind::Gyroscope, root);
    check(!gyro.bind(), "a sensor the PC does not have does not bind");
    gyro.read(&reading, 0.0);
    check(near(reading.vector.z, 0.0f, 0.1f),
          "a sensor with no device answers with the model");

    const std::string empty = gRoot + "/empty";
    makeDir(empty);
    aopc::IioSource accel2(aopc::SensorKind::Accelerometer, empty);
    check(!accel2.bind(), "a machine with no IIO at all binds nothing");
}

void testRescan() {
    // A sensor that is plugged in after the HAL has started has to be found:
    // the device is looked up again, not only once.
    const std::string root = gRoot + "/rescan";
    makeDir(root);

    aopc::IioSource accel(aopc::SensorKind::Accelerometer, root, 0.0);
    check(!accel.bind(), "nothing is plugged in yet");

    makeDevice(root, "iio:device0", "accel_3d",
               {{"in_accel_x_raw", "100\n"},
                {"in_accel_y_raw", "200\n"},
                {"in_accel_z_raw", "300\n"},
                {"in_accel_scale", "0.01\n"}});

    check(accel.bind(), "the sensor that was plugged in is found on the next look");
    aopc::Reading reading;
    accel.read(&reading, 0.0);
    check(near(reading.vector.z, 3.0f, 0.0001f) && accel.hardwareAnswered(),
          "and it answers with its own value");
}

void testFallback() {
    // A device that is there but does not answer: the HID sensor drivers fill
    // their buffer through a trigger and have no polled read.
    const std::string root = gRoot + "/fallback";
    makeDir(root);
    makeDevice(root, "iio:device0", "accel_3d", {{"in_accel_x_raw", "not-a-number\n"}});

    aopc::IioSource silent(aopc::SensorKind::Accelerometer, root);
    aopc::Reading reading;
    silent.read(&reading, 0.0);
    check(near(reading.vector.z, 9.80665f, 0.1f),
          "a device that does not answer falls back to the model");
    check(!silent.hardwareAnswered(), "a source that never heard from the hardware is not it");
}

// --- The fusion -------------------------------------------------------

// A row-major 3x3 matrix.
struct Mat3 {
    float m[3][3];
};

Mat3 multiply(const Mat3& a, const Mat3& b) {
    Mat3 r{};
    for (int i = 0; i < 3; ++i) {
        for (int j = 0; j < 3; ++j) {
            for (int k = 0; k < 3; ++k) {
                r.m[i][j] += a.m[i][k] * b.m[k][j];
            }
        }
    }
    return r;
}

// The rotation about an axis, in the sense the framework's quat.h uses.
Mat3 rotationAbout(float ax, float ay, float az, float radians) {
    Mat3 r{};
    const float c = std::cos(radians);
    const float s = std::sin(radians);
    const float t = 1.0f - c;
    r.m[0][0] = t * ax * ax + c;
    r.m[0][1] = t * ax * ay - s * az;
    r.m[0][2] = t * ax * az + s * ay;
    r.m[1][0] = t * ax * ay + s * az;
    r.m[1][1] = t * ay * ay + c;
    r.m[1][2] = t * ay * az - s * ax;
    r.m[2][0] = t * ax * az - s * ay;
    r.m[2][1] = t * ay * az + s * ax;
    r.m[2][2] = t * az * az + c;
    return r;
}

// A vector in the device's coordinates, from one in the earth's: the
// matrix turns a device vector into an earth one, so the other way round is
// the transpose.
aopc::Vec3 toDevice(const Mat3& r, const aopc::Vec3& earth) {
    return aopc::Vec3{r.m[0][0] * earth.x + r.m[1][0] * earth.y + r.m[2][0] * earth.z,
                       r.m[0][1] * earth.x + r.m[1][1] * earth.y + r.m[2][1] * earth.z,
                       r.m[0][2] * earth.x + r.m[1][2] * earth.y + r.m[2][2] * earth.z};
}

// The matrix the framework's legacy getRotationMatrix builds out of the
// gravity and the magnetic field.
Mat3 legacyMatrix(const aopc::Vec3& gravity, const aopc::Vec3& geomagnetic) {
    const float aLength = std::sqrt(gravity.x * gravity.x + gravity.y * gravity.y +
                                     gravity.z * gravity.z);
    const aopc::Vec3 a{gravity.x / aLength, gravity.y / aLength, gravity.z / aLength};

    aopc::Vec3 h{geomagnetic.y * a.z - geomagnetic.z * a.y, geomagnetic.z * a.x -
                                                                  geomagnetic.x * a.z,
                 geomagnetic.x * a.y - geomagnetic.y * a.x};
    const float hLength = std::sqrt(h.x * h.x + h.y * h.y + h.z * h.z);
    h.x /= hLength;
    h.y /= hLength;
    h.z /= hLength;

    const aopc::Vec3 m{a.y * h.z - a.z * h.y, a.z * h.x - a.x * h.z, a.x * h.y - a.y * h.x};

    Mat3 r{};
    r.m[0][0] = h.x;
    r.m[0][1] = h.y;
    r.m[0][2] = h.z;
    r.m[1][0] = m.x;
    r.m[1][1] = m.y;
    r.m[1][2] = m.z;
    r.m[2][0] = a.x;
    r.m[2][1] = a.y;
    r.m[2][2] = a.z;
    return r;
}

// The matrix a quaternion stands for, in the framework's own convention:
// the scalar part is w and the vector part is (x, y, z).
Mat3 quatMatrix(const aopc::Quat& q) {
    const float q0 = q.w;
    const float q1 = q.x;
    const float q2 = q.y;
    const float q3 = q.z;
    Mat3 r{};
    r.m[0][0] = 1 - 2 * (q2 * q2 + q3 * q3);
    r.m[0][1] = 2 * (q1 * q2 - q3 * q0);
    r.m[0][2] = 2 * (q1 * q3 + q2 * q0);
    r.m[1][0] = 2 * (q1 * q2 + q3 * q0);
    r.m[1][1] = 1 - 2 * (q1 * q1 + q3 * q3);
    r.m[1][2] = 2 * (q2 * q3 - q1 * q0);
    r.m[2][0] = 2 * (q1 * q3 - q2 * q0);
    r.m[2][1] = 2 * (q2 * q3 + q1 * q0);
    r.m[2][2] = 1 - 2 * (q1 * q1 + q2 * q2);
    return r;
}

// An angle in (-pi, pi]: the framework's own convention for the
// azimuth, which is atan2's.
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

bool sameMatrix(const Mat3& a, const Mat3& b, float epsilon) {
    for (int i = 0; i < 3; ++i) {
        for (int j = 0; j < 3; ++j) {
            if (!near(a.m[i][j], b.m[i][j], epsilon)) {
                return false;
            }
        }
    }
    return true;
}

// The magnetic field in the earth's coordinates: 50 uT, pointing north and
// dipping 60 degrees down.
aopc::Vec3 earthField() {
    const float inclination = -60.0f * 3.14159265f / 180.0f;
    return aopc::Vec3{0.0f, 50.0f * std::cos(inclination), 50.0f * std::sin(inclination)};
}

void testFusionAgainstTheFramework() {
    // For a set of poses: the attitude the fusion works out has to be the
    // attitude the framework's own mathematics would give.
    const float poses[][3] = {
            {0.0f, 0.0f, 0.0f},      {30.0f, 0.0f, 0.0f},   {90.0f, 0.0f, 0.0f},
            {180.0f, 0.0f, 0.0f},    {270.0f, 0.0f, 0.0f},  {0.0f, 45.0f, 0.0f},
            {0.0f, -45.0f, 0.0f},    {0.0f, 0.0f, 45.0f},   {0.0f, 0.0f, -45.0f},
            {45.0f, 30.0f, -20.0f},  {200.0f, -60.0f, 15.0f},
    };

    for (const auto& pose : poses) {
        const float azimuth = pose[0] * 3.14159265f / 180.0f;
        const float pitch = pose[1] * 3.14159265f / 180.0f;
        const float roll = pose[2] * 3.14159265f / 180.0f;

        // The pose: the device's coordinates turned into the earth's.
        const Mat3 truth = multiply(multiply(rotationAbout(0.0f, 0.0f, 1.0f, -azimuth),
                                             rotationAbout(1.0f, 0.0f, 0.0f, -pitch)),
                                    rotationAbout(0.0f, 1.0f, 0.0f, roll));

        // What the framework's own legacy matrix makes of the same pose.
        const aopc::Vec3 gravity = toDevice(truth, aopc::Vec3{0.0f, 0.0f, 9.80665f});
        const aopc::Vec3 geomagnetic = toDevice(truth, earthField());
        check(sameMatrix(legacyMatrix(gravity, geomagnetic), truth, 0.001f),
              "the legacy matrix agrees with the pose");

        // And what the fusion makes of it.
        aopc::Fusion fusion;
        aopc::Attitude attitude;
        aopc::Conditions conditions;
        for (int i = 0; i < 4000; ++i) {
            fusion.update(gravity, aopc::Vec3{}, geomagnetic, 0.01f, &attitude, &conditions);
        }
        check(sameMatrix(quatMatrix(attitude.rotationVector), truth, 0.01f),
              "the fusion's rotation vector agrees with the pose");

        check(near(wrapAngle(attitude.azimuth - azimuth), 0.0f, 0.02f),
              "the fusion's azimuth agrees with the pose");
        check(near(attitude.pitch, pitch, 0.02f), "the fusion's pitch agrees with the pose");
        check(near(attitude.roll, roll, 0.02f), "the fusion's roll agrees with the pose");
    }
}

void testFusionOnTheModel() {
    // The model is a tablet held in a hand, pointing north: the attitude
    // is nearly the identity, and the linear acceleration is small.
    aopc::Fusion fusion;
    aopc::Attitude attitude;
    aopc::Conditions conditions;
    aopc::Reading accel;
    aopc::Reading gyro;
    aopc::Reading mag;
    for (int i = 0; i < 1000; ++i) {
        const double seconds = i * 0.01;
        aopc::modelReading(aopc::SensorKind::Accelerometer, seconds, &accel);
        aopc::modelReading(aopc::SensorKind::Gyroscope, seconds, &gyro);
        aopc::modelReading(aopc::SensorKind::Magnetometer, seconds, &mag);
        fusion.update(accel.vector, gyro.vector, mag.vector, 0.01f, &attitude, &conditions);
    }

    check(near(attitude.gravity.z, 9.80665f, 0.1f) && std::fabs(attitude.gravity.x) < 0.4f &&
                  std::fabs(attitude.gravity.y) < 0.4f,
          "the modelled tablet's weight is down, and only a little to one side");
    check(std::fabs(attitude.linearAcceleration.x) < 0.6f &&
                  std::fabs(attitude.linearAcceleration.y) < 0.6f &&
                  std::fabs(attitude.linearAcceleration.z) < 0.6f,
          "a tablet in a hand does not accelerate much");
    check(near(attitude.azimuth, 0.0f, 0.3f), "the modelled tablet points north");
    check(near(attitude.pitch, 0.0f, 0.1f) && near(attitude.roll, 0.0f, 0.1f),
          "the modelled tablet is held nearly flat");
    check(near(attitude.rotationVector.x, 0.0f, 0.1f) &&
                  near(attitude.rotationVector.y, 0.0f, 0.1f) &&
                  near(attitude.rotationVector.z, 0.0f, 0.1f) &&
                  near(attitude.rotationVector.w, 1.0f, 0.1f),
          "the modelled tablet's rotation vector is nearly the identity");
}

void testTriggers() {
    // The tablet is in a hand: it moves a little all the time, and now
    // and then the hand shifts its grip and lifts it.
    {
        aopc::Fusion noisy;
        aopc::Attitude noisyAttitude;
        aopc::Conditions noisyConditions;
        int motionSamples = 0;
        for (int i = 0; i < 7000; ++i) {
            aopc::Reading accel;
            aopc::Reading gyro;
            aopc::Reading mag;
            const double seconds = i * 0.01;
            aopc::modelReading(aopc::SensorKind::Accelerometer, seconds, &accel);
            aopc::modelReading(aopc::SensorKind::Gyroscope, seconds, &gyro);
            aopc::modelReading(aopc::SensorKind::Magnetometer, seconds, &mag);
            noisy.update(accel.vector, gyro.vector, mag.vector, 0.01f, &noisyAttitude,
                         &noisyConditions);
            motionSamples = motionSamples + (noisyConditions.motion ? 1 : 0);
        }
        check(motionSamples > 0, "the modelled tablet moves now and then");
        check(motionSamples < 7000 / 10, "the modelled tablet does not move all the time");
        check(noisyConditions.pickUpCount >= 1,
              "the hand lifts the tablet now and then, and the pick-up gesture fires");
    }

    // A tablet lying still: nothing fires.
    aopc::Fusion fusion;
    aopc::Attitude attitude;
    aopc::Conditions conditions;
    const aopc::Vec3 still{0.0f, 0.0f, 9.80665f};
    for (int i = 0; i < 1000; ++i) {
        fusion.update(still, aopc::Vec3{}, earthField(), 0.01f, &attitude, &conditions);
    }
    check(!conditions.motion, "the motion detector does not fire on a tablet that lies still");
    check(!conditions.significantMotion, "the significant motion detector does not fire either");
    check(!conditions.tilt, "the tilt detector does not fire on a flat tablet");
    check(conditions.stepCount == 0, "the step counter counts no steps");

    // A shake: the motion and the significant motion fire, and a step is
    // counted.
    aopc::Fusion shaken;
    aopc::Conditions shakenConditions;
    bool motionFired = false;
    bool significantFired = false;
    bool stepFired = false;
    for (int i = 0; i < 100; ++i) {
        const aopc::Vec3 shaken0{0.0f, 0.0f, 9.80665f + 4.0f};
        shaken.update(shaken0, aopc::Vec3{}, earthField(), 0.01f, &attitude, &shakenConditions);
        motionFired = motionFired || shakenConditions.motion;
        significantFired = significantFired || shakenConditions.significantMotion;
        stepFired = stepFired || shakenConditions.step;
    }
    check(motionFired, "the motion detector fires on a shake");
    check(significantFired, "the significant motion detector fires on a shake");
    check(stepFired, "a shake is counted as a step");
    check(shakenConditions.stepCount >= 1, "the step counter counts the step");

    // A tablet that is lifted: the weight drops and comes back, and that is
    // a pick-up.
    aopc::Fusion lifted;
    aopc::Conditions liftedConditions;
    for (int i = 0; i < 100; ++i) {
        const aopc::Vec3 inTheAir{0.0f, 0.0f, 6.0f};
        lifted.update(inTheAir, aopc::Vec3{}, earthField(), 0.01f, &attitude, &liftedConditions);
    }
    for (int i = 0; i < 100; ++i) {
        lifted.update(still, aopc::Vec3{}, earthField(), 0.01f, &attitude, &liftedConditions);
    }
    check(liftedConditions.pickUpCount == 1,
          "the pick-up gesture fires when the tablet is lifted and set down");

    // A tablet on its side: the tilt detector fires.
    aopc::Fusion tilted;
    aopc::Conditions tiltedConditions;
    bool tiltFired = false;
    for (int i = 0; i < 200; ++i) {
        const aopc::Vec3 onItsSide{9.80665f, 0.0f, 0.0f};
        tilted.update(onItsSide, aopc::Vec3{}, earthField(), 0.01f, &attitude,
                      &tiltedConditions);
        tiltFired = tiltFired || tiltedConditions.tilt;
    }
    check(tiltFired, "the tilt detector fires on a tablet that is not lying flat");
    check(tiltedConditions.deviceOrientation == 1,
          "a tablet on its right side is landscape");

    // A flat tablet has no orientation to report, and says portrait.
    check(conditions.deviceOrientation == 0, "a flat tablet is portrait");
}

}  // namespace

int main() {
    gRoot = std::string("/tmp/aopc-sensors-test-") + std::to_string(getpid());
    makeDir(gRoot);

    testClassification();
    testModel();
    testIioSource();
    testRescan();
    testFallback();
    testFusionAgainstTheFramework();
    testFusionOnTheModel();
    testTriggers();

    if (gFailures > 0) {
        std::fprintf(stderr, "%d check(s) failed\n", gFailures);
        return EXIT_FAILURE;
    }
    std::fprintf(stderr, "all checks passed\n");
    return EXIT_SUCCESS;
}
