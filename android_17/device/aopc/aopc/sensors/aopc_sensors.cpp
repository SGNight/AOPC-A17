/*
 * The port's sensors HAL: android.hardware.sensors, AIDL, version 3.
 *
 * WHY IT EXISTS
 *
 * The framework's matrix asks every device for this HAL
 * (hardware/interfaces/compatibility_matrices/compatibility_matrix.202604.xml,
 * android.hardware.sensors ISensors/default, version 2-3) and the port had no
 * answer at all: no service, no sensor list, and no sensor in
 * "dumpsys sensorservice". The Celadon project's mediation HAL is the
 * reference for what such a HAL is supposed to look like, but Celadon runs
 * Android as a guest on another operating system, so it reads the sensors
 * through libiio and an iiod daemon on the host. This port runs Android
 * natively on the same kernel, so it reads the kernel's IIO devices directly
 * and needs no daemon and no libiio.
 *
 * WHAT IT OFFERS
 *
 * Nineteen sensors, the list a Samsung Galaxy Tab S9 Ultra has: the
 * accelerometer, the gyroscope and the magnetometer, the light sensor, the
 * three uncalibrated twins, the five that are worked out of the raw three
 * (the gravity, the linear acceleration, the two rotation vectors and the
 * orientation), and the seven triggers (the significant motion, the step
 * detector and counter, the tilt detector, the pick-up gesture, the device
 * orientation and the motion detector).
 *
 * The names, the makers, the versions, the rates and the modes are a real
 * Samsung tablet's, because a sensor list that said anything else would be
 * the one part of the port that did not look like the device it claims to
 * be. The list is a Galaxy Tab S8 Ultra's (SM-X800, stock Android 15, "adb
 * shell dumpsys sensorservice"); the one part that follows the S9 Ultra --
 * the model the port claims -- is the light sensor's part, a Sensortek
 * STK31610 where the S8 carries a Vishay VEML3328.
 *
 * The three raw motion sensors come from the kernel's IIO subsystem when the
 * PC has that sensor and the kernel has the driver, and from the model
 * otherwise (sensor_source.h says what the model is). The light sensor is
 * read from the kernel's ACPI ambient light sensor when the PC has one.
 * The rest are worked out of those by sensor_fusion.h.
 *
 * WHAT IT IS NOT
 *
 * There is no calibration, no self-test and no drift correction anywhere in
 * this file. The status it reports is the framework's middle claim
 * (ACCURACY_MEDIUM) and never ACCURACY_HIGH, because nothing here has earned
 * the right to say more.
 */

#include <aidl/android/hardware/sensors/BnSensors.h>

#include <aidl/android/hardware/common/fmq/MQDescriptor.h>
#include <aidl/android/hardware/common/fmq/SynchronizedReadWrite.h>
#include <aidl/android/hardware/sensors/Event.h>
#include <aidl/android/hardware/sensors/ISensors.h>
#include <aidl/android/hardware/sensors/ISensorsCallback.h>
#include <aidl/android/hardware/sensors/SensorInfo.h>
#include <aidl/android/hardware/sensors/SensorStatus.h>
#include <aidl/android/hardware/sensors/SensorType.h>

#include <fmq/AidlMessageQueue.h>
#include <fmq/EventFlag.h>

#include <android/binder_manager.h>
#include <android/binder_process.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <ctime>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "sensor_fusion.h"
#include "sensor_source.h"

using ::android::AidlMessageQueue;
using ::android::OK;
using ::android::hardware::EventFlag;
using aidl::android::hardware::common::fmq::MQDescriptor;
using aidl::android::hardware::common::fmq::SynchronizedReadWrite;
using aidl::android::hardware::sensors::BnSensors;
using aidl::android::hardware::sensors::Event;
using aidl::android::hardware::sensors::ISensors;
using aidl::android::hardware::sensors::ISensorsCallback;
using aidl::android::hardware::sensors::SensorInfo;
using aidl::android::hardware::sensors::SensorStatus;
using aidl::android::hardware::sensors::SensorType;
using ndk::ScopedAStatus;

