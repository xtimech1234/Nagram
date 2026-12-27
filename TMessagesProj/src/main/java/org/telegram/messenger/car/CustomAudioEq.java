package org.telegram.messenger.car;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.nio.ByteBuffer;
import java.util.Locale;

public class CustomAudioEq {

    private static final String PREFS_NAME = "custom_audio_eq_prefs_v2";
    private static volatile boolean initialized = false;

    public static class Profile {
        public volatile double freq1 = 29.0, gain1 = 0.0, q1 = 3.2;
        public volatile double freq2 = 1000.0, gain2 = 0.0, q2 = 1.4;
        public volatile double freq3 = 10000.0, gain3 = 0.0, q3 = 1.4;
        public volatile double masterGainDb = 12.0;
        public volatile int version = 1;
    }

    public static final Profile voiceProfile = new Profile();
    public static final Profile videoProfile = new Profile();

    private static class BiquadStereo {
        double b0, b1, b2, a1, a2;
        double x1L, x2L, y1L, y2L;
        double x1R, x2R, y1R, y2R;

        void update(double sampleRate, double freq, double gainDb, double q) {
            if (freq < 1.0) freq = 1.0;
            if (freq > 17000.0) freq = 17000.0;
            if (q < 0.2) q = 0.2;
            double A = Math.pow(10.0, gainDb / 40.0);
            double w0 = 2.0 * Math.PI * freq / sampleRate;
            double cosW0 = Math.cos(w0);
            double sinW0 = Math.sin(w0);
            double alpha = sinW0 / (2.0 * q);

            double a0 = 1.0 + alpha / A;
            b0 = (1.0 + alpha * A) / a0;
            b1 = (-2.0 * cosW0) / a0;
            b2 = (1.0 - alpha * A) / a0;
            a1 = (-2.0 * cosW0) / a0;
            a2 = (1.0 - alpha / A) / a0;
        }

        double processL(double x) {
            double y = b0 * x + b1 * x1L + b2 * x2L - a1 * y1L - a2 * y2L;
            x2L = x1L;
            x1L = x;
            y2L = y1L;
            y1L = y;
            return y;
        }

        double processR(double x) {
            double y = b0 * x + b1 * x1R + b2 * x2R - a1 * y1R - a2 * y2R;
            x2R = x1R;
            x1R = x;
            y2R = y1R;
            y1R = y;
            return y;
        }

        void resetState() {
            x1L = x2L = y1L = y2L = 0.0;
            x1R = x2R = y1R = y2R = 0.0;
        }
    }

    private static final BiquadStereo voiceB1 = new BiquadStereo();
    private static final BiquadStereo voiceB2 = new BiquadStereo();
    private static final BiquadStereo voiceB3 = new BiquadStereo();

    private static final BiquadStereo videoB1 = new BiquadStereo();
    private static final BiquadStereo videoB2 = new BiquadStereo();
    private static final BiquadStereo videoB3 = new BiquadStereo();

    private static int appliedVoiceVer = 0;
    private static int appliedVideoVer = 0;

    private static void loadProfile(SharedPreferences p, String prefix, Profile prof) {
        prof.freq1 = p.getFloat(prefix + "f1", 29.0f);
        prof.gain1 = p.getFloat(prefix + "g1", 0.0f);
        prof.q1 = p.getFloat(prefix + "q1", 3.2f);
        prof.freq2 = p.getFloat(prefix + "f2", 1000.0f);
        prof.gain2 = p.getFloat(prefix + "g2", 0.0f);
        prof.q2 = p.getFloat(prefix + "q2", 1.4f);
        prof.freq3 = p.getFloat(prefix + "f3", 10000.0f);
        prof.gain3 = p.getFloat(prefix + "g3", 0.0f);
        prof.q3 = p.getFloat(prefix + "q3", 1.4f);
        prof.masterGainDb = p.getFloat(prefix + "m", 12.0f);
        prof.version++;
    }

    private static void saveProfile(SharedPreferences.Editor ed, String prefix, Profile prof) {
        ed.putFloat(prefix + "f1", (float) prof.freq1);
        ed.putFloat(prefix + "g1", (float) prof.gain1);
        ed.putFloat(prefix + "q1", (float) prof.q1);
        ed.putFloat(prefix + "f2", (float) prof.freq2);
        ed.putFloat(prefix + "g2", (float) prof.gain2);
        ed.putFloat(prefix + "q2", (float) prof.q2);
        ed.putFloat(prefix + "f3", (float) prof.freq3);
        ed.putFloat(prefix + "g3", (float) prof.gain3);
        ed.putFloat(prefix + "q3", (float) prof.q3);
        ed.putFloat(prefix + "m", (float) prof.masterGainDb);
        prof.version++;
    }

    public static void ensureLoaded() {
        if (initialized) return;
        synchronized (CustomAudioEq.class) {
            if (initialized) return;
            try {
                SharedPreferences prefs = ApplicationLoader.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                loadProfile(prefs, "v_", voiceProfile);
                loadProfile(prefs, "c_", videoProfile);
            } catch (Throwable ignore) {}
            initialized = true;
        }
    }

