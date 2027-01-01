package moe.dov.telesim.phonecontrol;

final class AppConfig {
    static String volumePolicy = "minimum_nonzero_volume";

    static String callAudioVolumePolicy(android.content.Context ignored) {
        return volumePolicy;
    }
}