namespace {

using EventPayload = Event::EventPayload;
using Vec3Payload = EventPayload::Vec3;
using Vec4Payload = EventPayload::Vec4;
using UncalPayload = EventPayload::Uncal;
using DataPayload = EventPayload::Data;
using MetaDataEventType = EventPayload::MetaData::MetaDataEventType;

constexpr int64_t kNsPerSecond = 1000000000LL;

// How long the sampling thread sleeps when there is nothing due. It is woken
// early by activate() and batch(), so this is only the idle resolution.
constexpr int64_t kIdleSleepNs = 50 * 1000 * 1000LL;

// The fastest the HAL samples, whatever the framework asks for: the
// framework's own fastest rate.
constexpr int64_t kFastestPeriodNs = 1000000LL;

// The heading's accuracy, radians. A guess, and labelled as one: the
// magnetometer the port reads is either the kernel's or the model's, and
// neither is a good compass.
constexpr float kHeadingAccuracy = 0.5f;

// What a sensor is made of.
enum class Family {
    Raw,           // read straight from the kernel, or from the model
    Uncalibrated,  // the same reading, with no calibration applied
    Fused,         // worked out of the raw sensors
    Trigger,       // fires when something happens
};

// One sensor in the list.
struct SensorDef {
    int32_t handle;
    const char* name;
    const char* vendor;
    int32_t version;
    SensorType type;
    float maxRange;
    float resolution;
    // The fastest and the slowest rate the sensor claims, in microseconds.
    // Zero for the sensors that report a change rather than a rate.
    int32_t minDelayUs;
    int32_t maxDelayUs;
    // The rate the HAL samples it at when the framework does not ask.
    int32_t periodUs;
    int32_t flags;
    const char* permission;
};

// The port's sensors, the way the tablet it claims to be has them.
//
// The names, the makers, the versions, the rates and the modes are a real
// Samsung Galaxy Tab S8 Ultra's (SM-X800, stock Android 15); the port
// claims to be a device of that kind, and a sensor list that said anything
// else would be the one part of the port that did not look like the device
// it claims to be. The light sensor is the one that follows the S9 Ultra,
// the model the port claims: a Sensortek STK31610 where the S8 has a
// Vishay VEML3328.
//
// The rates are the real ones too: an accelerometer that says 400 Hz and
// delivers 1 Hz is worse than one that says nothing.
//
// What is left out is what the real tablet has and the port cannot answer:
// Samsung's own vendor sensors (the auto brightness, the light's colour
// temperature, the grip sensors, the sensor hub) and the wake-up flag on
// the triggers -- the port's kernel has no wakelock for sensors, so a
// sensor that claimed to wake the device would be a lie.
constexpr SensorDef kSensors[] = {
        // The silicon.
        {1, "lsm6dso LSM6DSO Accelerometer", "STMicro", 15933, SensorType::ACCELEROMETER,
         19.6133f, 0.01f, 2403, 1000000, 2500, SensorInfo::SENSOR_FLAG_BITS_CONTINUOUS_MODE, ""},
        {2, "ak0991x AK09918 Magnetometer", "akm", 146988, SensorType::MAGNETIC_FIELD, 2000.0f,
         0.15f, 10000, 1000000, 10000, SensorInfo::SENSOR_FLAG_BITS_CONTINUOUS_MODE, ""},
        {3, "lsm6dso LSM6DSO Gyroscope", "STMicro", 15933, SensorType::GYROSCOPE, 34.9066f,
         0.01f, 2403, 1000000, 2500, SensorInfo::SENSOR_FLAG_BITS_CONTINUOUS_MODE, ""},
        {4, "STK31610 Light Ambient Light Sensor", "SENSORTEK", 256, SensorType::LIGHT, 100000.0f,
         1.0f, 0, 0, 100000, SensorInfo::SENSOR_FLAG_BITS_ON_CHANGE_MODE, ""},
        // The uncalibrated twins.
        {5, "lsm6dso LSM6DSO Accelerometer-Uncalibrated", "STMicro", 15933,
         SensorType::ACCELEROMETER_UNCALIBRATED, 19.6133f, 0.01f, 2403, 1000000, 2500,
         SensorInfo::SENSOR_FLAG_BITS_CONTINUOUS_MODE, ""},
        {6, "lsm6dso LSM6DSO Gyroscope-Uncalibrated", "STMicro", 15933,
         SensorType::GYROSCOPE_UNCALIBRATED, 34.9066f, 0.01f, 2403, 1000000, 2500,
         SensorInfo::SENSOR_FLAG_BITS_CONTINUOUS_MODE, ""},
        {7, "ak0991x AK09918 Magnetometer-Uncalibrated", "akm", 146988,
         SensorType::MAGNETIC_FIELD_UNCALIBRATED, 2000.0f, 0.15f, 10000, 1000000, 10000,
         SensorInfo::SENSOR_FLAG_BITS_CONTINUOUS_MODE, ""},
        // The ones worked out of the three.
        {8, "gravity", "QTI", 1, SensorType::GRAVITY, 19.6133f, 0.01f, 5000, 200000, 5000,
         SensorInfo::SENSOR_FLAG_BITS_CONTINUOUS_MODE, ""},
        {9, "gravity linear_acceleration", "QTI", 1, SensorType::LINEAR_ACCELERATION, 19.6133f,
         0.01f, 5000, 200000, 5000, SensorInfo::SENSOR_FLAG_BITS_CONTINUOUS_MODE, ""},
        {10, "Rotation Vector", "QTI", 1, SensorType::ROTATION_VECTOR, 1.0f, 0.01f, 5000, 200000,
         5000, SensorInfo::SENSOR_FLAG_BITS_CONTINUOUS_MODE, ""},
        {11, "Game Rotation Vector", "QTI", 1, SensorType::GAME_ROTATION_VECTOR, 1.0f, 0.01f, 5000,
         200000, 5000, SensorInfo::SENSOR_FLAG_BITS_CONTINUOUS_MODE, ""},
        {12, "Orientation Sensor", "Samsung Electronics", 1, SensorType::ORIENTATION, 360.0f, 0.01f,
         5000, 0, 5000, SensorInfo::SENSOR_FLAG_BITS_CONTINUOUS_MODE, ""},
        // The triggers.
        {13, "smd", "Samsung", 1, SensorType::SIGNIFICANT_MOTION, 1.0f, 1.0f, 0, 0, 20000,
         SensorInfo::SENSOR_FLAG_BITS_ONE_SHOT_MODE, ""},
        {14, "step_detector", "Samsung", 1, SensorType::STEP_DETECTOR, 1.0f, 1.0f, 0, 0, 20000,
         SensorInfo::SENSOR_FLAG_BITS_SPECIAL_REPORTING_MODE,
         "android.permission.ACTIVITY_RECOGNITION"},
        {15, "step_counter", "Samsung", 1, SensorType::STEP_COUNTER, 100000000.0f, 1.0f, 0, 0,
         100000, SensorInfo::SENSOR_FLAG_BITS_ON_CHANGE_MODE,
         "android.permission.ACTIVITY_RECOGNITION"},
        {16, "Tilt Detector", "Samsung", 1, SensorType::TILT_DETECTOR, 1.0f, 1.0f, 0, 0, 20000,
         SensorInfo::SENSOR_FLAG_BITS_SPECIAL_REPORTING_MODE, ""},
        {17, "Pick Up Gesture", "Samsung", 1, SensorType::PICK_UP_GESTURE, 1.0f, 1.0f, 0, 0, 20000,
         SensorInfo::SENSOR_FLAG_BITS_ONE_SHOT_MODE, ""},
        {18, "auto_rotation Screen Orientation Sensor", "Samsung", 3088,
         SensorType::DEVICE_ORIENTATION, 4.0f, 1.0f, 0, 0, 100000,
         SensorInfo::SENSOR_FLAG_BITS_ON_CHANGE_MODE, ""},
        {19, "Persistent Motion Detector motion_detect", "QTI", 1, SensorType::MOTION_DETECT, 1.0f,
         1.0f, 0, 0, 20000, SensorInfo::SENSOR_FLAG_BITS_ONE_SHOT_MODE, ""},
};

// Which raw sensor feeds this one, if any.
aopc::SensorKind kindFor(SensorType type) {
    switch (type) {
        case SensorType::ACCELEROMETER:
        case SensorType::ACCELEROMETER_UNCALIBRATED:
            return aopc::SensorKind::Accelerometer;
        case SensorType::GYROSCOPE:
        case SensorType::GYROSCOPE_UNCALIBRATED:
            return aopc::SensorKind::Gyroscope;
        case SensorType::MAGNETIC_FIELD:
        case SensorType::MAGNETIC_FIELD_UNCALIBRATED:
            return aopc::SensorKind::Magnetometer;
        case SensorType::LIGHT:
            return aopc::SensorKind::Light;
        default:
            return aopc::SensorKind::None;
    }
}

// What a sensor is made of.
Family familyFor(SensorType type) {
    switch (type) {
        case SensorType::ACCELEROMETER:
        case SensorType::GYROSCOPE:
        case SensorType::MAGNETIC_FIELD:
        case SensorType::LIGHT:
            return Family::Raw;
        case SensorType::ACCELEROMETER_UNCALIBRATED:
        case SensorType::GYROSCOPE_UNCALIBRATED:
        case SensorType::MAGNETIC_FIELD_UNCALIBRATED:
            return Family::Uncalibrated;
        case SensorType::GRAVITY:
        case SensorType::LINEAR_ACCELERATION:
        case SensorType::ROTATION_VECTOR:
        case SensorType::GAME_ROTATION_VECTOR:
        case SensorType::ORIENTATION:
            return Family::Fused;
        default:
            return Family::Trigger;
    }
}

int64_t nowNs() {
    struct timespec ts;
    clock_gettime(CLOCK_BOOTTIME, &ts);
    return static_cast<int64_t>(ts.tv_sec) * kNsPerSecond + ts.tv_nsec;
}

class SensorsService : public BnSensors {
  public:
    SensorsService() {
        // The model's clock starts with the HAL: the motion the model
        // describes is the motion since the HAL came up.
        mModelStartNs = nowNs();
        for (aopc::SensorKind kind : {aopc::SensorKind::Accelerometer, aopc::SensorKind::Gyroscope,
                                      aopc::SensorKind::Magnetometer, aopc::SensorKind::Light}) {
            auto source = std::make_unique<aopc::IioSource>(kind);
            source->bind();
            if (source->deviceName().empty()) {
                ALOGI("aopc_sensors: the %s is modelled: the kernel has no IIO device for it",
                      aopc::sensorKindName(kind));
            } else {
                ALOGI("aopc_sensors: the %s has an IIO device (%s); the model answers when it "
                      "does not",
                      aopc::sensorKindName(kind), source->deviceName().c_str());
            }
            mSources[kind] = std::move(source);
        }

        for (const SensorDef& def : kSensors) {
            addSensor(def);
        }
    }