    public static void save() {
        try {
            SharedPreferences.Editor ed = ApplicationLoader.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit();
            saveProfile(ed, "v_", voiceProfile);
            saveProfile(ed, "c_", videoProfile);
            ed.apply();
        } catch (Throwable ignore) {}
    }

    private static short clamp16(double val) {
        int out = (int) Math.round(val);
        if (out > 32767) return 32767;
        if (out < -32768) return -32768;
        return (short) out;
    }

    public static void processBuffer(ByteBuffer buffer, int lengthBytes, int sampleRate, boolean isVideoCircle) {
        ensureLoaded();
        if (sampleRate <= 0) sampleRate = 48000;

        Profile prof = isVideoCircle ? videoProfile : voiceProfile;
        BiquadStereo b1 = isVideoCircle ? videoB1 : voiceB1;
        BiquadStereo b2 = isVideoCircle ? videoB2 : voiceB2;
        BiquadStereo b3 = isVideoCircle ? videoB3 : voiceB3;

        int ver = prof.version;
        if (isVideoCircle) {
            if (appliedVideoVer != ver) {
                b1.update(sampleRate, prof.freq1, prof.gain1, prof.q1);
                b2.update(sampleRate, prof.freq2, prof.gain2, prof.q2);
                b3.update(sampleRate, prof.freq3, prof.gain3, prof.q3);
                appliedVideoVer = ver;
            }
        } else {
            if (appliedVoiceVer != ver) {
                b1.update(sampleRate, prof.freq1, prof.gain1, prof.q1);
                b2.update(sampleRate, prof.freq2, prof.gain2, prof.q2);
                b3.update(sampleRate, prof.freq3, prof.gain3, prof.q3);
                appliedVoiceVer = ver;
            }
        }

        double masterMult = Math.pow(10.0, prof.masterGainDb / 20.0);
        boolean bypass1 = Math.abs(prof.gain1) < 0.05;
        boolean bypass2 = Math.abs(prof.gain2) < 0.05;
        boolean bypass3 = Math.abs(prof.gain3) < 0.05;

        for (int i = 0; i + 3 < lengthBytes; i += 4) {
            short sL = (short) ((buffer.get(i) & 0xff) | (buffer.get(i + 1) << 8));
            short sR = (short) ((buffer.get(i + 2) & 0xff) | (buffer.get(i + 3) << 8));

            double L = sL;
            double R = sR;

            if (!bypass1) {
                L = b1.processL(L);
                R = b1.processR(R);
            }
            if (!bypass2) {
                L = b2.processL(L);
                R = b2.processR(R);
            }
            if (!bypass3) {
                L = b3.processL(L);
                R = b3.processR(R);
            }

            short outL = clamp16(L * masterMult);
            short outR = clamp16(R * masterMult);

            buffer.put(i, (byte) (outL & 0xff));
            buffer.put(i + 1, (byte) ((outL >> 8) & 0xff));
            buffer.put(i + 2, (byte) (outR & 0xff));
            buffer.put(i + 3, (byte) ((outR >> 8) & 0xff));
        }
    }

