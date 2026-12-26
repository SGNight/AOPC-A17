/*
 * The port's sensor sources: where a sensor's value comes from.
 *
 * Four raw sensors: the accelerometer, the gyroscope, the magnetometer and
 * the light sensor. Each comes from the kernel's IIO subsystem when the PC
 * has that sensor and the kernel has the driver, and from the model
 * otherwise.
 *
 * The model is what a tablet held in a hand reads, and it answers for
 * the sensors the PC does not have -- and for the ones it has but that do
 * not answer a polled read (the HID sensor drivers fill their IIO buffer
 * through a trigger and implement no read_raw).
 *
 * The rest of the port's sensors -- the gravity, the rotation vectors, the
 * triggers -- are worked out of these four by sensor_fusion.h.
 *
 * Nothing here knows about Android. The same file is compiled for the host
 * by tools/host-tests/sensors-model-test.sh, so the classification and the
 * model can be tested without a device and without a build.
 */

#ifndef AOPC_SENSORS_SENSOR_SOURCE_H
#define AOPC_SENSORS_SENSOR_SOURCE_H

#include <string>
#include <vector>

namespace aopc {

// The raw sensors the port reads. None is for the sensors that are not
// read raw: the ones that are worked out of the raw four.
enum class SensorKind {
    None,
    Accelerometer,
    Gyroscope,
    Magnetometer,
    Light,
};

struct Vec3 {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
};

// One reading. There is always one: the model answers for every sensor,
// so a source never has nothing to report.
struct Reading {
    // m/s^2 for the accelerometer, rad/s for the gyroscope, uT for the
    // magnetometer.
    Vec3 vector;
    // lux for the light sensor.
    float scalar = 0.0f;
};

// What a tablet held in a hand reads.
//
// seconds is the model's own clock: the time since the model started. The
// motion is worked out of it, so the same second always gives the same
// reading -- which is what makes the model testable on the host.
void modelReading(SensorKind kind, double seconds, Reading* out);

// A sensor in the kernel's IIO subsystem.
//
// The device is looked up on the first read, and looked up again now and
// then, so a sensor that is plugged in after the HAL has started is picked
// up. The kernel's naming is what decides: an accelerometer exposes
// in_accel_x_raw, a gyroscope in_gyro_x_raw, a magnetometer in_mag_x_raw and
// an ambient light sensor in_illuminance_raw. The device's own "name" file
// ("accel_3d", "gyro_3d", "als") is only a label -- driver names are not
// consistent, the channel names are.
class IioSource {
  public:
    // rescanSeconds is how often the device is looked up again; zero means
    // every read.
    explicit IioSource(SensorKind kind, const std::string& root = "/sys/bus/iio/devices",
                        double rescanSeconds = 5.0);

    // Looks the device up. Returns false when the PC has no such sensor --
    // which is the answer, not an error.
    bool bind();

    // Reads one sample: the device's value when it answers, the model's when
    // it does not. seconds is the model's clock, as in modelReading.
    void read(Reading* out, double seconds);

    // The IIO device this source is bound to ("accel_3d"), or empty when
    // there is none.
    const std::string& deviceName() const { return mDeviceName; }

    // True once the hardware has answered a sample.
    bool hardwareAnswered() const { return mHardwareAnswered; }

  private:
    // Finds the device and the channels to read. Returns false when the PC has
    // no such sensor.
    bool discover();

    // Reads one channel's raw value, scaled into SI units.
    bool readChannel(const std::string& channel, double* out) const;

    SensorKind mKind;
    std::string mRoot;
    std::string mDir;
    std::string mDeviceName;
    double mScale = 1.0;
    double mRescanSeconds;
    bool mFound = false;
    bool mScanned = false;
    bool mHardwareAnswered = false;
    // The monotonic time of the last look, in nanoseconds.
    int64_t mLastScanNs = 0;
};

// Which sensor an IIO device carries, decided by the files it exposes.
//
// files is the list of the device directory's entries, e.g.
// {"in_accel_x_raw", "in_accel_y_raw", "in_accel_z_raw", "in_accel_scale", "name"}.
// Returns false when the device is not a sensor this HAL knows.
bool classifyIioDevice(const std::vector<std::string>& files, SensorKind* kind);

// The name of a kind, for the log.
const char* sensorKindName(SensorKind kind);

}  // namespace aopc

#endif  // AOPC_SENSORS_SENSOR_SOURCE_H