    ~SensorsService() override { stop(); }

    ScopedAStatus activate(int32_t in_sensorHandle, bool in_enabled) override {
        {
            std::lock_guard<std::mutex> lock(mLock);
            auto it = mSensors.find(in_sensorHandle);
            if (it == mSensors.end()) {
                return ScopedAStatus::fromExceptionCode(EX_ILLEGAL_ARGUMENT);
            }
            Sensor& sensor = *it->second;
            sensor.enabled = in_enabled;
            if (in_enabled) {
                if (sensor.periodNs == 0) {
                    sensor.periodNs = sensor.defaultPeriodNs;
                }
                // A sensor that has just been turned on reports again, even
                // when it has reported the same value before: that is what
                // the framework's own on-change sensors do (Sensor.cpp, the
                // OnChangeSensor::activate), and an app that turns the
                // light sensor on again would otherwise wait for ever for a
                // value it has already seen.
                sensor.reported = false;
                sensor.fired = false;
                sensor.haveStepCount = false;
                sensor.havePickUp = false;
            }
        }
        mWake.notify_all();
        return ScopedAStatus::ok();
    }

    ScopedAStatus batch(int32_t in_sensorHandle, int64_t in_samplingPeriodNs,
                         int64_t /* in_maxReportLatencyNs */) override {
        {
            std::lock_guard<std::mutex> lock(mLock);
            auto it = mSensors.find(in_sensorHandle);
            if (it == mSensors.end()) {
                return ScopedAStatus::fromExceptionCode(EX_ILLEGAL_ARGUMENT);
            }
            Sensor& sensor = *it->second;
            // The framework may ask for a rate the sensor does not have, and
            // may ask for one that is faster than the sensor's minimum. Both
            // are clamped to what the sensor claims it can do.
            const int64_t minPeriod = fastestPeriod(sensor);
            const int64_t maxPeriod = slowestPeriod(sensor);
            int64_t period = in_samplingPeriodNs;
            if (period < minPeriod) {
                period = minPeriod;
            } else if (period > maxPeriod) {
                period = maxPeriod;
            }
            sensor.periodNs = period;
        }
        mWake.notify_all();
        return ScopedAStatus::ok();
    }

