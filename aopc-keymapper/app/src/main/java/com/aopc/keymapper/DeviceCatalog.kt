package com.aopc.keymapper

/*
 * The devices the new identity picks from, and the port's own identity.
 *
 * A brand new identity is the port's own table with a device's names in it and
 * a build layer that was never on a shelf -- so the catalogue is a small table
 * of real devices, and the build layer comes from the moment the identity was
 * made.
 *
 * **Where the facts come from.**  Every device here is a real one, and its names
 * are two sources put together:
 *
 *   * the property dump MuMu's own device list carries -- 02-profiles/devices,
 *     the configs with a full property list in them: ro.product.*, ro.board.*,
 *     ro.soc.* and the fingerprint a phone builds;
 *   * GSMArena, for the three things a property dump does not name: the SoC's
 *     model number, the GPU's model and the model numbers a phone answers with.
 *
 * The SoC and the GPU are the pair that has to agree: a phone's ro.soc.model
 * is the SoC's part number (SM8450) and the GPU's model (Adreno 730) is what
 * the same silicon carries.  The GPU's NAME -- "adreno" -- is the only part of
 * it a phone carries in a property (ro.hardware.egl), and that is the one the
 * game's own code reads, so it is the one an identity may move.
 *
 * **The list is short on purpose.**  It carries the devices the port needs now,
 * and every name in it is editable on the page, so another one is a table row
 * and a profile away.
 *
 * It holds no Context and reaches no framework.
 */

internal object DeviceCatalog {

    /**
     * The port's own identity: the default.
     *
     * <p>The port claims a Galaxy Tab S9 Ultra and that is what it answers as, so
     * this is the identity the revert puts back and the one the page lists first.
     * The names are the port's own table's, and the GPU's model is GSMArena's for
     * that device -- a phone carries no property with the model in it.
     *
     * <p>The model is the model code and the DEVICE and the PRODUCT are Samsung's
     * own codenames, because that is what a real SM-X910 answers: the model code
     * is "SM-X910", the device is "gts9uwifi" and the product is "gts9uwifixx"
     * (the codename and its international CSC).  A catalogue that carried the
     * model code in all three was the shape that let the mapper overwrite the
     * port's own table with a fingerprint no tablet ever had.
     */
    private val default = DeviceEntry(
        name = IdentityProfile.DEFAULT_NAME,
        title = "Samsung Galaxy Tab S9 Ultra",
        facts = IdentityFacts(
            brand = "samsung",
            manufacturer = "samsung",
            model = "SM-X910",
            device = "gts9uwifi",
            product = "gts9uwifixx",
            board = "kalama",
            platform = "kalama",
            hardware = "qcom",
            socManufacturer = "QTI",
            socModel = "SM8550-AC",
            chipName = "SM8550",
            gpu = "adreno",
            gpuModel = "Adreno 740",
            glVendor = "Qualcomm",
            glRenderer = "Adreno (TM) 740",
            glVersionSuffix = "V@0610.0 (GIT@5e2a3c1)",
            displaySeries = "Samsung Galaxy Tab S9 Ultra",
            android = IdentityProfile.PLATFORM_RELEASE,
            sdk = IdentityProfile.PLATFORM_SDK,
            buildId = "CP2A.260605.016",
            incremental = "X910XXU6FZK2",
            buildHost = "SWSD10180",
            securityPatch = "2026-11-05",
            characteristics = "tablet",
            buildDate = "Mon Nov 30 12:00:00 KST 2026",
            buildDateUtc = "1796007600",
        ),
    )

    /**
     * The port's own identity: the default the page lists first.
     *
     * <p>It is not a file in the app's own directory -- the page reads the port's
     * own table through the daemon -- so it is handed over as the device it is.
     */
    internal fun defaultEntry(): DeviceEntry = default

