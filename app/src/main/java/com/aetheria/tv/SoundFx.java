package com.aetheria.tv;

import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.media.audiofx.Virtualizer;

/**
 * Sound settings for the player, applied with the phone's own audio effects on the player's audio session.
 * The audio itself is not re-processed by the app, so playback stays on the normal, stable path.
 *  - equalizer preset, and clear voice (cuts rumble below 90 Hz and hiss above 9 kHz)
 *  - surround / 360 width (virtualizer)
 *  - volume above 100% (loudness enhancer, up to 200%)
 * Not Dolby, and not head-tracked 360 audio. Effects depend on the phone; unsupported ones are skipped.
 */
public final class SoundFx {

    /** Volume level: 1 = 100% (the phone's own level), up to 2 = 200%. */
    public static volatile float gain = 1f;
    /** Clear voice strength: 0 = off (the default), 1 = full. */
    public static volatile float amount = 0f;
    /** Equalizer preset index, see PRESET_NAMES. 0 = flat. */
    public static volatile int preset = 0;
    /** Stereo width: 0 = normal, 0.6 = surround, 1 = 360 style. */
    public static volatile float width = 0f;
    /** The player's audio session, set by PlaybackService. 0 = none yet. */
    public static volatile int sessionId = 0;

    public static final String[] PRESET_NAMES = {"Flat", "Bass boost", "Vocal", "Rock", "Pop", "Classical"};
    private static final float[][] PRESET_DB = {
            {0, 0, 0, 0, 0},
            {6, 4, 1, 0, 0},
            {-2, 0, 3, 4, 2},
            {4, 2, -1, 2, 4},
            {-1, 2, 3, 2, -1},
            {2, 1, 0, 1, 2}
    };
    private static final int[] BAND_HZ = {60, 230, 910, 3600, 14000};

    private static Equalizer eq;
    private static Virtualizer virt;
    private static LoudnessEnhancer boost;
    private static int bound = -1;

    private SoundFx() {
    }

    /** Applies the current settings. Safe to call at any time; does nothing until the audio session exists. */
    public static synchronized void apply() {
        int sid = sessionId;
        if (sid <= 0) return;
        try {
            if (sid != bound) {
                release();
                eq = new Equalizer(0, sid);
                virt = new Virtualizer(0, sid);
                boost = new LoudnessEnhancer(sid);
                bound = sid;
            }
            short min = eq.getBandLevelRange()[0];
            short max = eq.getBandLevelRange()[1];
            for (short b = 0; b < eq.getNumberOfBands(); b++) {
                int hz = eq.getCenterFreq(b) / 1000;
                float db = PRESET_DB[preset][nearestBand(hz)];
                if (amount > 0f) {
                    if (hz < 90) db -= 8f * amount;      // rumble
                    if (hz >= 9000) db -= 8f * amount;   // hiss
                }
                int mb = Math.round(db * 100f);
                eq.setBandLevel(b, (short) Math.max(min, Math.min(max, mb)));
            }
            eq.setEnabled(preset != 0 || amount > 0f);

            if (virt.getStrengthSupported()) {
                virt.setStrength((short) Math.round(width * 1000f));
            }
            virt.setEnabled(width > 0f);

            if (gain > 1f) {
                boost.setTargetGain(Math.round(2000f * (float) Math.log10(gain)));   // millibels
                boost.setEnabled(true);
            } else {
                boost.setEnabled(false);
            }
        } catch (RuntimeException e) {
            release();   // this phone does not support the effect: play normally
        }
    }

    private static int nearestBand(int hz) {
        int best = 0;
        for (int i = 1; i < BAND_HZ.length; i++) {
            if (Math.abs(BAND_HZ[i] - hz) < Math.abs(BAND_HZ[best] - hz)) best = i;
        }
        return best;
    }

    private static void release() {
        try {
            if (eq != null) eq.release();
        } catch (RuntimeException ignored) {
        }
        try {
            if (virt != null) virt.release();
        } catch (RuntimeException ignored) {
        }
        try {
            if (boost != null) boost.release();
        } catch (RuntimeException ignored) {
        }
        eq = null;
        virt = null;
        boost = null;
        bound = -1;
    }
}