    ScopedAStatus flush(int32_t in_sensorHandle) override {
        {
            std::lock_guard<std::mutex> lock(mLock);
            auto it = mSensors.find(in_sensorHandle);
            if (it == mSensors.end() || !it->second->enabled) {
                return ScopedAStatus::fromExceptionCode(EX_ILLEGAL_ARGUMENT);
            }
        }
        Event event{};
        event.sensorHandle = in_sensorHandle;
        event.sensorType = SensorType::META_DATA;
        EventPayload::MetaData meta{};
        meta.what = MetaDataEventType::META_DATA_FLUSH_COMPLETE;
        event.payload.set<EventPayload::Tag::meta>(meta);
        postEvents({event});
        return ScopedAStatus::ok();
    }

    ScopedAStatus getSensorsList(std::vector<SensorInfo>* _aidl_return) override {
        std::lock_guard<std::mutex> lock(mLock);
        for (const auto& entry : mSensors) {
            _aidl_return->push_back(entry.second->info);
        }
        return ScopedAStatus::ok();
    }

    ScopedAStatus initialize(const MQDescriptor<Event, SynchronizedReadWrite>& in_eventQueueDescriptor,
                              const MQDescriptor<int32_t, SynchronizedReadWrite>&
                                      /* in_wakeLockDescriptor */,
                              const std::shared_ptr<ISensorsCallback>& /* in_sensorsCallback */) override {
        stop();

        {
            std::lock_guard<std::mutex> lock(mLock);
            // The AIDL contract: a re-initialised HAL starts with nothing
            // active. The framework asks again after every restart.
            for (auto& entry : mSensors) {
                entry.second->enabled = false;
                entry.second->reported = false;
                entry.second->fired = false;
            }
            mAttitude = aopc::Attitude{};
            mConditions = aopc::Conditions{};
            mLastFusionNs = 0;
        }

        {
            std::lock_guard<std::mutex> lock(mWriteLock);
            mEventQueue = std::make_unique<AidlMessageQueue<Event, SynchronizedReadWrite>>(
                    in_eventQueueDescriptor, true /* resetPointers */);
            if (EventFlag::createEventFlag(mEventQueue->getEventFlagWord(), &mEventQueueFlag) != OK) {
                ALOGE("aopc_sensors: cannot create the event flag");
                mEventQueueFlag = nullptr;
                return ScopedAStatus::fromExceptionCode(EX_ILLEGAL_ARGUMENT);
            }
        }

        // The wake lock queue is not read and the callback is not kept: no
        // sensor here is a wake-up sensor, so the framework never asks for a
        // wake lock and never writes to that queue.
        ALOGI("aopc_sensors: initialized, %zu sensors", mSensors.size());

        mRun.store(true);
        mSamplingThread = std::thread(&SensorsService::samplingLoop, this);
        return ScopedAStatus::ok();
    }

