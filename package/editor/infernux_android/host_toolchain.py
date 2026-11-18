"""Versions shared by the Android exporter and its offline build kit."""

ANDROID_API = 36
ANDROID_MINIMUM_API = 26
ANDROID_BUILD_TOOLS = "36.0.0"
ANDROID_CMAKE = "3.30.5"
ANDROID_NDK = "29.0.14206865"
ANDROID_JDK_MAJOR = 17
ANDROID_GRADLE_PLUGIN = "8.10.1"
GRADLE_VERSION = "8.12"


def gradle_parameters(abi: str, application_id: str) -> dict[str, str]:
    return {
        "@ANDROID_ABI@": abi,
        "@ANDROID_APPLICATION_ID@": application_id,
        "@ANDROID_MINIMUM_API@": str(ANDROID_MINIMUM_API),
        "@ANDROID_BUILD_TOOLS_VERSION@": ANDROID_BUILD_TOOLS,
        "@ANDROID_NDK_VERSION@": ANDROID_NDK,
        "@ANDROID_GRADLE_PLUGIN_VERSION@": ANDROID_GRADLE_PLUGIN,
    }