    internal fun entries(): List<DeviceEntry> = listOf(
        default,
        // The OnePlus 15: the newest phone in the list, and the first one whose
        // cores are Qualcomm's own -- the Oryon V3, which report implementer 0x51
        // and part 0x002 instead of ARM's 0x41.  The names are a real device's own
        // (OP611FL1 and CPH2747), the SoC is the SM8850 and the GPU the Adreno
        // 840.  The platform codename canoe is the SM8850's own platform.
        DeviceEntry(
            name = "oneplus-15",
            title = "OnePlus 15",
            facts = IdentityFacts(
                brand = "OnePlus",
                manufacturer = "OnePlus",
                model = "CPH2747",
                device = "OP611FL1",
                product = "CPH2747",
                board = "canoe",
                platform = "canoe",
                hardware = "qcom",
                socManufacturer = "QTI",
                socModel = "SM8850",
                chipName = "SM8850",
                gpu = "adreno",
                gpuModel = "Adreno 840",
                glVendor = "Qualcomm",
                glRenderer = "Adreno (TM) 840",
                glVersionSuffix = "V@0842.46 (GIT@bd918c8d8b, Id7378d798a, 1781154747) (Date:06/11/26)",
                displaySeries = "OnePlus 15",
                android = IdentityProfile.PLATFORM_RELEASE,
                sdk = IdentityProfile.PLATFORM_SDK,
                buildId = "UKQ1.260605.004",
                incremental = "2606050004",
                buildHost = "oneplus-build-08",
                securityPatch = "2026-06-05",
                characteristics = "default",
                buildDate = "Fri Jun 05 00:00:00 UTC 2026",
                buildDateUtc = "1780617600",
            ),
        ),
        // The Galaxy S22: MuMu's own dump names it (samsung/SM-G9910/SM-G9910),
        // and that one is the Chinese model, so it carries the Snapdragon: the
        // SM8450 and the Adreno 730.
        DeviceEntry(
            name = "samsung-s22",
            title = "Samsung Galaxy S22",
            facts = IdentityFacts(
                brand = "samsung",
                manufacturer = "samsung",
                model = "SM-S901E",
                device = "r0q",
                product = "r0qxxx",
                board = "taro",
                platform = "taro",
                hardware = "qcom",
                socManufacturer = "QTI",
                socModel = "SM8450",
                chipName = "SM8450",
                gpu = "adreno",
                gpuModel = "Adreno 730",
                glVendor = "Qualcomm",
                glRenderer = "Adreno (TM) 730",
                glVersionSuffix = "V@0615.0 (GIT@770ea4bdb9, Ief8f71bb1e, 1706806055) (Date:02/01/24)",
                displaySeries = "Samsung Galaxy S22",
                android = IdentityProfile.PLATFORM_RELEASE,
                sdk = IdentityProfile.PLATFORM_SDK,
                buildId = "TP2A.260605.011",
                incremental = "S901EXXU6FZK2",
                buildHost = "SWSD10180",
                securityPatch = "2026-06-05",
                characteristics = "nosdcard",
                buildDate = "Fri Jun 05 00:00:00 UTC 2026",
                buildDateUtc = "1780617600",
                officialRelease = true,
            ),
        ),
        // The Galaxy Z Fold3: a foldable is a tablet and says so, and the SoC and
        // the GPU are GSMArena's.
        DeviceEntry(
            name = "samsung-galaxy-z-fold3",
            title = "Samsung Galaxy Z Fold3 5G",
            facts = IdentityFacts(
                brand = "samsung",
                manufacturer = "samsung",
                model = "SM-F926B",
                device = "q2q",
                product = "q2qxxx",
                board = "lahaina",
                platform = "lahaina",
                hardware = "qcom",
                socManufacturer = "QTI",
                socModel = "SM8350",
                chipName = "SM8350",
                gpu = "adreno",
                gpuModel = "Adreno 660",
                glVendor = "Qualcomm",
                glRenderer = "Adreno (TM) 660",
                glVersionSuffix = "V@0530.55 (GIT@923a446bf8, I23d7d7df15, 1725536844) (Date:09/05/24)",
                displaySeries = "Samsung Galaxy Z Fold3 5G",
                android = IdentityProfile.PLATFORM_RELEASE,
                sdk = IdentityProfile.PLATFORM_SDK,
                buildId = "CP1A.260605.018",
                incremental = "F926BXXU6FZK2",
                buildHost = "SWSD10180",
                securityPatch = "2026-06-05",
                characteristics = "tablet",
                buildDate = "Fri Jun 05 00:00:00 UTC 2026",
                buildDateUtc = "1780617600",
            ),
        ),
        // The Xiaomi 14 Pro: MuMu's own list names the codename (shennong) and
        // the model number; the SoC and the GPU are GSMArena's.
        DeviceEntry(
            name = "xiaomi-14-pro",
            title = "Xiaomi 14 Pro",
            facts = IdentityFacts(
                brand = "Xiaomi",
                manufacturer = "Xiaomi",
                model = "23116PN5BC",
                device = "shennong",
                product = "shennong",
                board = "shennong",
                platform = "tarot",
                hardware = "qcom",
                socManufacturer = "QTI",
                socModel = "SM8650",
                chipName = "SM8650",
                gpu = "adreno",
                gpuModel = "Adreno 750",
                glVendor = "Qualcomm",
                glRenderer = "Adreno (TM) 750",
                glVersionSuffix = "V@0744.6 (GIT@b2988d1a3a, Iedae8732f4, 1698330678) (Date:10/26/23)",
                displaySeries = "Xiaomi 14 Pro",
                android = IdentityProfile.PLATFORM_RELEASE,
                sdk = IdentityProfile.PLATFORM_SDK,
                buildId = "BP2A.260605.031.A3",
                incremental = "OS3.0.306.0.WNBCNXM",
                buildHost = "xiaomi-build-09",
                securityPatch = "2026-06-05",
                characteristics = "default",
                buildDate = "Fri Jun 05 00:00:00 UTC 2026",
                buildDateUtc = "1780617600",
            ),
        ),
    )
}