    ScopedAStatus injectSensorData(const Event& /* in_event */) override {
        return ScopedAStatus::fromExceptionCode(EX_UNSUPPORTED_OPERATION);
    }

    ScopedAStatus configDirectReport(int32_t /* in_sensorHandle */,
                                      int32_t /* in_channelHandle */,
                                      ISensors::RateLevel /* in_rate */,
                                      int32_t* _aidl_return) override {
        *_aidl_return = EX_UNSUPPORTED_OPERATION;
        return ScopedAStatus::fromExceptionCode(EX_UNSUPPORTED_OPERATION);
    }

    ScopedAStatus registerDirectChannel(const ISensors::SharedMemInfo& /* in_mem */,
                                         int32_t* _aidl_return) override {
        *_aidl_return = EX_UNSUPPORTED_OPERATION;
        return ScopedAStatus::fromExceptionCode(EX_UNSUPPORTED_OPERATION);
    }

    ScopedAStatus setOperationMode(ISensors::OperationMode in_mode) override {
        if (in_mode == ISensors::OperationMode::NORMAL) {
            return ScopedAStatus::ok();
        }
        // Data injection would mean lying about the sensor: the framework
        // would push its own numbers in and read them back as the device's.
        return ScopedAStatus::fromExceptionCode(EX_UNSUPPORTED_OPERATION);
    }

    ScopedAStatus unregisterDirectChannel(int32_t /* in_channelHandle */) override {
        return ScopedAStatus::fromExceptionCode(EX_UNSUPPORTED_OPERATION);
    }

  private:
    struct Sensor {
        SensorInfo info;
        Family family;
        aopc::SensorKind kind;
        bool enabled = false;
        // The rate the HAL samples at when the framework does not ask, and
        // the rate the framework last asked for.
        int64_t defaultPeriodNs = 0;
        int64_t periodNs = 0;
        int64_t lastSampleNs = 0;
        // For the on-change sensors: what was last reported, and whether
        // anything was reported at all yet.
        bool reported = false;
        float lastScalar = 0.0f;
        // For the one-shot sensors: whether it has already fired since it
        // was turned on.
        bool fired = false;
        // For the step counter: the last count that was reported.
        uint64_t lastStepCount = 0;
        bool haveStepCount = false;
        // For the pick-up gesture: the same.
        uint64_t lastPickUpCount = 0;
        bool havePickUp = false;
    };

    void addSensor(const SensorDef& def) {
        SensorInfo info{};
        info.sensorHandle = def.handle;
        info.name = def.name;
        info.vendor = def.vendor;
        info.version = def.version;
        info.type = def.type;
        info.typeAsString = "";
        info.maxRange = def.maxRange;
        info.resolution = def.resolution;
        // A guess, and labelled as one: the port does not measure the
        // current a sensor would draw.
        info.power = 0.1f;
        info.minDelayUs = def.minDelayUs;
        info.fifoReservedEventCount = 0;
        info.fifoMaxEventCount = 0;
        info.requiredPermission = def.permission;
        info.maxDelayUs = def.maxDelayUs;
        info.flags = def.flags;

        auto sensor = std::make_unique<Sensor>();
        sensor->info = info;
        sensor->family = familyFor(def.type);
        sensor->kind = kindFor(def.type);
        sensor->defaultPeriodNs = static_cast<int64_t>(def.periodUs) * 1000LL;
        mSensors[def.handle] = std::move(sensor);
    }