    public static void showDialog(Context context) {
        ensureLoaded();
        ScrollView scroll = new ScrollView(context);
        LinearLayout outer = new LinearLayout(context);
        outer.setOrientation(LinearLayout.VERTICAL);
        int pad = AndroidUtilities.dp(14);
        outer.setPadding(pad, pad, pad, pad);
        outer.setBackgroundColor(Color.parseColor("#1C1C1E"));
        scroll.addView(outer);

        TextView title = new TextView(context);
        title.setText("Parametric EQ (1 Hz - 17 kHz, up to +40 dB)");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        title.setPadding(0, 0, 0, AndroidUtilities.dp(10));
        outer.addView(title);

        LinearLayout tabs = new LinearLayout(context);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        Button btnVoice = new Button(context);
        btnVoice.setText("VOICE");
        Button btnVideo = new Button(context);
        btnVideo.setText("VIDEOMESSAGE");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tabs.addView(btnVoice, lp);
        tabs.addView(btnVideo, lp);
        outer.addView(tabs);

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        outer.addView(content);

        final boolean[] editingVideo = new boolean[]{false};

        Runnable rebuild = () -> {
            content.removeAllViews();
            Profile prof = editingVideo[0] ? videoProfile : voiceProfile;
            btnVoice.setTextColor(editingVideo[0] ? Color.GRAY : Color.parseColor("#64D2FF"));
            btnVideo.setTextColor(editingVideo[0] ? Color.parseColor("#64D2FF") : Color.GRAY);

            addBandControls(context, content, prof, "Band 1 - Sub-Bass (1 - 250 Hz)", 1, 250, 1);
            addBandControls(context, content, prof, "Band 2 - Midrange (100 - 4000 Hz)", 100, 4000, 2);
            addBandControls(context, content, prof, "Band 3 - Treble (1000 - 17000 Hz)", 1000, 17000, 3);

            TextView masterLabel = makeLabel(context);
            masterLabel.setText(String.format(Locale.US, "Master Gain: %+.1f dB", prof.masterGainDb));
            content.addView(masterLabel);

            SeekBar masterSeek = new SeekBar(context);
            masterSeek.setMax(300);
            masterSeek.setProgress((int) Math.round((prof.masterGainDb + 12.0) * 10.0));
            masterSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    prof.masterGainDb = -12.0 + progress / 10.0;
                    masterLabel.setText(String.format(Locale.US, "Master Gain: %+.1f dB", prof.masterGainDb));
                    save();
                }
                @Override public void onStartTrackingTouch(SeekBar seekBar) {}
                @Override public void onStopTrackingTouch(SeekBar seekBar) {}
            });
            content.addView(masterSeek);
        };

        btnVoice.setOnClickListener(v -> {
            editingVideo[0] = false;
            rebuild.run();
        });
        btnVideo.setOnClickListener(v -> {
            editingVideo[0] = true;
            rebuild.run();
        });
        rebuild.run();

        new AlertDialog.Builder(context)
                .setView(scroll)
                .setPositiveButton("Done", (d, w) -> save())
                .setNeutralButton("Reset Tab", (d, w) -> {
                    Profile prof = editingVideo[0] ? videoProfile : voiceProfile;
                    prof.gain1 = 0.0;
                    prof.gain2 = 0.0;
                    prof.gain3 = 0.0;
                    prof.masterGainDb = 12.0;
                    if (editingVideo[0]) {
                        videoB1.resetState();
                        videoB2.resetState();
                        videoB3.resetState();
                    } else {
                        voiceB1.resetState();
                        voiceB2.resetState();
                        voiceB3.resetState();
                    }
                    save();
                })
                .show();
    }

    private static void addBandControls(Context context, LinearLayout root, Profile prof, String title, int minHz, int maxHz, int bandIndex) {
        TextView header = new TextView(context);
        header.setText(title);
        header.setTextColor(Color.parseColor("#64D2FF"));
        header.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setPadding(0, AndroidUtilities.dp(10), 0, AndroidUtilities.dp(4));
        root.addView(header);

        double curFreq = bandIndex == 1 ? prof.freq1 : (bandIndex == 2 ? prof.freq2 : prof.freq3);
        double curGain = bandIndex == 1 ? prof.gain1 : (bandIndex == 2 ? prof.gain2 : prof.gain3);
        double curQ = bandIndex == 1 ? prof.q1 : (bandIndex == 2 ? prof.q2 : prof.q3);

        TextView freqLabel = makeLabel(context);
        freqLabel.setText(String.format(Locale.US, "Frequency: %.0f Hz", curFreq));
        root.addView(freqLabel);

        SeekBar freqSeek = new SeekBar(context);
        int step = bandIndex == 1 ? 1 : (bandIndex == 2 ? 10 : 50);
        freqSeek.setMax((maxHz - minHz) / step);
        freqSeek.setProgress((int) Math.round((curFreq - minHz) / step));
        freqSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                double f = minHz + progress * step;
                if (bandIndex == 1) prof.freq1 = f;
                else if (bandIndex == 2) prof.freq2 = f;
                else prof.freq3 = f;
                freqLabel.setText(String.format(Locale.US, "Frequency: %.0f Hz", f));
                save();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        root.addView(freqSeek);

        TextView gainLabel = makeLabel(context);
        gainLabel.setText(String.format(Locale.US, "Gain: %+.1f dB", curGain));
        root.addView(gainLabel);

        SeekBar gainSeek = new SeekBar(context);
        gainSeek.setMax(120);
        gainSeek.setProgress((int) Math.round((curGain + 20.0) * 2.0));
        gainSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                double g = -20.0 + progress * 0.5;
                if (bandIndex == 1) prof.gain1 = g;
                else if (bandIndex == 2) prof.gain2 = g;
                else prof.gain3 = g;
                gainLabel.setText(String.format(Locale.US, "Gain: %+.1f dB", g));
                save();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        root.addView(gainSeek);

        TextView qLabel = makeLabel(context);
        qLabel.setText(String.format(Locale.US, "Width (Q): %.1f", curQ));
        root.addView(qLabel);

        SeekBar qSeek = new SeekBar(context);
        qSeek.setMax(95);
        qSeek.setProgress((int) Math.round((curQ - 0.5) * 10.0));
        qSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                double q = 0.5 + progress / 10.0;
                if (bandIndex == 1) prof.q1 = q;
                else if (bandIndex == 2) prof.q2 = q;
                else prof.q3 = q;
                qLabel.setText(String.format(Locale.US, "Width (Q): %.1f", q));
                save();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        root.addView(qSeek);
    }

    private static TextView makeLabel(Context context) {
        TextView tv = new TextView(context);
        tv.setTextColor(Color.parseColor("#E5E5EA"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        tv.setPadding(0, AndroidUtilities.dp(4), 0, AndroidUtilities.dp(2));
        return tv;
    }
}
