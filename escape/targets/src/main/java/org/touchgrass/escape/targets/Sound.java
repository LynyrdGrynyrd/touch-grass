package org.touchgrass.escape.targets;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

/** A tone that goes on when its app is left, as music does, and pauses while another app has the sound. */
class Sound {
    private static final int RATE = 8_000;

    /**
     * The rig tells the apps' players apart by their usage.
     *
     * @return what ends it, as a video app does when it is left.
     */
    static Runnable play(Context context, int usage) {
        AudioAttributes attributes = new AudioAttributes.Builder().setUsage(usage).build();
        short[] second = new short[RATE];
        for (int i = 0; i < RATE; i++) second[i] = (short) (3_000 * Math.sin(2 * Math.PI * 440 * i / RATE));
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(2 * RATE)
                .build();
        track.write(second, 0, RATE);
        track.setLoopPoints(0, RATE, -1);
        AudioManager audio = context.getSystemService(AudioManager.class);
        AudioFocusRequest request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(change -> {
                    if (change == AudioManager.AUDIOFOCUS_GAIN) track.play();
                    else track.pause();
                })
                .build();
        audio.requestAudioFocus(request);
        track.play();
        return () -> {
            track.release();
            audio.abandonAudioFocusRequest(request);
        };
    }
}