    // The fastest the HAL samples a sensor, and the slowest. The framework's
    // own fastest rate is the floor: there is nothing below it, and a period
    // of zero would be a spin.
    static int64_t fastestPeriod(const Sensor& sensor) {
        const int64_t claimed = static_cast<int64_t>(sensor.info.minDelayUs) * 1000LL;
        if (claimed > 0) {
            return std::max(claimed, kFastestPeriodNs);
        }
        // The sensors that report a change have no rate of their own: they
        // report as often as the HAL looks, which is the sensor's own rate.
        // A light sensor read every millisecond would be a flood, and a real
        // one is slow.
        return sensor.defaultPeriodNs;
    }

    static int64_t slowestPeriod(const Sensor& sensor) {
        const int64_t claimed = static_cast<int64_t>(sensor.info.maxDelayUs) * 1000LL;
        if (claimed > 0) {
            return claimed;
        }
        // The sensors that report a change have no slowest rate: they report
        // as often as the HAL looks, which is the sensor's own rate.
        return sensor.defaultPeriodNs;
    }

    void stop() {
        mRun.store(false);
        mWake.notify_all();
        if (mSamplingThread.joinable()) {
            mSamplingThread.join();
        }
        std::lock_guard<std::mutex> lock(mWriteLock);
        if (mEventQueueFlag != nullptr) {
            EventFlag::deleteEventFlag(&mEventQueueFlag);
        }
        mEventQueue.reset();
    }

    // The condition a trigger sensor watches for.
    bool triggerCondition(SensorType type) const {
        switch (type) {
            case SensorType::SIGNIFICANT_MOTION:
                return mConditions.significantMotion;
            case SensorType::MOTION_DETECT:
                return mConditions.motion;
            case SensorType::TILT_DETECTOR:
                return mConditions.tilt;
            case SensorType::STEP_DETECTOR:
                return mConditions.step;
            default:
                return false;
        }
    }

    // The event for a sensor, if it has one to report.
    bool buildEvent(Sensor& sensor, const aopc::Reading& accelerometer,
                    const aopc::Reading& gyroscope, const aopc::Reading& magnetometer,
                    double seconds, int64_t timestampNs, Event* event) {
        event->timestamp = timestampNs;
        event->sensorHandle = sensor.info.sensorHandle;
        event->sensorType = sensor.info.type;

        switch (sensor.family) {
            case Family::Raw: {
                // The light is read here, on its own schedule: nothing else
                // is made of it.
                aopc::Reading own;
                const aopc::Reading* reading = &accelerometer;
                if (sensor.kind == aopc::SensorKind::Gyroscope) {
                    reading = &gyroscope;
                } else if (sensor.kind == aopc::SensorKind::Magnetometer) {
                    reading = &magnetometer;
                } else if (sensor.kind == aopc::SensorKind::Light) {
                    mSources[sensor.kind]->read(&own, seconds);
                    reading = &own;
                }
                if (sensor.info.type == SensorType::LIGHT) {
                    // An on-change sensor reports a change, not a rate.
                    if (sensor.reported && reading->scalar == sensor.lastScalar) {
                        return false;
                    }
                    sensor.reported = true;
                    sensor.lastScalar = reading->scalar;
                    event->payload.set<EventPayload::Tag::scalar>(reading->scalar);
                    return true;
                }
                Vec3Payload vec3{};
                vec3.x = reading->vector.x;
                vec3.y = reading->vector.y;
                vec3.z = reading->vector.z;
                // Nothing here calibrates, so nothing here claims more than
                // the middle of the framework's three grades.
                vec3.status = SensorStatus::ACCURACY_MEDIUM;
                event->payload.set<EventPayload::Tag::vec3>(vec3);
                return true;
            }
            case Family::Uncalibrated: {
                const aopc::Reading* reading = &accelerometer;
                if (sensor.kind == aopc::SensorKind::Gyroscope) {
                    reading = &gyroscope;
                } else if (sensor.kind == aopc::SensorKind::Magnetometer) {
                    reading = &magnetometer;
                }
                UncalPayload uncal{};
                uncal.x = reading->vector.x;
                uncal.y = reading->vector.y;
                uncal.z = reading->vector.z;
                // No bias: nothing here calibrates anything, so there is no
                // bias to report.
                uncal.xBias = 0.0f;
                uncal.yBias = 0.0f;
                uncal.zBias = 0.0f;
                event->payload.set<EventPayload::Tag::uncal>(uncal);
                return true;
            }
            case Family::Fused: {
                switch (sensor.info.type) {
                    case SensorType::GRAVITY: {
                        Vec3Payload vec3{};
                        vec3.x = mAttitude.gravity.x;
                        vec3.y = mAttitude.gravity.y;
                        vec3.z = mAttitude.gravity.z;
                        vec3.status = SensorStatus::ACCURACY_MEDIUM;
                        event->payload.set<EventPayload::Tag::vec3>(vec3);
                        return true;
                    }
                    case SensorType::LINEAR_ACCELERATION: {
                        Vec3Payload vec3{};
                        vec3.x = mAttitude.linearAcceleration.x;
                        vec3.y = mAttitude.linearAcceleration.y;
                        vec3.z = mAttitude.linearAcceleration.z;
                        vec3.status = SensorStatus::ACCURACY_MEDIUM;
                        event->payload.set<EventPayload::Tag::vec3>(vec3);
                        return true;
                    }
                    case SensorType::ORIENTATION: {
                        Vec3Payload vec3{};
                        vec3.x = mAttitude.azimuth;
                        vec3.y = mAttitude.pitch;
                        vec3.z = mAttitude.roll;
                        vec3.status = SensorStatus::ACCURACY_MEDIUM;
                        event->payload.set<EventPayload::Tag::vec3>(vec3);
                        return true;
                    }
                    case SensorType::GAME_ROTATION_VECTOR: {
                        Vec4Payload vec4{};
                        vec4.x = mAttitude.gameRotationVector.x;
                        vec4.y = mAttitude.gameRotationVector.y;
                        vec4.z = mAttitude.gameRotationVector.z;
                        vec4.w = mAttitude.gameRotationVector.w;
                        event->payload.set<EventPayload::Tag::vec4>(vec4);
                        return true;
                    }
                    case SensorType::ROTATION_VECTOR: {
                        const aopc::Quat& quat = mAttitude.rotationVector;
                        DataPayload data{};
                        data.values[0] = quat.x;
                        data.values[1] = quat.y;
                        data.values[2] = quat.z;
                        data.values[3] = quat.w;
                        // The heading's accuracy, in radians: the fifth
                        // number of a rotation vector.
                        data.values[4] = kHeadingAccuracy;
                        event->payload.set<EventPayload::Tag::data>(data);
                        return true;
                    }
                    default:
                        return false;
                }
            }
            case Family::Trigger: {
                switch (sensor.info.type) {
                    case SensorType::SIGNIFICANT_MOTION:
                    case SensorType::MOTION_DETECT:
                    case SensorType::TILT_DETECTOR:
                    case SensorType::STEP_DETECTOR: {
                        // A trigger reports once, and then it is done until
                        // it is turned on again.
                        if (sensor.fired || !triggerCondition(sensor.info.type)) {
                            return false;
                        }
                        sensor.fired = true;
                        event->payload.set<EventPayload::Tag::scalar>(1.0f);
                        return true;
                    }
                    case SensorType::STEP_COUNTER: {
                        if (sensor.haveStepCount && sensor.lastStepCount == mConditions.stepCount) {
                            return false;
                        }
                        sensor.haveStepCount = true;
                        sensor.lastStepCount = mConditions.stepCount;
                        event->payload.set<EventPayload::Tag::stepCount>(
                                static_cast<int64_t>(mConditions.stepCount));
                        return true;
                    }
                    case SensorType::PICK_UP_GESTURE: {
                        // The gesture is counted and not latched: it happens
                        // between two samples, and a level would be missed.
                        if (sensor.havePickUp &&
                            sensor.lastPickUpCount == mConditions.pickUpCount) {
                            return false;
                        }
                        sensor.havePickUp = true;
                        sensor.lastPickUpCount = mConditions.pickUpCount;
                        event->payload.set<EventPayload::Tag::scalar>(1.0f);
                        return true;
                    }
                    case SensorType::DEVICE_ORIENTATION: {
                        const float orientation =
                                static_cast<float>(mConditions.deviceOrientation);
                        if (sensor.reported && sensor.lastScalar == orientation) {
                            return false;
                        }
                        sensor.reported = true;
                        sensor.lastScalar = orientation;
                        event->payload.set<EventPayload::Tag::scalar>(orientation);
                        return true;
                    }
                    default:
                        return false;
                }
            }
        }
        return false;
    }

    bool postEvents(const std::vector<Event>& events) {
        if (events.empty()) {
            return false;
        }
        std::lock_guard<std::mutex> lock(mWriteLock);
        if (mEventQueue == nullptr || mEventQueueFlag == nullptr) {
            return false;
        }
        if (!mEventQueue->write(events.data(), events.size())) {
            ALOGW("aopc_sensors: the event queue refused %zu events", events.size());
            return false;
        }
        mEventQueueFlag->wake(ISensors::EVENT_QUEUE_FLAG_BITS_READ_AND_PROCESS);
        return true;
    }

    void samplingLoop() {
        while (mRun.load()) {
            std::vector<Event> events;
            int64_t nextDeadline = nowNs() + kIdleSleepNs;

            {
                std::lock_guard<std::mutex> lock(mLock);
                const int64_t now = nowNs();
                // The model's own clock: the seconds since the HAL came up.
                const double seconds = static_cast<double>(now - mModelStartNs) /
                                       static_cast<double>(kNsPerSecond);

                // What has to be read for this tick: the raw sensors that
                // somebody is listening to, and the raw sensors the fused
                // ones are made of.
                bool needAccelerometer = false;
                bool needGyroscope = false;
                bool needMagnetometer = false;
                bool needFusion = false;
                for (const auto& entry : mSensors) {
                    const Sensor& sensor = *entry.second;
                    if (!sensor.enabled) {
                        continue;
                    }
                    if (sensor.family == Family::Fused || sensor.family == Family::Trigger) {
                        needFusion = true;
                        continue;
                    }
                    switch (sensor.kind) {
                        case aopc::SensorKind::Accelerometer:
                            needAccelerometer = true;
                            break;
                        case aopc::SensorKind::Gyroscope:
                            needGyroscope = true;
                            break;
                        case aopc::SensorKind::Magnetometer:
                            needMagnetometer = true;
                            break;
                        default:
                            break;
                    }
                }
                if (needFusion) {
                    needAccelerometer = true;
                    needGyroscope = true;
                    needMagnetometer = true;
                }

                aopc::Reading accelerometer;
                aopc::Reading gyroscope;
                aopc::Reading magnetometer;
                if (needAccelerometer) {
                    mSources[aopc::SensorKind::Accelerometer]->read(&accelerometer, seconds);
                }
                if (needGyroscope) {
                    mSources[aopc::SensorKind::Gyroscope]->read(&gyroscope, seconds);
                }
                if (needMagnetometer) {
                    mSources[aopc::SensorKind::Magnetometer]->read(&magnetometer, seconds);
                }

                if (needFusion) {
                    float dt = 0.0f;
                    if (mLastFusionNs != 0) {
                        dt = static_cast<float>(now - mLastFusionNs) /
                             static_cast<float>(kNsPerSecond);
                    }
                    mLastFusionNs = now;
                    mFusion.update(accelerometer.vector, gyroscope.vector, magnetometer.vector, dt,
                                   &mAttitude, &mConditions);
                }

                for (auto& entry : mSensors) {
                    Sensor& sensor = *entry.second;
                    if (!sensor.enabled) {
                        continue;
                    }
                    // activate() sets the period when the framework has not
                    // asked for one, so it is never zero here.
                    const int64_t period = sensor.periodNs;
                    if (sensor.lastSampleNs + period <= now) {
                        sensor.lastSampleNs = now;
                        Event event{};
                        if (buildEvent(sensor, accelerometer, gyroscope, magnetometer, seconds,
                                       now, &event)) {
                            events.push_back(event);
                        }
                    }
                    // When the next sensor is due: the loop sleeps until
                    // then, and no longer.
                    nextDeadline = std::min(nextDeadline, sensor.lastSampleNs + period);
                }
            }

            if (!events.empty()) {
                postEvents(events);
            }

            int64_t sleepNs = nextDeadline - nowNs();
            if (sleepNs < 0) {
                sleepNs = 0;
            }
            sleepNs = std::min(sleepNs, kIdleSleepNs);

            std::unique_lock<std::mutex> lock(mLock);
            mWake.wait_for(lock, std::chrono::nanoseconds(sleepNs),
                           [this] { return !mRun.load(); });
        }
    }

    std::map<int32_t, std::unique_ptr<Sensor>> mSensors;
    std::map<aopc::SensorKind, std::unique_ptr<aopc::IioSource>> mSources;
    aopc::Fusion mFusion;
    aopc::Attitude mAttitude;
    aopc::Conditions mConditions;
    int64_t mLastFusionNs = 0;
    // When the HAL came up: the model's clock counts from here.
    int64_t mModelStartNs = 0;
    std::mutex mLock;
    std::condition_variable mWake;

    std::mutex mWriteLock;
    std::unique_ptr<AidlMessageQueue<Event, SynchronizedReadWrite>> mEventQueue;
    android::hardware::EventFlag* mEventQueueFlag = nullptr;

    std::thread mSamplingThread;
    std::atomic_bool mRun{false};
};

}  // namespace

int main() {
    ABinderProcess_setThreadPoolMaxThreadCount(0);

    auto service = ndk::SharedRefBase::make<SensorsService>();
    const std::string name = std::string() + BnSensors::descriptor + "/default";
    const binder_status_t status =
            AServiceManager_addService(service->asBinder().get(), name.c_str());
    if (status != STATUS_OK) {
        ALOGE("aopc_sensors: cannot register %s: %d", name.c_str(), status);
        return EXIT_FAILURE;
    }
    ALOGI("aopc_sensors: registered %s", name.c_str());

    ABinderProcess_joinThreadPool();
    return EXIT_FAILURE;
}
